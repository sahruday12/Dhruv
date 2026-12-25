package com.sahruday.dhruv.agent

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Calls and messages. Each one ALWAYS waits for the owner's tap on a confirmation card, and if a name matches
 * several contacts, the list goes back to the model so it can ask which one.
 */
private sealed interface Resolved {
    data class Target(val name: String, val number: String) : Resolved
    data class Answer(val outcome: ToolOutcome.Done) : Resolved
}

private suspend fun resolve(query: String, ctx: ToolContext): Resolved {
    Contacts.asNumber(query)?.let { return Resolved.Target(it, it) }
    if (!ctx.requestPermissions(listOf(Manifest.permission.READ_CONTACTS))) {
        return Resolved.Answer(failed("Contacts permission was denied, so I can't look up \"$query\". Ask for a phone number instead."))
    }
    return when (val m = Contacts.find(query, Contacts.load(ctx.context))) {
        is Contacts.Match.One -> Resolved.Target(m.person.name, m.person.best.number)
        is Contacts.Match.Several -> {
            val list = JSONArray()
            m.people.forEach { p -> list.put(JSONObject().put("name", p.name).put("number_type", p.best.type)) }
            Resolved.Answer(ToolOutcome.Done(result("ambiguous", "Several contacts match \"$query\". Ask the owner which one, then call this tool again with the exact name.", "matches" to list)))
        }
        Contacts.Match.None -> Resolved.Answer(failed("No contact matches \"$query\". If it's a nickname, ask who it is and offer to remember it."))
    }
}

class CallContactTool : Tool {
    override val name = "call_contact"
    override val description = "Phone call to a contact by name or nickname (or a phone number). The owner confirms on screen before the call is placed."
    override val parameters = Schema.obj("name" to Schema.string("Contact name as saved, a nickname resolved from saved facts, or a phone number"))

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val target = when (val r = resolve(Args(args).string("name"), ctx)) {
            is Resolved.Answer -> return r.outcome
            is Resolved.Target -> r
        }
        return ToolOutcome.NeedsApproval(
            ConfirmCard("Call ${target.name}?", target.number, "Call", Approval.TAP),
        ) {
            val uri = Uri.fromParts("tel", target.number, null)
            if (ctx.requestPermissions(listOf(Manifest.permission.CALL_PHONE))) {
                ctx.startActivity(Intent(Intent.ACTION_CALL, uri))
                result("ok", "Calling ${target.name}.")
            } else {
                ctx.startActivity(Intent(Intent.ACTION_DIAL, uri))
                result("ok", "Phone permission was denied, so the dialer is open with ${target.name}'s number. Press call there.")
            }
        }
    }
}

class SendSmsTool : Tool {
    override val name = "send_sms"
    override val description = "Send a text message (SMS) to a contact. The owner sees the exact text and confirms before it is sent."
    override val parameters = Schema.obj(
        "name" to Schema.string("Contact name, nickname or phone number"),
        "message" to Schema.string("The message text, exactly as it should be sent"),
    )

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val a = Args(args)
        val message = a.string("message")
        if (message.length > 1000) return failed("That message is too long for an SMS. Shorten it.")
        val target = when (val r = resolve(a.string("name"), ctx)) {
            is Resolved.Answer -> return r.outcome
            is Resolved.Target -> r
        }
        return ToolOutcome.NeedsApproval(
            ConfirmCard("Text ${target.name}?", "\u201C$message\u201D\n${target.number}", "Send", Approval.TAP),
        ) {
            if (!ctx.requestPermissions(listOf(Manifest.permission.SEND_SMS))) {
                return@NeedsApproval result("error", "SMS permission was denied, so nothing was sent.")
            }
            val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ctx.context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION") SmsManager.getDefault()
            }
            try {
                val parts = sms.divideMessage(message)
                sms.sendMultipartTextMessage(target.number, null, parts, null, null)
                result("ok", "Message handed to the carrier for ${target.name}.")
            } catch (e: Exception) {
                result("error", "Sending failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }
}

/** Opens the chat with [target]; [text] is typed in but never sent: only the owner's Send press does that. */
private fun openWhatsApp(ctx: ToolContext, target: Resolved.Target, text: String?): WhatsAppChat? {
    val pm = ctx.context.packageManager
    val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { p ->
        runCatching { pm.getPackageInfo(p, 0) }.isSuccess
    } ?: return null
    val digits = Contacts.internationalDigits(ctx.context, target.number)
    val uri = Uri.parse("https://wa.me/$digits" + if (text == null) "" else "?text=" + Uri.encode(text))
    ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))
    return WhatsAppChat(pkg, digits)
}

private data class WhatsAppChat(val pkg: String, val digits: String)

private const val NO_WHATSAPP = "WhatsApp isn't installed on this phone."

/** No card of its own: pressing Send in WhatsApp is the confirmation. */
class SendWhatsAppTool : Tool {
    override val name = "send_whatsapp"
    override val description = "Open a WhatsApp chat with a contact with the message typed in. The owner presses send in WhatsApp."
    override val parameters = Schema.obj(
        "name" to Schema.string("Contact name, nickname or phone number"),
        "message" to Schema.string("The message text to pre-fill"),
    )

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val a = Args(args)
        val message = a.string("message")
        val target = when (val r = resolve(a.string("name"), ctx)) {
            is Resolved.Answer -> return r.outcome
            is Resolved.Target -> r
        }
        openWhatsApp(ctx, target, message) ?: return failed(NO_WHATSAPP)
        return ok("WhatsApp is open for ${target.name} with the message typed. Press send there.")
    }
}

/** WhatsApp's own live location. The owner picks how long and presses send there, which is the confirmation. */
class ShareLiveLocationTool : Tool {
    override val name = "share_live_location"
    override val description = "Share the owner's LIVE location with a contact using WhatsApp's own live location. " +
        "Opens the screen where the owner picks how long and presses send. WhatsApp only."
    override val parameters = Schema.obj("name" to Schema.string("Contact name, nickname or phone number"))

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val target = when (val r = resolve(Args(args).string("name"), ctx)) {
            is Resolved.Answer -> return r.outcome
            is Resolved.Target -> r
        }
        val automatic = LiveLocationService.isOn
        val chat = openWhatsApp(ctx, target, null) ?: return failed(NO_WHATSAPP)
        if (!automatic) {
            return ok(
                "WhatsApp is open for ${target.name}. Tap Attach, Location, Share live location. " +
                    "To have Dhruv press those, turn on \"Dhruv live location\" in Dhruv's Settings.",
            )
        }
        LiveLocationService.start(chat.pkg, target.name, chat.digits)
        return ok("Opening live location for ${target.name} in WhatsApp. Pick how long and press send there; it isn't shared until then.")
    }
}

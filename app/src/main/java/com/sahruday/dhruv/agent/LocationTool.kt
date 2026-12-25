package com.sahruday.dhruv.agent

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Sends where the phone is right now as a Google Maps link. This is a one-time spot; for
 * live location see [ShareLiveLocationTool]. It goes through the normal message tools, so the owner always confirms;
 * the coordinates go into the message only and are never returned to the model.
 */
class ShareLocationTool : Tool {
    override val name = "share_location"
    override val description = "Send the owner's current location to a contact as a Google Maps link, by WhatsApp or SMS. " +
        "It's the spot they're at now, NOT live location. The owner confirms on screen."
    override val parameters = Schema.obj(
        "name" to Schema.string("Contact name, nickname or phone number"),
        "app" to Schema.string("How to send it; whatsapp unless the owner says SMS or text message", listOf("whatsapp", "sms")),
    )

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val a = Args(args)
        val to = a.string("name")
        val app = a.string("app")
        if (app != "whatsapp" && app != "sms") return failed("app must be whatsapp or sms.")
        if (!granted(ctx.context, Manifest.permission.ACCESS_COARSE_LOCATION)) {
            // Both are asked together; the owner may allow only the approximate one, which is checked below.
            ctx.requestPermissions(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            if (!granted(ctx.context, Manifest.permission.ACCESS_COARSE_LOCATION)) {
                return failed("Location permission was denied, so nothing was sent.")
            }
        }
        val manager = ctx.context.getSystemService(LocationManager::class.java)
        if (!LocationManagerCompat.isLocationEnabled(manager)) return failed("Location is turned off on the phone. Turn it on and ask again.")
        val here = current(ctx.context, manager) ?: return failed("The phone couldn't find its location. Try again near a window or outdoors.")
        val message = messageFor(here.latitude, here.longitude, if (here.hasAccuracy()) here.accuracy else null)
        val send = JSONObject().put("name", to).put("message", message)
        return if (app == "sms") SendSmsTool().run(send, ctx) else SendWhatsAppTool().run(send, ctx)
    }

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // run() checked it
    private suspend fun current(context: Context, manager: LocationManager): Location? {
        val enabled = manager.getProviders(true)
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            if (granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }.filter { it in enabled }
        for (provider in providers) {
            val fix = withTimeoutOrNull(FIX_TIMEOUT_MS) {
                suspendCancellableCoroutine<Location?> { cont ->
                    val signal = CancellationSignal()
                    cont.invokeOnCancellation { signal.cancel() }
                    LocationManagerCompat.getCurrentLocation(manager, provider, signal, ContextCompat.getMainExecutor(context)) {
                        if (cont.isActive) cont.resume(it)
                    }
                }
            }
            if (fix != null && SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos < MAX_AGE_NS) return fix
        }
        return null
    }

    companion object {
        private const val FIX_TIMEOUT_MS = 12_000L
        private const val MAX_AGE_NS = 2 * 60 * 1_000_000_000L
        private const val ROUGH_METRES = 200f

        /** Says so when the position is only rough, so nobody goes to the wrong building. */
        internal fun messageFor(lat: Double, lon: Double, accuracyMetres: Float?): String {
            val link = String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", lat, lon)
            val rough = accuracyMetres != null && accuracyMetres > ROUGH_METRES
            val size = if (!rough) "" else if (accuracyMetres!! < 1000) " (approximate, within ${accuracyMetres.toInt()} m)" else
                String.format(Locale.US, " (approximate, within %.1f km)", accuracyMetres / 1000)
            return "My current location$size: $link"
        }
    }
}

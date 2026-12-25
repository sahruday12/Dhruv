package com.sahruday.dhruv.agent

import android.app.SearchManager
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.provider.MediaStore
import android.provider.Settings
import org.json.JSONObject
import kotlin.math.roundToInt

class OpenAppTool : Tool {
    override val name = "open_app"
    override val description = "Open an installed app by name (YouTube, Camera, Spotify...)."
    override val parameters = Schema.obj("name" to Schema.string("App name"))

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val query = Args(args).string("name")
        val pm = ctx.context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { it.second != ctx.context.packageName }
            .distinctBy { it.second }
        val q = Contacts.normalize(query)
        val scored = apps.map { it to Contacts.score(q, Contacts.normalize(it.first)) }.filter { it.second > 0 }
        val top = scored.maxOfOrNull { it.second } ?: return failed("No installed app matches \"$query\".")
        val best = scored.filter { it.second == top }.map { it.first }
        if (best.size > 1) {
            return ToolOutcome.Done(result("ambiguous", "Several apps match. Ask which one.", "apps" to org.json.JSONArray(best.map { it.first })))
        }
        val (label, pkg) = best.first()
        val intent = pm.getLaunchIntentForPackage(pkg) ?: return failed("$label can't be opened directly.")
        ctx.startActivity(intent)
        return ok("Opened $label.")
    }
}

class NavigateTool : Tool {
    override val name = "navigate"
    override val description = "Start directions to a place in Google Maps."
    override val parameters = Schema.obj(
        "destination" to Schema.string("Place or address"),
        "mode" to Schema.string("Travel mode", listOf("driving", "walking", "bicycling", "transit", "two-wheeler")),
        required = listOf("destination"),
    )

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val a = Args(args)
        val dest = a.string("destination")
        val mode = a.optString("mode")?.lowercase() ?: "driving"
        val travel = when (mode) {
            "walking", "bicycling", "transit", "two-wheeler", "driving" -> mode
            else -> return failed("mode must be driving, walking, bicycling, transit or two-wheeler.")
        }
        val uri = Uri.parse("https://www.google.com/maps/dir/?api=1&destination=" + Uri.encode(dest) +
            "&travelmode=" + travel + "&dir_action=navigate")
        val intent = Intent(Intent.ACTION_VIEW, uri)
        val maps = Intent(intent).setPackage("com.google.android.apps.maps")
        ctx.startActivity(if (maps.resolveActivity(ctx.context.packageManager) != null) maps else intent)
        return ok("Directions to $dest ($travel) are open in Maps.")
    }
}

class PlayMediaTool : Tool {
    override val name = "play_media"
    override val description = "Play a song, artist, album, playlist or video by search."
    override val parameters = Schema.obj("query" to Schema.string("What to play"))

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val query = Args(args).string("query")
        val play = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            .putExtra(SearchManager.QUERY, query)
        if (play.resolveActivity(ctx.context.packageManager) != null) {
            ctx.startActivity(play)
            return ok("Playing \u201C$query\u201D.")
        }
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query))))
        return ok("No music app takes play requests, so YouTube search is open for \u201C$query\u201D.")
    }
}

class FlashlightTool : Tool {
    override val name = "toggle_flashlight"
    override val description = "Turn the flashlight (torch) on or off."
    override val parameters = Schema.obj("on" to Schema.boolean("true = on, false = off"))

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val on = Args(args).bool("on")
        val cm = ctx.context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return failed("This phone has no flashlight.")
        return try {
            cm.setTorchMode(id, on)
            ok("Flashlight ${if (on) "on" else "off"}.")
        } catch (e: Exception) {
            failed("The flashlight is busy (the camera may be in use).")
        }
    }
}

class SetVolumeTool : Tool {
    override val name = "set_volume"
    override val description = "Set a volume level in percent."
    override val parameters = Schema.obj(
        "level" to Schema.integer("Volume 0-100 percent", 0, 100),
        "stream" to Schema.string("Which volume", listOf("media", "ring", "alarm", "call")),
        required = listOf("level"),
    )

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val a = Args(args)
        val level = a.int("level", 0..100)
        val (stream, label) = when (a.optString("stream")?.lowercase() ?: "media") {
            "media" -> AudioManager.STREAM_MUSIC to "Media"
            "ring" -> AudioManager.STREAM_RING to "Ring"
            "alarm" -> AudioManager.STREAM_ALARM to "Alarm"
            "call" -> AudioManager.STREAM_VOICE_CALL to "Call"
            else -> return failed("stream must be media, ring, alarm or call.")
        }
        val am = ctx.context.getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(stream)
        return try {
            am.setStreamVolume(stream, (max * level / 100.0).roundToInt(), AudioManager.FLAG_SHOW_UI)
            ok("$label volume set to $level%.")
        } catch (e: SecurityException) {
            failed("Android blocks changing that volume while Do Not Disturb is on.")
        }
    }
}

class OpenSettingsTool : Tool {
    override val name = "open_settings"
    override val description = "Open a settings page."
    override val parameters = Schema.obj("page" to Schema.string("Which page", listOf("wifi", "bluetooth", "battery", "display")))

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val page = Args(args).string("page").lowercase()
        val action = when (page) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            else -> return failed("page must be wifi, bluetooth, battery or display.")
        }
        ctx.startActivity(Intent(action))
        return ok("Opened $page settings.")
    }
}

class DeviceStatusTool : Tool {
    override val name = "get_device_status"
    override val description = "Battery percent, charging state and network connection of this phone."
    override val parameters = JSONObject().put("type", "object").put("properties", JSONObject())

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val c = ctx.context
        val bm = c.getSystemService(BatteryManager::class.java)
        val battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val sticky = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = (sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val network = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "connected"
        }
        return ToolOutcome.Done(result("ok", null, "battery_percent" to battery, "charging" to plugged, "network" to network))
    }
}

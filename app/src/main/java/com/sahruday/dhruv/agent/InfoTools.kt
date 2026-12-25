package com.sahruday.dhruv.agent

import com.sahruday.dhruv.data.Fact
import com.sahruday.dhruv.data.FactDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class WebSearchTool : Tool {
    override val name = "web_search"
    override val description = "Search the web for current facts, news, scores and prices. Cite the sources you use."
    override val parameters = Schema.obj("query" to Schema.string("Search query"))

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome =
        ToolOutcome.Done(ctx.webSearch(Args(args).string("query")).put("status", "ok"))
}

/** Open-Meteo: free, no key. */
class WeatherTool(private val defaultCity: suspend () -> String) : Tool {
    override val name = "get_weather"
    override val description = "Current weather and a 3-day forecast. Without a location, uses the owner's home city."
    override val parameters = Schema.obj("location" to Schema.string("City or place"), required = emptyList())

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome = withContext(Dispatchers.IO) {
        val place = Args(args).optString("location") ?: defaultCity()
        val geo = getJson("https://geocoding-api.open-meteo.com/v1/search?count=1&language=en&format=json&name=" + enc(place))
            ?: return@withContext failed("The weather service can't be reached.")
        val hit = geo.optJSONArray("results")?.optJSONObject(0) ?: return@withContext failed("No place called \"$place\" was found.")
        val lat = hit.getDouble("latitude")
        val lon = hit.getDouble("longitude")
        val forecast = getJson(
            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&timezone=auto&forecast_days=3" +
                "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max",
        ) ?: return@withContext failed("The weather service can't be reached.")
        val cur = forecast.optJSONObject("current") ?: JSONObject()
        val daily = forecast.optJSONObject("daily") ?: JSONObject()
        val days = JSONArray()
        val dates = daily.optJSONArray("time") ?: JSONArray()
        for (i in 0 until dates.length()) {
            days.put(
                JSONObject().put("date", dates.optString(i))
                    .put("conditions", describe(daily.optJSONArray("weather_code")?.optInt(i) ?: -1))
                    .put("max_c", daily.optJSONArray("temperature_2m_max")?.optDouble(i))
                    .put("min_c", daily.optJSONArray("temperature_2m_min")?.optDouble(i))
                    .put("rain_chance_percent", daily.optJSONArray("precipitation_probability_max")?.optInt(i)),
            )
        }
        val name = listOfNotNull(hit.optString("name").ifEmpty { null }, hit.optString("admin1").ifEmpty { null }, hit.optString("country").ifEmpty { null })
            .joinToString(", ")
        ToolOutcome.Done(
            result(
                "ok", null,
                "place" to name,
                "now" to JSONObject()
                    .put("temperature_c", cur.optDouble("temperature_2m"))
                    .put("feels_like_c", cur.optDouble("apparent_temperature"))
                    .put("humidity_percent", cur.optInt("relative_humidity_2m"))
                    .put("wind_kmh", cur.optDouble("wind_speed_10m"))
                    .put("conditions", describe(cur.optInt("weather_code", -1))),
                "forecast" to days,
                "source" to "Open-Meteo",
            ),
        )
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun getJson(url: String): JSONObject? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 10_000
        }
        try {
            if (conn.responseCode != 200) null else JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    companion object {
        /** WMO weather interpretation codes. */
        fun describe(code: Int): String = when (code) {
            0 -> "clear sky"
            1 -> "mainly clear"
            2 -> "partly cloudy"
            3 -> "overcast"
            45, 48 -> "fog"
            51, 53, 55 -> "drizzle"
            56, 57 -> "freezing drizzle"
            61 -> "light rain"
            63 -> "rain"
            65 -> "heavy rain"
            66, 67 -> "freezing rain"
            71, 73, 75, 77 -> "snow"
            80, 81 -> "rain showers"
            82 -> "violent rain showers"
            85, 86 -> "snow showers"
            95 -> "thunderstorm"
            96, 99 -> "thunderstorm with hail"
            else -> "unknown"
        }
    }
}

class RememberFactTool(private val facts: FactDao) : Tool {
    override val name = "remember_fact"
    override val description = "Save a fact about the owner for later (e.g. \"Mom = contact 'Amma'\", \"I'm vegetarian\"). " +
        "Saved facts are sent with every request."
    override val parameters = Schema.obj("fact" to Schema.string("The fact, short and self-contained"))

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val text = Args(args).string("fact")
        if (text.length > 300) return failed("Keep the fact under 300 characters.")
        if (facts.all().size >= 200) return failed("Memory is full (200 facts). Ask the owner which to forget.")
        val id = facts.insert(Fact(text = text, createdUtc = System.currentTimeMillis()))
        return ok("Remembered.", "id" to id)
    }
}

class RecallFactsTool(private val facts: FactDao) : Tool {
    override val name = "recall_facts"
    override val description = "List every saved fact with its id."
    override val parameters = JSONObject().put("type", "object").put("properties", JSONObject())

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val list = JSONArray()
        facts.all().forEach { list.put(JSONObject().put("id", it.id).put("fact", it.text)) }
        return ToolOutcome.Done(result("ok", null, "facts" to list))
    }
}

class ForgetFactTool(private val facts: FactDao) : Tool {
    override val name = "forget_fact"
    override val description = "Delete a saved fact by id (from recall_facts). Needs the owner's fingerprint."
    override val parameters = Schema.obj("id" to Schema.integer("Fact id", 1))

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val id = Args(args).int("id", 1..Int.MAX_VALUE).toLong()
        val fact = facts.all().firstOrNull { it.id == id } ?: return failed("No fact with id $id.")
        return ToolOutcome.NeedsApproval(ConfirmCard("Forget this?", "\u201C${fact.text}\u201D", "Forget", Approval.FINGERPRINT)) {
            facts.delete(id)
            result("ok", "Forgotten.")
        }
    }
}

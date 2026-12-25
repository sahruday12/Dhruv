package com.sahruday.dhruv.agent

import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import java.util.Locale

/** Finds contacts by name with forgiving matching ("amma", "Amma Hyd", "ravi k"). */
object Contacts {
    data class Number(val number: String, val type: String, val primary: Boolean)
    data class Person(val id: Long, val name: String, val numbers: List<Number>) {
        /** The number to use: the default one, else a mobile, else the first. */
        val best: Number get() = numbers.firstOrNull { it.primary } ?: numbers.firstOrNull { it.type == "mobile" } ?: numbers.first()
    }

    sealed interface Match {
        data class One(val person: Person) : Match
        data class Several(val people: List<Person>) : Match
        data object None : Match
    }

    /** A raw phone number typed or spoken instead of a name. */
    fun asNumber(text: String): String? {
        val digits = text.filter { it.isDigit() || it == '+' }
        return if (digits.count { it.isDigit() } >= 7 && digits.length >= text.trim().length - 4) digits else null
    }

    fun load(context: Context): List<Person> {
        val rows = mutableMapOf<Long, MutableList<Pair<String, Number>>>()
        context.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.TYPE, Phone.IS_SUPER_PRIMARY),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(1) ?: continue
                val number = c.getString(2) ?: continue
                val type = when (c.getInt(3)) {
                    Phone.TYPE_MOBILE -> "mobile"
                    Phone.TYPE_HOME -> "home"
                    Phone.TYPE_WORK -> "work"
                    else -> "other"
                }
                rows.getOrPut(id) { mutableListOf() } += name to Number(number, type, c.getInt(4) != 0)
            }
        }
        return rows.map { (id, list) ->
            Person(id, list.first().first, list.map { it.second }.distinctBy { PhoneNumberUtils.normalizeNumber(it.number) })
        }
    }

    fun find(query: String, people: List<Person>): Match {
        val q = normalize(query)
        if (q.isEmpty()) return Match.None
        val scored = people.map { it to score(q, normalize(it.name)) }.filter { it.second > 0 }
        val top = scored.maxOfOrNull { it.second } ?: return Match.None
        val best = scored.filter { it.second == top }.map { it.first }
        return if (best.size == 1) Match.One(best.first()) else Match.Several(best.take(6))
    }

    internal fun normalize(s: String): String =
        s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** 100 exact, 80 same words, 60 prefix, 50 every query word starts a name word, 30 substring, 20 one typo. */
    internal fun score(q: String, name: String): Int {
        if (name.isEmpty()) return 0
        if (q == name) return 100
        val qw = q.split(' ')
        val nw = name.split(' ')
        if (qw.sorted() == nw.sorted()) return 80
        if (name.startsWith(q)) return 60
        if (qw.all { w -> nw.any { it.startsWith(w) } }) return 50
        if (q.length >= 3 && name.contains(q)) return 30
        if (q.length >= 4 && nw.any { editDistance(q, it) <= 1 }) return 20
        return 0
    }

    private fun editDistance(a: String, b: String): Int {
        if (kotlin.math.abs(a.length - b.length) > 1) return 2
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        }
        return d[a.length][b.length]
    }

    /** E.164 digits without "+" (what wa.me wants), using the SIM's country for local numbers. */
    fun internationalDigits(context: Context, number: String): String {
        val iso = runCatching {
            context.getSystemService(TelephonyManager::class.java)?.simCountryIso?.uppercase(Locale.ROOT)
        }.getOrNull().orEmpty().ifEmpty { "IN" }
        val e164 = PhoneNumberUtils.formatNumberToE164(number, iso) ?: PhoneNumberUtils.normalizeNumber(number)
        return e164.filter { it.isDigit() }
    }

}

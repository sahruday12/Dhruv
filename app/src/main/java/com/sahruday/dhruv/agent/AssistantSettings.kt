package com.sahruday.dhruv.agent

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.assistantStore: DataStore<Preferences> by preferencesDataStore(name = "assistant")

/** Assistant settings (DataStore). */
class AssistantSettings(context: Context) {
    private val store = context.applicationContext.assistantStore

    data class Values(
        /** "fast" (Gemini Flash-Lite) or "smart" (bigger Gemini Flash, for harder requests). */
        val mode: String = MODE_FAST,
        /** Read answers aloud. */
        val speak: Boolean = true,
        /** City for weather when none is named. */
        val homeCity: String = DEFAULT_CITY,
    )

    val values: Flow<Values> = store.data.map {
        Values(
            mode = it[MODE] ?: MODE_FAST,
            speak = it[SPEAK] ?: true,
            homeCity = it[CITY]?.ifBlank { null } ?: DEFAULT_CITY,
        )
    }

    suspend fun current(): Values = values.first()

    suspend fun setMode(mode: String) {
        require(mode == MODE_FAST || mode == MODE_SMART)
        store.edit { it[MODE] = mode }
    }

    suspend fun setSpeak(on: Boolean) = store.edit { it[SPEAK] = on }

    suspend fun setHomeCity(city: String) = store.edit { it[CITY] = city.trim() }

    companion object {
        const val MODE_FAST = "fast"
        const val MODE_SMART = "smart"
        const val DEFAULT_CITY = "Hyderabad"
        private val MODE = stringPreferencesKey("mode")
        private val SPEAK = booleanPreferencesKey("speak")
        private val CITY = stringPreferencesKey("home_city")
    }
}

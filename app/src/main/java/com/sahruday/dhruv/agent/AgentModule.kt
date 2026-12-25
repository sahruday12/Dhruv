package com.sahruday.dhruv.agent

import android.content.Context
import com.sahruday.dhruv.data.DhruvDatabase
import com.sahruday.dhruv.data.FactDao
import com.sahruday.dhruv.data.Prefs
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Hilt wiring for the assistant. */
@Module
@InstallIn(SingletonComponent::class)
object AgentModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): DhruvDatabase = DhruvDatabase.get(context)

    @Provides
    fun factDao(db: DhruvDatabase): FactDao = db.factDao()

    @Provides
    @Singleton
    fun prefs(@ApplicationContext context: Context): Prefs = Prefs(context)

    @Provides
    @Singleton
    fun assistantSettings(@ApplicationContext context: Context): AssistantSettings = AssistantSettings(context)

    /** Every tool Dhruv can use. */
    @Provides
    @Singleton
    fun tools(facts: FactDao, settings: AssistantSettings): ToolRegistry = ToolRegistry(listOf(
        CallContactTool(),
        SendSmsTool(),
        SendWhatsAppTool(),
        ShareLocationTool(),
        ShareLiveLocationTool(),
        SetAlarmTool(),
        SetTimerTool(),
        CreateReminderTool(),
        ListRemindersTool(),
        CompleteReminderTool(),
        DeleteReminderTool(),
        AddCalendarEventTool(),
        ReadCalendarTool(),
        OpenAppTool(),
        NavigateTool(),
        PlayMediaTool(),
        FlashlightTool(),
        SetVolumeTool(),
        OpenSettingsTool(),
        DeviceStatusTool(),
        WebSearchTool(),
        WeatherTool { settings.current().homeCity },
        RememberFactTool(facts),
        RecallFactsTool(facts),
        ForgetFactTool(facts),
    ))
}

/** The tool list, wrapped so Hilt injects it without generic wildcards. */
class ToolRegistry(val tools: List<Tool>)


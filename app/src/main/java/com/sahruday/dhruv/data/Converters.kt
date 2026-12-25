package com.sahruday.dhruv.data

import androidx.room.TypeConverter
import java.time.LocalDate
import java.time.LocalDateTime

class Converters {
    @TypeConverter
    fun dateToString(value: LocalDate?): String? = value?.toString()

    @TypeConverter
    fun stringToDate(value: String?): LocalDate? = value?.let(LocalDate::parse)

    @TypeConverter
    fun dateTimeToString(value: LocalDateTime?): String? = value?.toString()

    @TypeConverter
    fun stringToDateTime(value: String?): LocalDateTime? = value?.let(LocalDateTime::parse)
}

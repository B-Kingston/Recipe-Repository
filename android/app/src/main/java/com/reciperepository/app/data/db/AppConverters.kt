package com.reciperepository.app.data.db

import androidx.room.TypeConverter
import com.reciperepository.app.domain.Section

/** Stores the sealed row kinds under the exact strings the server's CHECK constraints allow. */
class AppConverters {

    @TypeConverter
    fun sectionToDb(section: Section): String = section.db

    @TypeConverter
    fun sectionFromDb(value: String): Section =
        Section.entries.firstOrNull { it.db == value }
            ?: throw IllegalArgumentException("Unknown block section: $value")

    @TypeConverter
    fun chatRoleToDb(role: ChatRole): String = role.db

    @TypeConverter
    fun chatRoleFromDb(value: String): ChatRole =
        ChatRole.entries.firstOrNull { it.db == value }
            ?: throw IllegalArgumentException("Unknown chat role: $value")

    @TypeConverter
    fun chatStatusToDb(status: ChatStatus): String = status.db

    @TypeConverter
    fun chatStatusFromDb(value: String): ChatStatus =
        ChatStatus.entries.firstOrNull { it.db == value }
            ?: throw IllegalArgumentException("Unknown chat status: $value")

    @TypeConverter
    fun changeStateToDb(state: ChangeState): String = state.db

    @TypeConverter
    fun changeStateFromDb(value: String): ChangeState =
        ChangeState.entries.firstOrNull { it.db == value }
            ?: throw IllegalArgumentException("Unknown change state: $value")
}

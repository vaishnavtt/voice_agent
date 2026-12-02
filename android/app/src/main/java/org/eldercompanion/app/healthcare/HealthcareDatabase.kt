package org.eldercompanion.app.healthcare

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ReminderEntity::class,
        ReminderEventEntity::class,
        ConfirmedDraftEntity::class,
        TrustedContactEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
internal abstract class HealthcareDatabase : RoomDatabase() {
    abstract fun healthcareDao(): HealthcareDao

    companion object {
        @Volatile
        private var instance: HealthcareDatabase? = null

        fun getInstance(context: Context): HealthcareDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    HealthcareDatabase::class.java,
                    "elder_companion_healthcare.db",
                ).build().also { instance = it }
            }
    }
}

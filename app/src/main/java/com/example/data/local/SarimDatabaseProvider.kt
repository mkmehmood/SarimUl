package com.example.data.local

import android.content.Context
import androidx.room.Room

/**
 * Android database builder delegating all schema migrations to the single shared [SarimMigrations]
 * catalog used by Android, Desktop, and iOS.
 */
object SarimDatabaseProvider {
  @Volatile private var INSTANCE: SarimDatabase? = null

  fun getInstance(context: Context): SarimDatabase {
    return INSTANCE ?: synchronized(this) {
      INSTANCE ?: Room.databaseBuilder(
        context.applicationContext,
        SarimDatabase::class.java,
        "naswar_dealers.sqlite",
      )
        .addMigrations(*SarimMigrations.all)
        .fallbackToDestructiveMigration(true)
        .build()
        .also { INSTANCE = it }
    }
  }
}

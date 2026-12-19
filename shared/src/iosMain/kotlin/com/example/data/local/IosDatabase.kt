package com.example.data.local

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

/** iOS Room database builder (same [SarimDatabase] schema as Android and Desktop). */
object IosDatabase {
  private var instance: SarimDatabase? = null

  fun defaultPath(): String {
    val docs = NSSearchPathForDirectoriesInDomains(
      NSDocumentDirectory,
      NSUserDomainMask,
      true,
    ).firstOrNull() as? String ?: ""
    return if (docs.endsWith("/")) "${docs}naswar_dealers.sqlite" else "$docs/naswar_dealers.sqlite"
  }

  fun getInstance(path: String = defaultPath()): SarimDatabase =
    instance ?: Room.databaseBuilder<SarimDatabase>(name = path)
      .setDriver(BundledSQLiteDriver())
      .setQueryCoroutineContext(Dispatchers.IO)
      .addMigrations(*SarimMigrations.all)
      .fallbackToDestructiveMigration(dropAllTables = true)
      .build()
      .also { instance = it }
}

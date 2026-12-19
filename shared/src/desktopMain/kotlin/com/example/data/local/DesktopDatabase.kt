package com.example.data.local

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.example.util.OwnerFilePermissions
import kotlinx.coroutines.Dispatchers
import java.io.File

/** Desktop Room database (same [SarimDatabase] schema as Android), stored under ~/.sarim. */
object DesktopDatabase {
  @Volatile private var instance: SarimDatabase? = null

  fun defaultFile(): File = File(System.getProperty("user.home"), ".sarim/naswar_dealers.sqlite")

  fun getInstance(file: File = defaultFile()): SarimDatabase =
    instance ?: synchronized(this) {
      instance ?: run {
        OwnerFilePermissions.restrictDir(file.parentFile)
        val built = Room.databaseBuilder<SarimDatabase>(name = file.absolutePath)
          .setDriver(BundledSQLiteDriver())
          .setQueryCoroutineContext(Dispatchers.IO)
          .addMigrations(*SarimMigrations.all)
          .fallbackToDestructiveMigration(dropAllTables = true)
          .build()
          .also { instance = it }
        OwnerFilePermissions.restrictFile(file)
        OwnerFilePermissions.restrictFile(File(file.path + "-wal"))
        OwnerFilePermissions.restrictFile(File(file.path + "-shm"))
        built
      }
    }
}

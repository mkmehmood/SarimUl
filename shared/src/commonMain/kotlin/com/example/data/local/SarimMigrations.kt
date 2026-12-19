package com.example.data.local

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Cross-platform Room migrations (connection based, so the same code runs on Desktop and iOS; Android keeps its own
 * `SarimDatabaseProvider` list, which also covers the older 3→10 steps).
 *
 * Desktop and iOS used to rely on `fallbackToDestructiveMigration`, which silently drops the local database on every
 * schema bump (losing anything not yet synced). Every future version bump must add a step here, and the destructive
 * fallback stays only as the last resort for versions with no known path.
 *
 * Note: there is no step for 9→10. The repository history starts at version 10 and no schema JSON was ever exported,
 * so what changed in that step cannot be reconstructed; such databases still take the destructive path and resync.
 */
object SarimMigrations {
  /** Adds the raw-material distribution (sold raw material) table. Idempotent. */
  val MIGRATION_10_11: Migration = object : Migration(10, 11) {
    override fun migrate(connection: SQLiteConnection) {
      connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `raw_material_distributions` (`id` TEXT NOT NULL, `materialId` TEXT NOT NULL, " +
          "`materialName` TEXT NOT NULL, `dateEpoch` INTEGER NOT NULL, `dateStr` TEXT NOT NULL, `unitName` TEXT NOT NULL, " +
          "`unitsSold` REAL NOT NULL, `weightPerUnitKg` REAL NOT NULL, `pricePerUnit` REAL NOT NULL, `totalKg` REAL NOT NULL, " +
          "`totalAmount` REAL NOT NULL, `buyerMode` TEXT NOT NULL, `buyerId` TEXT, `buyerName` TEXT, `isDeleted` INTEGER NOT NULL, " +
          "`deletedAt` INTEGER, `syncPending` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
      )
    }
  }

  /** Every known step, oldest first. */
  val all: Array<Migration> = arrayOf(MIGRATION_10_11)
}

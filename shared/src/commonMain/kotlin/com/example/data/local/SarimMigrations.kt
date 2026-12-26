package com.example.data.local

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Single cross-platform Room migration catalog shared by Android, Desktop, and iOS.
 * Uses connection-based `SQLiteConnection` APIs so every platform executes identical schema upgrades.
 *
 * Note: there is no step for 9→10 because repository history starts at version 10 and no schema JSON
 * was exported; v9 databases take the destructive fallback and re-sync cleanly from Firestore.
 * Every future version bump must add its step here.
 */
object SarimMigrations {
  val MIGRATION_3_4: Migration = object : Migration(3, 4) {
    override fun migrate(connection: SQLiteConnection) {
      connection.execSQL("ALTER TABLE pending ADD COLUMN submittedByUid TEXT NOT NULL DEFAULT ''")
      connection.execSQL("ALTER TABLE pending ADD COLUMN submittedByEmail TEXT NOT NULL DEFAULT ''")
      connection.execSQL("ALTER TABLE pending ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
      connection.execSQL("ALTER TABLE app_accounts ADD COLUMN uid TEXT NOT NULL DEFAULT ''")
      connection.execSQL("ALTER TABLE app_accounts ADD COLUMN approved INTEGER NOT NULL DEFAULT 1")
      connection.execSQL("ALTER TABLE app_accounts ADD COLUMN ownerUid TEXT NOT NULL DEFAULT ''")
      connection.execSQL("ALTER TABLE app_accounts ADD COLUMN createdBy TEXT NOT NULL DEFAULT ''")
      connection.execSQL("UPDATE app_accounts SET uid = id WHERE uid = ''")
    }
  }

  val MIGRATION_4_5: Migration = object : Migration(4, 5) {
    override fun migrate(connection: SQLiteConnection) {
      connection.execSQL("ALTER TABLE sales ADD COLUMN returnValue REAL NOT NULL DEFAULT 0.0")
      connection.execSQL("ALTER TABLE sales ADD COLUMN returnUnitPrice REAL NOT NULL DEFAULT 0.0")
      connection.execSQL("ALTER TABLE sales ADD COLUMN isRepTransfer INTEGER NOT NULL DEFAULT 0")
      connection.execSQL("ALTER TABLE sales ADD COLUMN repTransferFrom TEXT")
      connection.execSQL("ALTER TABLE sales ADD COLUMN supplyDate TEXT NOT NULL DEFAULT ''")
    }
  }

  val MIGRATION_5_6: Migration = object : Migration(5, 6) {
    override fun migrate(connection: SQLiteConnection) {
      connection.execSQL("ALTER TABLE customers ADD COLUMN locationConfirmed INTEGER NOT NULL DEFAULT 0")
    }
  }

  val MIGRATION_6_7: Migration = object : Migration(6, 7) {
    override fun migrate(connection: SQLiteConnection) {
      for (t in listOf("production", "sales", "transactions", "expenses", "calculator")) {
        connection.execSQL("ALTER TABLE $t ADD COLUMN isEdited INTEGER NOT NULL DEFAULT 0")
        connection.execSQL("ALTER TABLE $t ADD COLUMN editedAt TEXT")
        connection.execSQL("ALTER TABLE $t ADD COLUMN isMerged INTEGER NOT NULL DEFAULT 0")
      }
      connection.execSQL("ALTER TABLE production ADD COLUMN managedBy TEXT")
      connection.execSQL("ALTER TABLE sales ADD COLUMN transferFrom TEXT")
      connection.execSQL("ALTER TABLE transactions ADD COLUMN createdBy TEXT")
      connection.execSQL("ALTER TABLE expenses ADD COLUMN createdBy TEXT")
    }
  }

  val MIGRATION_7_8: Migration = object : Migration(7, 8) {
    override fun migrate(connection: SQLiteConnection) {
      connection.execSQL("ALTER TABLE sales ADD COLUMN mergedSummaryJson TEXT NOT NULL DEFAULT ''")
    }
  }

  val MIGRATION_8_9: Migration = object : Migration(8, 9) {
    override fun migrate(connection: SQLiteConnection) {
      connection.execSQL("ALTER TABLE sales ADD COLUMN creditReceivedDate TEXT")
      connection.execSQL("ALTER TABLE sales ADD COLUMN creditReceivedTime TEXT")
      connection.execSQL("ALTER TABLE sales ADD COLUMN creditReceivedManually INTEGER NOT NULL DEFAULT 0")
    }
  }

  /** Adds the raw-material sale (sold raw material) table. Idempotent. */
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

  /** The raw material sale table takes its new name; rows are kept. */
  val MIGRATION_11_12: Migration = object : Migration(11, 12) {
    override fun migrate(connection: SQLiteConnection) {
      connection.execSQL("ALTER TABLE `raw_material_distributions` RENAME TO `raw_material_sales`")
    }
  }

  /** Every known migration step, oldest first, shared by Android, Desktop, and iOS. */
  val all: Array<Migration> = arrayOf(
    MIGRATION_3_4,
    MIGRATION_4_5,
    MIGRATION_5_6,
    MIGRATION_6_7,
    MIGRATION_7_8,
    MIGRATION_8_9,
    MIGRATION_10_11,
    MIGRATION_11_12,
  )
}

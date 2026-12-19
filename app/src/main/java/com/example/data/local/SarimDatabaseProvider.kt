package com.example.data.local

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Android database builder + on-device schema migrations. The [SarimDatabase] schema itself lives in
 * the multiplatform `shared` module; desktop and iOS build their own instances and use the shared `SarimMigrations`.
 */
object SarimDatabaseProvider {
    val MIGRATION_3_4 = object : Migration(3, 4) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE pending ADD COLUMN submittedByUid TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE pending ADD COLUMN submittedByEmail TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE pending ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE app_accounts ADD COLUMN uid TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE app_accounts ADD COLUMN approved INTEGER NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE app_accounts ADD COLUMN ownerUid TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE app_accounts ADD COLUMN createdBy TEXT NOT NULL DEFAULT ''")
        db.execSQL("UPDATE app_accounts SET uid = id WHERE uid = ''")
      }
    }

    val MIGRATION_4_5 = object : Migration(4, 5) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE sales ADD COLUMN returnValue REAL NOT NULL DEFAULT 0.0")
        db.execSQL("ALTER TABLE sales ADD COLUMN returnUnitPrice REAL NOT NULL DEFAULT 0.0")
        db.execSQL("ALTER TABLE sales ADD COLUMN isRepTransfer INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE sales ADD COLUMN repTransferFrom TEXT")
        db.execSQL("ALTER TABLE sales ADD COLUMN supplyDate TEXT NOT NULL DEFAULT ''")
      }
    }

    val MIGRATION_5_6 = object : Migration(5, 6) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE customers ADD COLUMN locationConfirmed INTEGER NOT NULL DEFAULT 0")
      }
    }

    val MIGRATION_6_7 = object : Migration(6, 7) {
      override fun migrate(db: SupportSQLiteDatabase) {
        // Flags / badges: edited, merged, creator ("created by") and production manager.
        for (t in listOf("production", "sales", "transactions", "expenses", "calculator")) {
          db.execSQL("ALTER TABLE $t ADD COLUMN isEdited INTEGER NOT NULL DEFAULT 0")
          db.execSQL("ALTER TABLE $t ADD COLUMN editedAt TEXT")
          db.execSQL("ALTER TABLE $t ADD COLUMN isMerged INTEGER NOT NULL DEFAULT 0")
        }
        db.execSQL("ALTER TABLE production ADD COLUMN managedBy TEXT")
        db.execSQL("ALTER TABLE sales ADD COLUMN transferFrom TEXT")
        db.execSQL("ALTER TABLE transactions ADD COLUMN createdBy TEXT")
        db.execSQL("ALTER TABLE expenses ADD COLUMN createdBy TEXT")
      }
    }

    val MIGRATION_7_8 = object : Migration(7, 8) {
      override fun migrate(db: SupportSQLiteDatabase) {
        // Keep the `mergedSummary` of year-close merged sales so cash/credit maths can use it.
        db.execSQL("ALTER TABLE sales ADD COLUMN mergedSummaryJson TEXT NOT NULL DEFAULT ''")
      }
    }

    val MIGRATION_8_9 = object : Migration(8, 9) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE sales ADD COLUMN creditReceivedDate TEXT")
        db.execSQL("ALTER TABLE sales ADD COLUMN creditReceivedTime TEXT")
        db.execSQL("ALTER TABLE sales ADD COLUMN creditReceivedManually INTEGER NOT NULL DEFAULT 0")
      }
    }

    val MIGRATION_10_11 = object : Migration(10, 11) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `raw_material_distributions` (`id` TEXT NOT NULL, `materialId` TEXT NOT NULL, " +
            "`materialName` TEXT NOT NULL, `dateEpoch` INTEGER NOT NULL, `dateStr` TEXT NOT NULL, `unitName` TEXT NOT NULL, " +
            "`unitsSold` REAL NOT NULL, `weightPerUnitKg` REAL NOT NULL, `pricePerUnit` REAL NOT NULL, `totalKg` REAL NOT NULL, " +
            "`totalAmount` REAL NOT NULL, `buyerMode` TEXT NOT NULL, `buyerId` TEXT, `buyerName` TEXT, `isDeleted` INTEGER NOT NULL, " +
            "`deletedAt` INTEGER, `syncPending` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        )
      }
    }

    @Volatile private var INSTANCE: SarimDatabase? = null

    fun getInstance(context: Context): SarimDatabase {
      return INSTANCE ?: synchronized(this) {
        INSTANCE ?: Room.databaseBuilder(
          context.applicationContext,
          SarimDatabase::class.java,
          "naswar_dealers.sqlite",
        )
          .addMigrations(MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_10_11)
          .fallbackToDestructiveMigration(true)
          .build()
          .also { INSTANCE = it }
      }
    }
}

package com.example.data.local

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import com.example.data.local.codec.SafeSqliteCacheReader


@Database(
  entities = [
    SchemaVersionEntity::class,
    KvStoreEntity::class,
    NdappOutboxEntity::class,
    StoreEntity::class,
    RawMaterialEntity::class,
    RawMaterialPurchaseEntity::class,
    RawMaterialDistributionEntity::class,
    FormulaEntity::class,
    FactoryBatchEntity::class,
    ProductionEntryEntity::class,
    CustomerEntity::class,
    SaleTransactionEntity::class,
    PaymentEntityRecord::class,
    PaymentTransactionEntity::class,
    ExpenseRecordEntity::class,
    ReturnLogEntity::class,
    DailyLedgerEntity::class,
    CalculatorSettlementEntity::class,
    StockTransferEntity::class,
    PaymentTransferEntity::class,
    SavedMixCalcEntity::class,
    ApprovalRequestEntity::class,
    AppAccountEntity::class,
    DeletionTombstoneEntity::class,
    PhotoRecordEntity::class,
  ],
  version = 11,
  exportSchema = false,
)
@ConstructedBy(SarimDatabaseConstructor::class)
abstract class SarimDatabase : RoomDatabase() {
  abstract fun dao(): SarimDao

  val safeReader: SafeSqliteCacheReader by lazy { SafeSqliteCacheReader(dao()) }

  companion object {
    const val SCHEMA_VERSION = 11

  }
}

/** Room KMP generates the platform actuals for Android, Desktop JVM, and iOS. */
@Suppress("KotlinNoActualForExpect", "NO_ACTUAL_FOR_EXPECT")
expect object SarimDatabaseConstructor : RoomDatabaseConstructor<SarimDatabase> {
  override fun initialize(): SarimDatabase
}

package com.example

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.example.data.local.SarimMigrations
import org.junit.Assert.assertEquals
import org.junit.Test

class SarimMigrationsTest {
  private fun tableCount(conn: androidx.sqlite.SQLiteConnection): Int =
    conn.prepare("SELECT count(*) FROM sqlite_master WHERE type='table' AND name='raw_material_distributions'").use {
      it.step()
      it.getLong(0).toInt()
    }

  @Test fun migration10To11CreatesDistributionTableAndIsIdempotent() {
    val conn = BundledSQLiteDriver().open(":memory:")
    try {
      assertEquals(0, tableCount(conn))
      SarimMigrations.MIGRATION_10_11.migrate(conn)
      assertEquals(1, tableCount(conn))
      SarimMigrations.MIGRATION_10_11.migrate(conn) // IF NOT EXISTS: running twice must not fail
      conn.execSQL("INSERT INTO raw_material_distributions VALUES('1','m','Mat',0,'2026-01-01','bag',1,1,1,1,1,'CASH',NULL,NULL,0,NULL,0,0,0)")
      assertEquals(1, tableCount(conn))
    } finally {
      conn.close()
    }
  }

  @Test fun migration11To12RenamesTheSaleTableAndKeepsRows() {
    val conn = BundledSQLiteDriver().open(":memory:")
    try {
      SarimMigrations.MIGRATION_10_11.migrate(conn)
      conn.execSQL("INSERT INTO raw_material_distributions VALUES('1','m','Mat',0,'2026-01-01','bag',1,1,1,1,1,'CASH',NULL,NULL,0,NULL,0,0,0)")
      SarimMigrations.MIGRATION_11_12.migrate(conn)
      assertEquals(0, tableCount(conn))
      conn.prepare("SELECT count(*) FROM raw_material_sales").use {
        it.step()
        assertEquals(1L, it.getLong(0))
      }
    } finally {
      conn.close()
    }
  }
}

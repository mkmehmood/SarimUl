package com.example.data.repository

import com.example.data.local.*
import java.util.Locale

data class FormulaCostSummary(
  val unitWeightKg: Double,
  val rawMaterialCostPerUnit: Double,
  val totalCostPerUnit: Double,
  /**
   * Real cost per kg used by sales / profit maths. Matches the web chain:
   * (total cost per unit / cost-adjustment factor) / kg per unit.
   */
  val costPerKgAdjusted: Double,
  /** Web "Cost per kg (Sales/Calc)" card figure: total cost per unit / cost-adjustment factor. */
  val salesCalcCost: Double = 0.0,
  /** Additional cost carried in from linked sub-formulas (shown separately on the web card). */
  val linkedAdditionalCost: Double = 0.0,
  val problems: List<FormulaProblem> = emptyList(),
)

object FormulaCalculator {
  fun toEngine(formula: FormulaEntity): EngineFormula = EngineFormula(
    id = formula.id,
    name = formula.name,
    ingredients = JsonCodecs.decodeIngredients(formula.ingredientsJson),
    additionalCost = formula.additionalCostPerUnit,
    factor = formula.costAdjustmentFactor,
  )

  fun engineFormulas(all: Map<String, FormulaEntity>): Map<String, EngineFormula> =
    all.mapValues { toEngine(it.value) }

  fun engineMaterials(all: Map<String, RawMaterialEntity>): Map<String, EngineMaterial> =
    all.mapValues { EngineMaterial(it.value.id, it.value.name, it.value.avgCostPerKg) }

  fun describe(
    formula: FormulaEntity,
    allFormulas: Map<String, FormulaEntity>,
    allMaterials: Map<String, RawMaterialEntity>,
  ): FormulaDescription = SarimFormulaEngine.describe(toEngine(formula), engineFormulas(allFormulas), engineMaterials(allMaterials))

  @Suppress("UNUSED_PARAMETER")
  fun computeFormulaSummary(
    formula: FormulaEntity,
    allFormulas: Map<String, FormulaEntity>,
    allMaterials: Map<String, RawMaterialEntity>,
    visited: Set<String> = emptySet(),
  ): FormulaCostSummary {
    val d = describe(formula, allFormulas, allMaterials)
    return FormulaCostSummary(
      unitWeightKg = d.weight,
      rawMaterialCostPerUnit = d.raw,
      totalCostPerUnit = d.perUnit,
      costPerKgAdjusted = if (d.weight > 0.0001) d.perKg / d.weight else 0.0,
      salesCalcCost = d.perKg,
      linkedAdditionalCost = d.extraCost,
      problems = d.problems,
    )
  }

  /** Raw-material kg needed for [units] of [formula], linked formulas expanded (web `flattenFormula` x units). */
  fun flattenRawMaterials(
    formula: FormulaEntity,
    units: Double,
    allFormulas: Map<String, FormulaEntity>,
    allMaterials: Map<String, RawMaterialEntity>,
    visited: Set<String> = emptySet(),
  ): Map<String, Double> {
    if (units <= 0.0) return emptyMap()
    val flat = SarimFormulaEngine.flatten(toEngine(formula), engineFormulas(allFormulas), engineMaterials(allMaterials), visited.toList())
    val out = LinkedHashMap<String, Double>()
    flat.items.forEach { out[it.id] = (out[it.id] ?: 0.0) + it.quantity * units }
    return out
  }
}

object SarimSeedHelper {
  suspend fun ensureStructuralDefaults(dao: SarimDao) {
    val now = System.currentTimeMillis()
    if (dao.getSchemaVersion() == null) {
      dao.upsertSchemaVersion(SchemaVersionEntity(version = SarimDatabase.SCHEMA_VERSION, upgradedAt = now))
    }

    if (dao.getKvMetaByUserKey("dbready") == null) {
      dao.upsertKv(KvStoreEntity(fullKey = "dbready", userKey = "dbready", rowType = "meta", value = "true", ts = now, createdAt = now))
      if (dao.getKvMetaByUserKey("categories") == null) {
        dao.upsertKv(KvStoreEntity(fullKey = "categories", userKey = "categories", rowType = "settings", value = "[\"Operating Expense\"]", ts = now, createdAt = now))
      }
      if (dao.getKvMetaByUserKey("field_expense_categories") == null) {
        dao.upsertKv(KvStoreEntity(fullKey = "field_expense_categories", userKey = "field_expense_categories", rowType = "settings", value = "[\"Fuel\",\"Food\",\"Toll\"]", ts = now, createdAt = now))
      }
      if (dao.getKvMetaByUserKey("commission_categories") == null) {
        dao.upsertKv(KvStoreEntity(fullKey = "commission_categories", userKey = "commission_categories", rowType = "settings", value = "[\"Standard Commission\"]", ts = now, createdAt = now))
      }
    }

    val existingMaterials = dao.getAllRawMaterials()
    if (existingMaterials.none { it.name.equals("CHORA", ignoreCase = true) }) {
      dao.upsertRawMaterial(
        RawMaterialEntity(
          id = "mat_chora",
          name = "CHORA",
          unitName = "kg",
          conversionFactorKg = 1.0,
          stockKg = 0.0,
          collectedKg = 0.0,
          avgCostPerKg = 0.0,
          syncPending = false,
          createdAt = 0L,
          updatedAt = 0L,
        )
      )
    }

    val existingFormulas = dao.getAllFormulas()
    if (existingFormulas.isEmpty()) {
      dao.upsertFormula(
        FormulaEntity(
          id = "formula_standard",
          name = "STANDARD",
          additionalCostPerUnit = 750.0,
          costAdjustmentFactor = 1.0,
          ingredientsJson = "[]",
          unitsAvailable = 0.0,
          unitsUsed = 0.0,
          syncPending = false,
          createdAt = 0L,
          updatedAt = 0L,
        )
      )
      dao.upsertFormula(
        FormulaEntity(
          id = "formula_asaan",
          name = "ASAAN",
          additionalCostPerUnit = 500.0,
          costAdjustmentFactor = 1.0,
          ingredientsJson = "[]",
          unitsAvailable = 0.0,
          unitsUsed = 0.0,
          syncPending = false,
          createdAt = 0L,
          updatedAt = 0L,
        )
      )
    }

    val existingStores = dao.getAllStores()
    if (existingStores.isEmpty()) {
      dao.upsertStore(
        StoreEntity(
          storeKey = "zubair",
          name = "ZUBAIR",
          formulaId = "formula_standard",
          salePricePerKg = 400.0,
          syncPending = false,
          updatedAt = 0L,
        )
      )
      dao.upsertStore(
        StoreEntity(
          storeKey = "mahmood",
          name = "MAHMOOD",
          formulaId = "formula_standard",
          salePricePerKg = 400.0,
          syncPending = false,
          updatedAt = 0L,
        )
      )
      dao.upsertStore(
        StoreEntity(
          storeKey = "asaan",
          name = "ASAAN",
          formulaId = "formula_asaan",
          salePricePerKg = 380.0,
          syncPending = false,
          updatedAt = 0L,
        )
      )
    }
  }

  /** Web `slugifyStoreName`: Unicode letters/digits kept, everything else becomes `_`. */
  fun slugifyStoreName(name: String): String =
    java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)
      .replace(Regex("[^\\p{L}\\p{N}]+"), "_").trim('_').ifBlank { "store" }

  /** Web `makeStoreKey`: slug, then `_2`, `_3`… until it is unused. */
  fun makeStoreKey(name: String, taken: Collection<String>): String {
    val used = taken.toSet()
    val base = slugifyStoreName(name)
    var key = base
    var n = 2
    while (key in used) key = "${base}_${n++}"
    return key
  }

  /** Web `DEFAULT_STORE_KEYS`. */
  val BUILTIN_STORE_KEYS: Set<String> = setOf("zubair", "mahmood", "asaan")
  fun isBuiltinStoreKey(key: String): Boolean = key in BUILTIN_STORE_KEYS

  /** Structural placeholder formula IDs inserted before real formulas are configured or pulled. */
  val BUILTIN_SEED_FORMULA_IDS: Set<String> = setOf("formula_standard", "formula_asaan")

  fun normalizeFormulaName(name: String): String =
    name.trim().replace(Regex("\\s+"), " ").uppercase(Locale.ROOT)

  fun storeKeyFromName(name: String): String = slugifyStoreName(name)
}

package com.example.audit

import androidx.room.ColumnInfo
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.example.data.local.*
import kotlinx.coroutines.flow.emptyFlow
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KType
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.jvm.javaMethod

/** A tiny stand-in for Room: real SQL against in-memory SQLite, DAO methods resolved from their annotations. */
class FakeRoom {
  val conn: Connection = DriverManager.getConnection("jdbc:sqlite::memory:")
  private val entities: List<KClass<*>> = listOf(
    SchemaVersionEntity::class, KvStoreEntity::class, NdappOutboxEntity::class, StoreEntity::class,
    RawMaterialEntity::class, RawMaterialPurchaseEntity::class, FormulaEntity::class, FactoryBatchEntity::class,
    ProductionEntryEntity::class, CustomerEntity::class, SaleTransactionEntity::class, PaymentEntityRecord::class,
    PaymentTransactionEntity::class, ExpenseRecordEntity::class, ReturnLogEntity::class, DailyLedgerEntity::class,
    CalculatorSettlementEntity::class, StockTransferEntity::class, PaymentTransferEntity::class,
    SavedMixCalcEntity::class, ApprovalRequestEntity::class, AppAccountEntity::class, DeletionTombstoneEntity::class,
    PhotoRecordEntity::class,
  )
  private val daoFns = SarimDao::class.memberFunctions.associateBy { it.name }

  private fun colName(p: KParameter): String =
    p.annotations.filterIsInstance<ColumnInfo>().firstOrNull()?.name?.takeIf { it.isNotBlank() } ?: p.name!!

  private fun affinity(t: KType): String = when (t.classifier) {
    Double::class, Float::class -> "REAL"
    Int::class, Long::class, Boolean::class -> "INTEGER"
    else -> "TEXT"
  }

  init {
    entities.forEach { k ->
      val table = k.findAnnotation<Entity>()!!.tableName.ifBlank { k.simpleName!! }
      val ctor = k.primaryConstructor!!
      val pk = ctor.parameters.filter { p -> p.annotations.any { it.annotationClass.simpleName == "PrimaryKey" } }
      val cols = ctor.parameters.joinToString(", ") { p ->
        val pkSingle = pk.size == 1 && pk[0] == p
        "`${colName(p)}` ${affinity(p.type)}" + if (pkSingle) " PRIMARY KEY" else ""
      }
      conn.createStatement().use { it.execute("CREATE TABLE `$table` ($cols)") }
    }
  }

  private fun tableOf(k: KClass<*>) = k.findAnnotation<Entity>()!!.tableName.ifBlank { k.simpleName!! }

  private fun bind(ps: java.sql.PreparedStatement, i: Int, v: Any?) {
    when (v) {
      null -> ps.setObject(i, null)
      is Boolean -> ps.setInt(i, if (v) 1 else 0)
      is Int -> ps.setLong(i, v.toLong())
      is Long -> ps.setLong(i, v)
      is Double -> ps.setDouble(i, v)
      is Float -> ps.setDouble(i, v.toDouble())
      else -> ps.setString(i, v.toString())
    }
  }

  private fun read(rs: ResultSet, label: String, t: KType): Any? {
    val idx = (1..rs.metaData.columnCount).firstOrNull { rs.metaData.getColumnLabel(it).equals(label, true) } ?: return MISSING
    val raw = rs.getObject(idx) ?: return null
    return when (t.classifier) {
      String::class -> raw.toString()
      Double::class -> (raw as Number).toDouble()
      Float::class -> (raw as Number).toFloat()
      Long::class -> (raw as Number).toLong()
      Int::class -> (raw as Number).toInt()
      Boolean::class -> (raw as Number).toInt() != 0
      else -> raw
    }
  }

  private fun materialize(k: KClass<*>, rs: ResultSet): Any {
    val ctor = k.primaryConstructor!!
    val args = HashMap<KParameter, Any?>()
    ctor.parameters.forEach { p ->
      val v = read(rs, colName(p), p.type)
      if (v === MISSING) { if (!p.isOptional) args[p] = null } else if (v == null && !p.type.isMarkedNullable && p.isOptional) Unit else args[p] = v
    }
    return ctor.callBy(args)
  }

  private fun scalar(rs: ResultSet, k: KClass<*>?): Any? {
    if (!rs.next()) return null
    val o = rs.getObject(1) ?: return null
    return when (k) {
      Int::class -> (o as Number).toInt(); Long::class -> (o as Number).toLong(); Double::class -> (o as Number).toDouble()
      Boolean::class -> (o as Number).toInt() != 0; String::class -> o.toString(); else -> o
    }
  }

  fun dao(): SarimDao = Proxy.newProxyInstance(SarimDao::class.java.classLoader, arrayOf(SarimDao::class.java), InvocationHandler { _, m, a -> handle(m, a ?: emptyArray()) }) as SarimDao

  private fun handle(m: Method, rawArgs: Array<Any?>): Any? {
    val fn = daoFns[m.name] ?: error("no kotlin fn ${m.name}")
    val isSuspend = rawArgs.isNotEmpty() && rawArgs.last() is kotlin.coroutines.Continuation<*>
    val args = if (isSuspend) rawArgs.dropLast(1) else rawArgs.toList()
    val names = fn.parameters.drop(1).map { it.name!! }
    val ret = fn.returnType
    val retK = ret.classifier as? KClass<*>
    if (retK == kotlinx.coroutines.flow.Flow::class) return emptyFlow<Any?>()
    m.getAnnotation(Insert::class.java)?.let { ins ->
      val items: List<Any> = (args[0] as? Collection<*>)?.filterNotNull() ?: listOf(args[0]!!)
      val verb = if (ins.onConflict == 5) "INSERT OR IGNORE" else "INSERT OR REPLACE"
      items.forEach { item ->
        val k = item::class
        val ctor = k.primaryConstructor!!
        val cols = ctor.parameters.joinToString(", ") { "`${colName(it)}`" }
        val qs = ctor.parameters.joinToString(", ") { "?" }
        conn.prepareStatement("$verb INTO `${tableOf(k)}` ($cols) VALUES ($qs)").use { ps ->
          ctor.parameters.forEachIndexed { i, p ->
            val prop = k.members.first { it.name == p.name }
            bind(ps, i + 1, prop.call(item))
          }
          ps.executeUpdate()
        }
      }
      return if (retK == List::class) items.map { 1L } else if (retK == Long::class) 1L else Unit
    }
    m.getAnnotation(Update::class.java)?.let { error("@Update not implemented for ${m.name}") }
    m.getAnnotation(Delete::class.java)?.let { error("@Delete not implemented for ${m.name}") }
    val q = m.getAnnotation(Query::class.java) ?: error("DAO method ${m.name} has no annotation")
    var sql = q.value
    val values = ArrayList<Any?>()
    val rx = Regex(":([A-Za-z_][A-Za-z0-9_]*)")
    sql = rx.replace(sql) { mr ->
      val v = args[names.indexOf(mr.groupValues[1])]
      if (v is Collection<*>) { values.addAll(v); v.joinToString(",") { "?" }.ifEmpty { "NULL" } } else { values.add(v); "?" }
    }
    val isSelect = sql.trimStart().startsWith("SELECT", true)
    conn.prepareStatement(sql).use { ps ->
      values.forEachIndexed { i, v -> bind(ps, i + 1, v) }
      if (!isSelect) { val n = ps.executeUpdate(); return if (retK == Int::class) n else Unit }
      ps.executeQuery().use { rs ->
        if (retK == List::class) {
          val ek = ret.arguments[0].type!!.classifier as KClass<*>
          val out = ArrayList<Any?>()
          while (rs.next()) out += if (ek.primaryConstructor != null && ek != String::class && ek != Long::class && ek != Double::class && ek != Int::class) materialize(ek, rs) else rs.getObject(1)
          return out
        }
        val simple = retK == Int::class || retK == Long::class || retK == Double::class || retK == Boolean::class || retK == String::class
        if (simple) return scalar(rs, retK) ?: if (ret.isMarkedNullable) null else when (retK) { Int::class -> 0; Long::class -> 0L; Double::class -> 0.0; Boolean::class -> false; else -> "" }
        return if (rs.next()) materialize(retK!!, rs) else null
      }
    }
  }

  companion object { private val MISSING = Any() }
}

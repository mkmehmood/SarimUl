package androidx.room

@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Entity(val tableName: String = "", val indices: Array<Index> = [], val primaryKeys: Array<String> = [])
@Target(AnnotationTarget.FIELD, AnnotationTarget.PROPERTY, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY_GETTER) @Retention(AnnotationRetention.RUNTIME)
annotation class PrimaryKey(val autoGenerate: Boolean = false)
@Target(AnnotationTarget.FIELD, AnnotationTarget.PROPERTY, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY_GETTER) @Retention(AnnotationRetention.RUNTIME)
annotation class ColumnInfo(val name: String = "", val index: Boolean = false, val defaultValue: String = "[value-unspecified]")
@Retention(AnnotationRetention.RUNTIME)
annotation class Index(vararg val value: String, val name: String = "", val unique: Boolean = false)
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Dao
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Insert(val onConflict: Int = 3)
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Query(val value: String)
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Update(val onConflict: Int = 3)
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Delete
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Transaction
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Database(val entities: Array<kotlin.reflect.KClass<*>> = [], val version: Int = 1, val exportSchema: Boolean = true)
object OnConflictStrategy { const val NONE = 0; const val REPLACE = 1; const val ROLLBACK = 2; const val ABORT = 3; const val FAIL = 4; const val IGNORE = 5 }
abstract class RoomDatabase

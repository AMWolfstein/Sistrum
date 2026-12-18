package com.amwolfstein.sistrum.parity.storage

import android.database.sqlite.SQLiteDatabase
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.driver.SupportSQLiteConnection
import com.amwolfstein.sistrum.library.storage.SistrumStorage

/**
 * Host-only probes for the single-connection contract. Room wraps the support
 * helper in a passthrough connection pool, so both the support database and the
 * Room connection must be the same object.
 */
internal fun supportDatabaseOf(storage: SistrumStorage): SupportSQLiteDatabase = storage.database.openHelper.writableDatabase

internal fun frameworkConnectionPoolSize(storage: SistrumStorage): Int {
    val support = supportDatabaseOf(storage)
    val delegateField = support.javaClass.getDeclaredField("delegate").apply { isAccessible = true }
    val delegate = delegateField.get(support) as SQLiteDatabase
    val poolField = SQLiteDatabase::class.java.getDeclaredField("mConnectionPoolLocked").apply { isAccessible = true }
    val pool = poolField.get(delegate)
    val sizeField = pool.javaClass.getDeclaredField("mMaxConnectionPoolSize").apply { isAccessible = true }
    return sizeField.getInt(pool)
}

internal fun roomSupportDatabase(storage: SistrumStorage): SupportSQLiteDatabase {
    val managerField = RoomDatabase::class.java.getDeclaredField("connectionManager").apply { isAccessible = true }
    val manager = managerField.get(storage.database)
    val poolField = manager.javaClass.getDeclaredField("connectionPool").apply { isAccessible = true }
    val pool = poolField.get(manager)
    val connectionField = pool.javaClass.getDeclaredField("connection").apply { isAccessible = true }
    val connection = (connectionField.get(pool) as Lazy<*>).value as SupportSQLiteConnection
    return connection.db
}

internal fun pragmaInt(
    db: SupportSQLiteDatabase,
    sql: String,
): Int = db.query(sql).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else -1 }

internal fun pragmaText(
    db: SupportSQLiteDatabase,
    sql: String,
): String = db.query(sql).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }

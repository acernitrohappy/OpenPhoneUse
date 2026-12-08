package com.phoneuse.digest

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.phoneuse.security.KeystoreSecretBox
import com.phoneuse.understand.SqlPort
import com.phoneuse.understand.SqlRow

/**
 * `digest.db` in the app's private storage (not backed up: allowBackup is off). Kept apart from chat.db so the
 * digest needs no change to that schema and can be wiped on its own.
 */
internal class DigestDb private constructor(context: Context) : SQLiteOpenHelper(context, NAME, null, DigestSql.VERSION), SqlPort {
    override fun onCreate(db: SQLiteDatabase) {
        DigestSql.CREATE.forEach(db::execSQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // K57: version 2 adds is_channel and the counts table; every step keeps the rows already kept.
        DigestSql.upgrade(oldVersion).forEach(db::execSQL)
    }

    override fun exec(sql: String, args: List<Any?>) = writableDatabase.execSQL(sql, args.map(::bind).toTypedArray())

    override fun insert(sql: String, args: List<Any?>): Long {
        val w = writableDatabase
        w.execSQL(sql, args.map(::bind).toTypedArray())
        return w.rawQuery("SELECT last_insert_rowid()", null).use { c -> c.moveToFirst(); c.getLong(0) }
    }

    override fun <T> query(sql: String, args: List<Any?>, row: (SqlRow) -> T): List<T> =
        readableDatabase.rawQuery(sql, args.map { it?.toString() }.toTypedArray()).use { c ->
            val r = object : SqlRow {
                override fun long(i: Int): Long? = if (c.isNull(i)) null else c.getLong(i)
                override fun string(i: Int): String? = if (c.isNull(i)) null else c.getString(i)
            }
            buildList { while (c.moveToNext()) add(row(r)) }
        }

    override fun <T> transaction(block: () -> T): T {
        val w = writableDatabase
        w.beginTransaction()
        try {
            val v = block()
            w.setTransactionSuccessful()
            return v
        } finally {
            w.endTransaction()
        }
    }

    private fun bind(a: Any?): Any? = when (a) {
        is Boolean -> if (a) 1L else 0L
        is Int -> a.toLong()
        else -> a
    }

    companion object {
        const val NAME = "digest.db"

        /** Keystore alias of the journal's key; a key reset only makes old rows unreadable (they are left out). */
        private const val KEY_ALIAS = "golos_digest"

        @Volatile private var journal: DigestJournal? = null

        /** The one journal of the process, shared by the notification listener and the daily_digest tool. */
        fun journal(context: Context): DigestJournal = journal ?: synchronized(this) {
            journal ?: DigestJournal(DigestDb(context.applicationContext), KeystoreSecretBox(KEY_ALIAS)).also { journal = it }
        }
    }
}

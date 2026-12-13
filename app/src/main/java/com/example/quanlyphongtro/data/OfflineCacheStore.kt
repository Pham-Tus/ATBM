package com.example.quanlyphongtro.data

import android.content.ContentValues
import android.content.Context
import com.example.quanlyphongtro.security.DatabaseKeyProvider
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper
import java.io.File

/**
 * [ATBM - YC 2, 6] Kho Cache SQLCipher chỉ đọc khi mất kết nối mạng (`qlpt_online_cache.db`).
 *
 * - Toàn bộ file cơ sở dữ liệu được mã hóa AES-256 bằng SQLCipher với passphrase lấy từ Android Keystore
 *   ([DatabaseKeyProvider.getPassphraseBytes]).
 * - Chỉ lưu bản chụp JSON đã làm sạch cho các danh sách đọc (`rooms`, `tenants_masked`, `invoices`,
 *   `dashboard`, `settings`, `portal`). Tuyệt đối KHÔNG lưu mật khẩu hay CCCD bản rõ.
 * - Gọi [clearAll] ngay khi đăng xuất hoặc bị thu hồi phiên để tài khoản kế tiếp không nhìn thấy dữ liệu cũ.
 */
class OfflineCacheStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DATABASE_NAME,
    loadSqlCipherAndPassphrase(context),
    null,
    DATABASE_VERSION,
    0,
    null,
    null,
    false
) {

    private val appContext = context.applicationContext

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_CACHE (
                $COL_KEY TEXT PRIMARY KEY,
                $COL_PAYLOAD TEXT NOT NULL,
                $COL_UPDATED_AT INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_CACHE")
        onCreate(db)
    }

    @Synchronized
    fun put(key: String, json: String) {
        require(key in ALLOWED_KEYS) { "Khóa cache không nằm trong danh sách cho phép: $key" }
        val values = ContentValues().apply {
            put(COL_KEY, key)
            put(COL_PAYLOAD, json)
            put(COL_UPDATED_AT, System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict(TABLE_CACHE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun get(key: String): String? {
        if (key !in ALLOWED_KEYS) return null
        readableDatabase.query(
            TABLE_CACHE,
            arrayOf(COL_PAYLOAD),
            "$COL_KEY = ?",
            arrayOf(key),
            null,
            null,
            null
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    @Synchronized
    fun getUpdatedAt(key: String): Long? {
        if (key !in ALLOWED_KEYS) return null
        readableDatabase.query(
            TABLE_CACHE,
            arrayOf(COL_UPDATED_AT),
            "$COL_KEY = ?",
            arrayOf(key),
            null,
            null,
            null
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getLong(0) else null
        }
    }

    @Synchronized
    fun clearAll() {
        writableDatabase.delete(TABLE_CACHE, null, null)
    }

    /**
     * [ATBM - YC 6] Xuất snapshot nhất quán sang [target] qua `sqlcipher_export`, vẫn mã hóa bằng cùng passphrase.
     */
    @Synchronized
    fun backupTo(target: File) {
        if (target.exists()) target.delete()
        val db = writableDatabase
        val passphrase = DatabaseKeyProvider.getPassphrase(appContext)
        val path = target.absolutePath.replace("'", "''")
        db.rawExecSQL("ATTACH DATABASE '$path' AS backup KEY '$passphrase'")
        try {
            db.rawExecSQL("SELECT sqlcipher_export('backup')")
            db.rawExecSQL("PRAGMA backup.user_version = $DATABASE_VERSION")
        } finally {
            db.rawExecSQL("DETACH DATABASE backup")
        }
    }

    companion object {
        const val DATABASE_NAME = "qlpt_online_cache.db"
        const val DATABASE_VERSION = 1

        const val TABLE_CACHE = "encrypted_cache"
        private const val COL_KEY = "cache_key"
        private const val COL_PAYLOAD = "json_payload"
        private const val COL_UPDATED_AT = "updated_at"

        const val KEY_HOUSES = "houses"
        const val KEY_ROOMS = "rooms"
        const val KEY_TENANTS_MASKED = "tenants_masked"
        const val KEY_INVOICES = "invoices"
        const val KEY_DASHBOARD = "dashboard"
        const val KEY_SETTINGS = "settings"
        const val KEY_PORTAL = "portal"

        private val ALLOWED_KEYS = setOf(
            KEY_HOUSES,
            KEY_ROOMS,
            KEY_TENANTS_MASKED,
            KEY_INVOICES,
            KEY_DASHBOARD,
            KEY_SETTINGS,
            KEY_PORTAL
        )

        @Volatile
        private var sqlCipherLoaded = false

        private fun ensureSqlCipherLoaded() {
            if (!sqlCipherLoaded) {
                synchronized(this) {
                    if (!sqlCipherLoaded) {
                        System.loadLibrary("sqlcipher")
                        sqlCipherLoaded = true
                    }
                }
            }
        }

        private fun loadSqlCipherAndPassphrase(context: Context): ByteArray {
            ensureSqlCipherLoaded()
            return DatabaseKeyProvider.getPassphraseBytes(context)
        }

        /**
         * Lớp phòng thủ chiều sâu: đảm bảo bất kỳ CCCD nào ghi vào cache luôn ở dạng đã che (`********2345`).
         */
        fun maskIdCardForCache(idCard: String): String {
            val trimmed = idCard.trim()
            if (trimmed.isEmpty() || trimmed.contains('*')) return trimmed
            return if (trimmed.length <= 4) {
                "*".repeat(trimmed.length)
            } else {
                "*".repeat(trimmed.length - 4) + trimmed.takeLast(4)
            }
        }
    }
}

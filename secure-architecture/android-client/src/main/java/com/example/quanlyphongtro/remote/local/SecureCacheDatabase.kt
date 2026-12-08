package com.example.quanlyphongtro.remote.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.quanlyphongtro.security.DatabaseKeyProvider
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * [YC 2] Cache offline bằng Room, toàn bộ file DB được mã hóa SQLCipher (AES-256).
 * Passphrase sinh ngẫu nhiên, được bọc bằng khóa Android Keystore (DatabaseKeyProvider) – không hardcode.
 * Cache chỉ giữ dữ liệu cần để xem offline; KHÔNG cache CCCD / STK ngân hàng (giảm thiểu dữ liệu).
 */
@Entity(tableName = "cached_invoices")
data class CachedInvoice(
    @PrimaryKey val id: Long,
    val roomId: Long,
    val period: String,
    val total: Long,
    val status: String,
    val syncedAt: Long
)

@Dao
interface CachedInvoiceDao {
    @Query("SELECT * FROM cached_invoices ORDER BY period DESC")
    suspend fun all(): List<CachedInvoice>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(items: List<CachedInvoice>)

    @Query("DELETE FROM cached_invoices")
    suspend fun clear()
}

@Database(entities = [CachedInvoice::class], version = 1, exportSchema = false)
abstract class SecureCacheDatabase : RoomDatabase() {
    abstract fun invoices(): CachedInvoiceDao

    companion object {
        @Volatile private var instance: SecureCacheDatabase? = null

        fun get(context: Context): SecureCacheDatabase = instance ?: synchronized(this) {
            instance ?: run {
                System.loadLibrary("sqlcipher")
                val factory = SupportOpenHelperFactory(DatabaseKeyProvider.getPassphraseBytes(context))
                Room.databaseBuilder(context.applicationContext, SecureCacheDatabase::class.java, "qlpt_cache_secure.db")
                    .openHelperFactory(factory)
                    .build()
                    .also { instance = it }
            }
        }
    }
}

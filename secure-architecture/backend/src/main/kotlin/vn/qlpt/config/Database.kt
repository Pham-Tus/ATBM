package vn.qlpt.config

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.sql.Connection

object Database {
    @Volatile
    private var currentDataSource: HikariDataSource? = null

    val dataSource: HikariDataSource
        get() = currentDataSource ?: synchronized(this) {
            currentDataSource ?: createDataSource().also { currentDataSource = it }
        }

    private fun createDataSource(): HikariDataSource =
        HikariDataSource(HikariConfig().apply {
            jdbcUrl = AppConfig.dbUrl
            username = AppConfig.dbUser
            password = AppConfig.dbPassword
            maximumPoolSize = 10
        })

    @Synchronized
    fun reset() {
        currentDataSource?.close()
        currentDataSource = null
    }

    /** Chạy trong 1 transaction; luôn dùng PreparedStatement (tham số hóa) để chống SQL Injection. */
    fun <T> tx(block: (Connection) -> T): T = dataSource.connection.use { conn ->
        conn.autoCommit = false
        try {
            block(conn).also { conn.commit() }
        } catch (e: Exception) {
            conn.rollback()
            throw e
        }
    }
}

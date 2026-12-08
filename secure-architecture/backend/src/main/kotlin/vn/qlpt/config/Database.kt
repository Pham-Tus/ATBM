package vn.qlpt.config

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.sql.Connection

object Database {
    val dataSource: HikariDataSource by lazy {
        HikariDataSource(HikariConfig().apply {
            jdbcUrl = AppConfig.dbUrl          // sslmode=verify-full: kết nối DB cũng phải mã hóa TLS
            username = AppConfig.dbUser
            password = AppConfig.dbPassword
            maximumPoolSize = 10
        })
    }

    /** Chạy trong 1 transaction; luôn dùng PreparedStatement (tham số hóa) để chống SQL Injection. */
    fun <T> tx(block: (Connection) -> T): T = dataSource.connection.use { conn ->
        conn.autoCommit = false
        try {
            block(conn).also { conn.commit() }
        } catch (e: Exception) {
            conn.rollback(); throw e
        }
    }
}

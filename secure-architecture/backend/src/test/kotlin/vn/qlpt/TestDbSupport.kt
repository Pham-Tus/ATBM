package vn.qlpt

import io.ktor.server.testing.ApplicationTestBuilder
import vn.qlpt.config.Database
import vn.qlpt.config.DatabaseSeeder
import java.util.Base64

/**
 * Hỗ trợ kiểm thử đơn vị Backend trên H2 in-memory ở chế độ tương thích PostgreSQL.
 */
object TestDbSupport {
    private val TEST_JWT_SECRET_B64 = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val TEST_PII_KEY_B64 = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 33).toByte() })
    private val TEST_PII_INDEX_KEY_B64 = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 65).toByte() })

    init {
        configureTestProperties()
    }

    fun configureTestProperties() {
        System.setProperty(
            "QLPT_DB_URL",
            "jdbc:h2:mem:qlpt;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1"
        )
        System.setProperty("QLPT_DB_USER", "sa")
        System.setProperty("QLPT_DB_PASSWORD", "sa")
        System.setProperty("QLPT_JWT_SECRET_B64", TEST_JWT_SECRET_B64)
        System.setProperty("QLPT_PII_KEY_B64", TEST_PII_KEY_B64)
        System.setProperty("QLPT_PII_INDEX_KEY_B64", TEST_PII_INDEX_KEY_B64)
        System.setProperty("QLPT_PAYMENT_WEBHOOK_SECRET", "test-webhook-secret-key-256-bit-demo")
        System.setProperty("QLPT_INITIAL_PASSWORD", "123456")
        System.clearProperty("QLPT_S3_BUCKET")
    }

    @Synchronized
    fun resetAndSeed() {
        configureTestProperties()
        Database.reset()
        Database.tx { conn ->
            conn.createStatement().use { it.execute("DROP ALL OBJECTS") }
        }
        Database.reset()
        DatabaseSeeder.initAndSeed()
    }

    fun configureApp(builder: ApplicationTestBuilder) {
        resetAndSeed()
        builder.application {
            module()
        }
    }
}

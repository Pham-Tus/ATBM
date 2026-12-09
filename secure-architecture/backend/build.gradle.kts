// Backend mẫu (Kotlin + Ktor) cho ứng dụng Quản lý phòng trọ – phục vụ Mục tiêu B môn ATBM.
plugins {
    kotlin("jvm") version "2.2.0"
    kotlin("plugin.serialization") version "2.2.0"
    application
}

application { mainClass.set("vn.qlpt.ApplicationKt") }

repositories { mavenCentral() }

val ktor = "3.2.3"

dependencies {
    implementation("io.ktor:ktor-server-netty:$ktor")
    implementation("io.ktor:ktor-server-auth:$ktor")
    implementation("io.ktor:ktor-server-auth-jwt:$ktor")          // JWT (com.auth0:java-jwt)
    implementation("io.ktor:ktor-server-rate-limit:$ktor")        // Rate limiting
    implementation("io.ktor:ktor-server-content-negotiation:$ktor")
    implementation("io.ktor:ktor-serialization-kotlinx-json:$ktor")
    implementation("io.ktor:ktor-server-status-pages:$ktor")
    implementation("io.ktor:ktor-server-default-headers:$ktor")
    implementation("io.ktor:ktor-server-forwarded-header:$ktor")

    implementation("org.postgresql:postgresql:42.7.7")
    implementation("com.zaxxer:HikariCP:6.3.0")
    implementation("at.favre.lib:bcrypt:0.10.2")                  // băm mật khẩu (cost 12)
    implementation("software.amazon.awssdk:s3:2.31.77")            // S3 / MinIO presigned URL
    implementation("ch.qos.logback:logback-classic:1.5.18")

    testImplementation("io.ktor:ktor-server-test-host:$ktor")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.2.0")
    testImplementation("com.h2database:h2:2.3.232")
}

sourceSets {
    main {
        resources.srcDir("db")
    }
}

kotlin { jvmToolchain(17) }

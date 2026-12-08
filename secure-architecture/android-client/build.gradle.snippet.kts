// Đoạn cấu hình bổ sung vào app/build.gradle.kts khi chuyển sang mô hình client–server.
android {
    defaultConfig {
        // [YC 5] Chỉ đưa URL công khai vào BuildConfig; KHÔNG đưa secret thanh toán / API key quản trị / chuỗi kết nối DB.
        buildConfigField("String", "API_BASE_URL", "\"https://api.quanlyphongtro.vn/\"")
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            optimization { enable = true }   // R8: shrink + obfuscate + optimize
        }
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")
    implementation("net.zetetic:sqlcipher-android:4.19.1")   // Room + SQLCipher
    implementation("androidx.sqlite:sqlite:2.7.0")
}

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.quanlyphongtro"
    compileSdk {
        version = release(37) {
            minorApiLevel = 0
        }
    }

    defaultConfig {
        applicationId = "com.example.quanlyphongtro"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        buildConfigField("String", "API_BASE_URL", "\"https://10.0.2.2:8443/\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            // [ATBM - YC 5] Bật R8: thu gọn + làm rối mã (obfuscation) + tối ưu cho bản release.
            // Quy tắc keep bổ sung nằm trong src/main/keepRules/rules.keep
            optimization {
                enable = true
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    // [ATBM - YC 2] SQLCipher: mã hóa toàn bộ file SQLite bằng AES-256
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)
    // [ATBM - YC 6] WorkManager: lập lịch sao lưu tự động định kỳ
    implementation(libs.androidx.work.runtime.ktx)
    // [ATBM - YC 4] Networking HTTPS (Retrofit + Gson + OkHttp) & Kotlin Coroutines
    implementation(libs.retrofit)
    implementation(libs.retrofit.converter.gson)
    implementation(libs.okhttp)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    // QR Code generation (Chủ trọ) & Camera QR Scanner (Khách thuê)
    implementation(libs.zxing.android.embedded)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
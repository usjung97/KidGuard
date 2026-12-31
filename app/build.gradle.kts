import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kidguard.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kidguard.app"
        minSdk = 29          // Android 10: 프라이빗 DNS 설정 차단 등 필요한 제한이 여기서부터 있음
        targetSdk = 35
        versionCode = 1
        versionName = "0.1-poc"
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation("com.google.zxing:core:3.5.3") // OTP 앱 등록용 QR 코드
}

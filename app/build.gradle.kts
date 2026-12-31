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
        // 자동 릴리스(.github/workflows/release.yml)가 태그와 빌드 번호를 넘겨준다.
        versionCode = (findProperty("kgVersionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("kgVersionName") as String?) ?: "0.1-poc"
    }

    // 서명: KIDGUARD_KEYSTORE 등 환경 변수가 있으면 그 고정 키로, 없으면 이 컴퓨터의 임시 디버그 키로.
    // 모든 버전을 같은 키로 서명해야 업데이트가 설치된다 (README "자동 릴리스" 참고).
    val keystore = System.getenv("KIDGUARD_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (keystore != null) create("kidguard") {
            storeFile = keystore
            storePassword = System.getenv("KIDGUARD_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KIDGUARD_KEY_ALIAS")
            keyPassword = System.getenv("KIDGUARD_KEY_PASSWORD")
        }
    }
    buildTypes {
        // 기술 검증 기간에는 debug 빌드(검증용 해제 버튼 포함)를 배포하되, 고정 키가 있으면 그 키로 서명한다.
        getByName("debug") { if (keystore != null) signingConfig = signingConfigs.getByName("kidguard") }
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

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// 부모 폰 앱: 아들 폰에 명령 문자를 보내고 답장을 읽어 상태를 보여 준다.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kidguard.parent"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kidguard.parent"
        minSdk = 29
        targetSdk = 35
        // 자동 릴리스(.github/workflows/release.yml)가 태그와 빌드 번호를 넘겨준다.
        versionCode = (findProperty("kgVersionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("kgVersionName") as String?) ?: "0.1-poc"
        // 앱 안 업데이트가 릴리스를 받을 GitHub 저장소 ("소유자/이름"). 비어 있으면 업데이트 기능이 꺼진다.
        // 인터넷 제어에 쓰는 Firebase 실시간 데이터베이스 주소. 비어 있으면 문자로만 제어한다.
        buildConfigField("String", "FIREBASE_URL", "\"${(findProperty("kgFirebaseUrl") as String?).orEmpty()}\"")
        buildConfigField("String", "UPDATE_REPO", "\"${(findProperty("kgUpdateRepo") as String?).orEmpty()}\"")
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

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // 화면 미리보기 이미지를 docs/screenshots 에 만든다 (./gradlew :parent:testDebugUnitTest)
            it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
            it.systemProperty("shotDir", rootProject.file("docs/screenshots").absolutePath)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.6.1")
    implementation(project(":core"))
    implementation(project(":ui"))
    // 앱 안에서 QR 찍기 (Google 코드 스캐너: 카메라 권한 없이 Google Play 서비스가 스캔 화면을 띄움)
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.google.zxing:core:3.5.3") // 자녀 폰 등록 QR 만들기

}

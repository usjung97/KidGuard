pluginManagement {
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Maven Central 의 Google 미러를 먼저 쓴다 (Maven Central 이 요청을 막을 때(429)가 있어서)
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "kidguard"

// 순수 Kotlin 로직(SMS 명령 인증, 도메인 허용목록, DNS 파싱). Android SDK 없이 빌드/테스트 가능.
include(":core")

// Android 앱 두 개는 Android SDK가 있을 때만 포함한다.
// (SDK 위치: local.properties 의 sdk.dir 또는 ANDROID_HOME)
val hasSdk = System.getenv("ANDROID_HOME") != null ||
    System.getenv("ANDROID_SDK_ROOT") != null ||
    file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") }
if (hasSdk) {
    include(":ui")      // 두 앱이 함께 쓰는 화면 부품 (디자인, 규칙 편집기)
    include(":app")     // 자녀 폰 앱
    include(":parent")  // 보호자 폰 앱
} else {
    println("[kidguard] Android SDK not found: building :core only")
}

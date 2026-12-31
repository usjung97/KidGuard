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
        versionCode = 1
        versionName = "0.1-poc"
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
    implementation(project(":core"))
}

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// 두 앱(자녀 폰, 보호자 폰)이 함께 쓰는 화면 부품: 색, 카드, 목록, 버튼, 화면 이동, 대화상자, 규칙 편집기.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kidguard.ui"
    compileSdk = 35
    defaultConfig { minSdk = 29 }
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

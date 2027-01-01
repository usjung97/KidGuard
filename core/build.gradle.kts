import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }

// 부모용 명령 생성기: ./gradlew :core:run --args="<secret> <seq> LOCK"
application { mainClass.set("kidguard.core.SignCliKt") }

// 릴리스 워크플로용 자녀 폰 등록 QR JSON:
//   ./gradlew :core:provisioningJson -PqrUrl=<https 주소> -PqrCertSha256=<16진수> -PqrOut=<파일>
tasks.register<JavaExec>("provisioningJson") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("kidguard.core.ProvisioningCliKt")
    args = listOf("qrUrl", "qrCertSha256", "qrOut").map { (findProperty(it) as String?).orEmpty() }
}

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.kotlinxSerialization)
    alias(libs.plugins.sqldelight)
    application
}

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_17 }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

application {
    mainClass.set("dev.ossavemu.backlog.server.MainKt")
}

dependencies {
    implementation(projects.core)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.slf4j.simple)
    // Photo compiling: EXIF orientation, and readers for WebP and CMYK/odd JPEGs beyond the JDK's.
    implementation(libs.metadata.extractor)
    implementation(libs.twelvemonkeys.imageio.jpeg)
    implementation(libs.twelvemonkeys.imageio.webp)

    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.ktor.client.content.negotiation)
}

sqldelight {
    databases {
        create("HubDb") {
            packageName.set("dev.ossavemu.backlog.hub")
        }
    }
}

kotlin {
    sourceSets.all {
        languageSettings.optIn("kotlin.time.ExperimentalTime")
        languageSettings.optIn("kotlin.uuid.ExperimentalUuidApi")
    }
}

tasks.named<JavaExec>("run") {
    // Read .env from the repo root, not from macServer/.
    workingDir = rootProject.projectDir
}

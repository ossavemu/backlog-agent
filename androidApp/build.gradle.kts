import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
}

// Debug builds prefill Settings from the repo's .env (gitignored).
// Release builds ship empty defaults; values are typed in the app.
val dotenv = Properties().apply {
    val f = rootProject.file(".env")
    if (f.exists()) f.forEachLine { line ->
        val t = line.trim()
        if (t.isNotEmpty() && !t.startsWith("#") && "=" in t) {
            setProperty(t.substringBefore("=").trim(), t.substringAfter("=").trim())
        }
    }
}
fun env(key: String) = "\"" + dotenv.getProperty(key, "").replace("\\", "\\\\").replace("\"", "\\\"") + "\""
val envKeys = listOf("JIRA_BASE_URL", "JIRA_EMAIL", "JIRA_API_TOKEN", "JIRA_PROJECT", "JIRA_JQL", "MAC_SERVER_URL", "MAC_SERVER_TOKEN")

dependencies {
    implementation(projects.shared)
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.runtime)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime)
    testImplementation(libs.kotlin.test.junit)
}

android {
    namespace = "dev.ossavemu.backlog.app"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "dev.ossavemu.backlog"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "0.1.0"
    }
    buildFeatures {
        buildConfig = true
    }
    buildTypes {
        getByName("debug") {
            envKeys.forEach { buildConfigField("String", it, env(it)) }
        }
        getByName("release") {
            // R8 shrinks and optimizes the code; Compose runs several times faster than in debug.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Personal app, installed by adb over the debug build: same key, so the update keeps its data.
            signingConfig = signingConfigs.getByName("debug")
            envKeys.forEach { buildConfigField("String", it, "\"\"") }
        }
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/INDEX.LIST"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

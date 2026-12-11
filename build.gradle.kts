plugins {
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.androidMultiplatformLibrary) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.kotlinJvm) apply false
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.kotlinxSerialization) apply false
    alias(libs.plugins.sqldelight) apply false
}

// Compile every Java/Kotlin target with JDK 17 (the project's bytecode level):
// the Android jdkImage transform shells out to that JDK's `jlink`, which newer
// JDKs (27) reject against the android-37 system-modules jar. The foojay
// resolver in settings.gradle.kts provisions JDK 17 when it is not installed.
subprojects {
    plugins.withId("java-base") {
        extensions.configure<org.gradle.api.plugins.JavaPluginExtension> {
            toolchain.languageVersion.set(JavaLanguageVersion.of(17))
        }
    }
    // Lint Kotlin sources; pre-existing findings live in the baseline so only new
    // violations fail. Refresh it with ./gradlew ktlintGenerateBaseline.
    apply(plugin = "org.jlleitschuh.gradle.ktlint")
    extensions.configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
        ignoreFailures.set(false)
        outputToConsole.set(true)
        baseline.set(layout.projectDirectory.file("config/ktlint/baseline.xml"))
    }
}

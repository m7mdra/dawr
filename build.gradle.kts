import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.compose) apply false
}

subprojects {
    group = "dawr"
    // macOS does not accept one that starts with 0.
    version = "1.0.0"

    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<KotlinJvmProjectExtension> {
            // One vendor everywhere: the packaged app ships this runtime, and Compose rejects Homebrew's.
            jvmToolchain {
                languageVersion.set(JavaLanguageVersion.of(25))
                vendor.set(JvmVendorSpec.ADOPTIUM)
            }
            compilerOptions.allWarningsAsErrors.set(true)
        }
        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            jvmArgs("--enable-native-access=ALL-UNNAMED")
            systemProperty("junit.jupiter.execution.timeout.default", "60 s")
            systemProperty("dawr.version", project.version)
        }
    }
}

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
}

compose.desktop {
    application {
        mainClass = "dawr.app.MainKt"
        javaHome = javaToolchains.launcherFor(java.toolchain).get().metadata.installationPath.asFile.path
        jvmArgs("--enable-native-access=ALL-UNNAMED")
        nativeDistributions {
            packageName = "Dawr"
            packageVersion = project.version.toString()
            // macOS rejects a version that starts with 0.
            macOS.packageVersion = "1.0.0"
        }
    }
}

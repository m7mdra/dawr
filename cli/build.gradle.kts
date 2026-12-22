plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

dependencies {
    implementation(project(":core"))
    implementation(libs.clikt)
    implementation(libs.serialization.json)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    applicationName = "dawr"
    mainClass.set("dawr.cli.MainKt")
    applicationDefaultJvmArgs = listOf(
        "-XX:+UseSerialGC",
        "-XX:TieredStopAtLevel=1",
        "--enable-native-access=ALL-UNNAMED",
        "-Dstdout.encoding=UTF-8",
        "-Dstderr.encoding=UTF-8",
    )
}

// The acceptance test runs the installed launcher, not the classes.
tasks.test {
    val install = tasks.installDist
    dependsOn(install)
    inputs.dir(install.map { it.destinationDir })
    systemProperty("dawr.bin", install.get().destinationDir.resolve("bin/dawr").path)
}

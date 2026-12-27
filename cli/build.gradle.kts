plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

dependencies {
    implementation(project(":core"))
    implementation(project(":tui"))
    implementation(libs.clikt) {
        // The terminal library brings three ways to ask for the window size. This Java needs only the one without native code.
        exclude("net.java.dev.jna")
        exclude("com.github.ajalt.mordant", "mordant-jvm-jna-jvm")
        exclude("com.github.ajalt.mordant", "mordant-jvm-graal-ffi-jvm")
    }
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

distributions.main {
    contents { from(rootProject.files("LICENSE", "THIRD_PARTY_NOTICES.txt")) }
}

tasks.startScripts {
    val leaveFolder = file("src/launcher/leave-deleted-folder.sh")
    inputs.file(leaveFolder)
    doLast {
        val start = "exec \"\$JAVACMD\" \"$@\""
        val script = unixScript.readText()
        check(start in script) { "The start script of Gradle has changed." }
        unixScript.writeText(script.replace(start, leaveFolder.readText() + "\n" + start))
    }
}

// JAVA_HOME often names the older JDK of an Android project, so the installed launcher first tries the JDK of this build.
// The archives of distZip and distTar keep the plain launcher, because that JDK is only on this machine.
tasks.installDist {
    val java = javaToolchains.launcherFor(java.toolchain).map { it.executablePath.asFile.path }
    inputs.property("java", java)
    doLast {
        val launcher = destinationDir.resolve("bin/dawr")
        val choice = "if [ -n \"\$JAVA_HOME\" ] ; then"
        val script = launcher.readText()
        check(choice in script) { "The start script of Gradle has changed." }
        launcher.writeText(script.replaceFirst(choice, "if [ -x '${java.get()}' ] ; then\n    JAVACMD='${java.get()}'\nel$choice"))
    }
}

// The acceptance test runs the installed launcher, not the classes.
tasks.test {
    val install = tasks.installDist
    dependsOn(install)
    inputs.dir(install.map { it.destinationDir })
    systemProperty("dawr.bin", install.get().destinationDir.resolve("bin/dawr").path)
}

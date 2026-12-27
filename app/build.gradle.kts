import org.gradle.internal.os.OperatingSystem
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

val cli: Configuration by configurations.creating {
    isCanBeConsumed = false
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(KotlinPlatformType.attribute, KotlinPlatformType.jvm)
    }
}

dependencies {
    cli(project(":cli"))
    implementation(project(":desk"))
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.material3)

    testImplementation(kotlin("test"))
    testImplementation(libs.compose.ui.test)
    testImplementation(platform(libs.junit.bom))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

compose.desktop {
    application {
        mainClass = "dawr.app.MainKt"
        javaHome = javaToolchains.launcherFor(java.toolchain).get().metadata.installationPath.asFile.path
        jvmArgs("--enable-native-access=ALL-UNNAMED")
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Deb)
            packageName = "Dawr"
            packageVersion = project.version.toString()
            description = "Lets coding agents take turns on test devices"
            modules("java.sql", "jdk.unsupported")
            macOS.bundleID = "io.github.m7mdra.dawr"
            macOS.iconFile.set(rootProject.file("art/Dawr.icns"))
            linux.iconFile.set(rootProject.file("art/Dawr.png"))
            linux.packageName = "dawr"
            linux.menuGroup = "Development"
            linux.shortcut = true
            macOS.signing {
                val certificate = providers.environmentVariable("DAWR_CERTIFICATE")
                sign.set(certificate.map { true }.orElse(false))
                identity.set(certificate)
                keychain.set(providers.environmentVariable("DAWR_KEYCHAIN"))
            }
            macOS.notarization {
                appleID.set(providers.environmentVariable("DAWR_APPLE_ID"))
                teamID.set(providers.environmentVariable("DAWR_APPLE_TEAM"))
                password.set(providers.environmentVariable("DAWR_APPLE_PASSWORD"))
            }
        }
    }
}

// The `dawr` command goes into the runtime of the app: the packaging keeps the file modes there and signs every library.
val system: OperatingSystem = OperatingSystem.current()
val sqliteLibrary = if (system.isMacOsX) "libsqlitejdbc.dylib" else "libsqlitejdbc.so"

val licenses = rootProject.files("LICENSE", "THIRD_PARTY_NOTICES.txt")
tasks.withType<AbstractJLinkTask>().configureEach {
    inputs.files(licenses)
    doLast { licenses.forEach { it.copyTo(destinationDir.get().asFile.resolve("legal/dawr/${it.name}")) } }
}

if (!system.isWindows) {
    tasks.withType<AbstractJLinkTask>().configureEach {
        val jars = files(cli)
        val script = file("src/cli/dawr")
        val leaveFolder = project(":cli").file("src/launcher/leave-deleted-folder.sh")
        val jdk = javaToolchains.launcherFor(java.toolchain).get()
        inputs.files(jars, script, leaveFolder)
        doLast { addCommand(destinationDir.get().asFile, jdk.executablePath.asFile, script.readText().replace("@LEAVE_DELETED_FOLDER@\n", leaveFolder.readText()), jars.files, temporaryDir) }
    }
}

fun addCommand(runtime: File, java: File, script: String, jars: Set<File>, home: File) {
    java.copyTo(runtime.resolve("bin/java")).setExecutable(true, false)
    val lib = runtime.resolve("cli/lib")
    jars.forEach { jar -> if (jar.name.startsWith("sqlite-jdbc")) unpackSqlite(jar, lib) else jar.copyTo(lib.resolve(jar.name)) }
    val classPath = jars.joinToString(":") { "\$cli/lib/${it.name}" }
    val text = script.replace("@SQLITE@", sqliteLibrary).replace("@CLASSPATH@", classPath)
    fun command(name: String, text: String) = runtime.resolve("cli/bin/$name").apply {
        parentFile.mkdirs()
        writeText(text)
        setExecutable(true, false)
    }
    command("dawr", text)
    // Java accepts the cache only with the options that made it. With linked classes it would not start on a damaged one.
    val training = command("training", text.replace("\"-XX:AOTCache=", "-XX:-AOTClassLinking \"-XX:AOTCacheOutput="))
    home.resolve("ledger").deleteRecursively()
    val process = ProcessBuilder(training.path, "status", "--json").redirectErrorStream(true)
        .apply { environment()["DAWR_HOME"] = home.resolve("ledger").path }.start()
    val output = process.inputStream.bufferedReader().readText()
    check(process.waitFor() == 0 && lib.resolve("dawr.aot").exists()) { "Java made no cache: $output" }
    training.delete()
}

/** Splits the [jar] into its classes and the one library that this system needs. */
fun unpackSqlite(jar: File, lib: File) {
    val cpu = System.getProperty("os.arch").replace("amd64", "x86_64")
    val wanted = "org/sqlite/native/${if (system.isMacOsX) "Mac" else "Linux"}/$cpu/$sqliteLibrary"
    ZipFile(jar).use { zip ->
        lib.resolve(sqliteLibrary).writeBytes(zip.getInputStream(checkNotNull(zip.getEntry(wanted)) { "No $wanted" }).readBytes())
        ZipOutputStream(lib.resolve(jar.name).outputStream()).use { classes ->
            zip.entries().asSequence().filterNot { it.name.startsWith("org/sqlite/native/") }.forEach { entry ->
                classes.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                zip.getInputStream(entry).copyTo(classes)
            }
        }
    }
}

fun runTool(vararg command: String) = check(ProcessBuilder(*command).inheritIO().start().waitFor() == 0) { "${command.first()} failed" }

// The scripts of jpackage only add the menu entry, with a tool that fails on a machine without a desktop. As a file it needs no script.
tasks.withType<AbstractJPackageTask>().matching { it.targetFormat == TargetFormat.Deb }.configureEach {
    doLast {
        val deb = destinationDir.get().asFile.listFiles().orEmpty().single { it.extension == "deb" }
        val files = temporaryDir.resolve("deb").apply { deleteRecursively() }
        runTool("dpkg-deb", "-R", deb.path, files.path)
        listOf("preinst", "postinst", "prerm", "postrm").forEach { files.resolve("DEBIAN/$it").delete() }
        val menu = files.resolve("usr/share/applications/dawr.desktop").apply { parentFile.mkdirs() }
        check(files.resolve("opt/dawr/lib/dawr-Dawr.desktop").renameTo(menu)) { "jpackage made no menu entry" }
        runTool("dpkg-deb", "--root-owner-group", "--build", files.path, deb.path)
        files.deleteRecursively()
    }
}

// What scripts/install.sh gets from a release on this system: the app for macOS or the package for Linux.
tasks.register("releaseFiles") {
    check(!system.isWindows) { "Dawr has no release for Windows." }
    dependsOn(if (system.isMacOsX) "createDistributable" else "packageDeb")
    val built = layout.buildDirectory.dir(if (system.isMacOsX) "compose/binaries/main/app/Dawr.app" else "compose/binaries/main/deb")
    val folder = layout.buildDirectory.dir("release")
    val script = rootProject.file("scripts/install.sh")
    inputs.dir(built)
    inputs.file(script)
    outputs.dir(folder)
    doLast {
        val files = folder.get().asFile.apply { deleteRecursively(); mkdirs() }
        val app = if (system.isMacOsX) {
            check(System.getProperty("os.arch") == "aarch64") { "The app of a release needs a Mac with Apple silicon." }
            files.resolve("Dawr-${project.version}-macos-arm64.zip").also { zip ->
                // The Zip task of Gradle would lose the links in the app.
                runTool("ditto", "-c", "-k", "--keepParent", built.get().asFile.path, zip.path)
            }
        } else {
            val deb = built.get().asFile.listFiles().orEmpty().single { it.extension == "deb" }
            deb.copyTo(files.resolve(deb.name))
        }
        val sums = listOf(app, script.copyTo(files.resolve(script.name))).map { file ->
            MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("", postfix = "  ${file.name}\n") { "%02x".format(it) }
        }
        files.resolve("SHA256SUMS").writeText(sums.joinToString(""))
    }
}

// The tests start the command of the packaged app.
tasks.test {
    inputs.file(rootProject.file("scripts/install.sh"))
    val runtime = tasks.withType<AbstractJLinkTask>()
    dependsOn(runtime)
    inputs.files(runtime)
    // Without this, macOS brings the test process to the front.
    systemProperty("apple.awt.UIElement", "true")
    doFirst { systemProperty("dawr.runtime", runtime.single().destinationDir.get().asFile.path) }
}

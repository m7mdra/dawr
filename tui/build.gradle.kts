plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":desk"))
    implementation(libs.mordant) {
        // It brings three ways to reach the terminal. This Java needs only the one without native code.
        exclude("net.java.dev.jna")
        exclude("com.github.ajalt.mordant", "mordant-jvm-jna-jvm")
        exclude("com.github.ajalt.mordant", "mordant-jvm-graal-ffi-jvm")
    }

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

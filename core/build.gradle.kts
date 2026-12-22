plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    implementation(libs.sqlite.jdbc)
    implementation(libs.serialization.json)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

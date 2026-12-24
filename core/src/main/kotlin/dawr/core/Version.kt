package dawr.core

/** The version in `build.gradle.kts`. */
val dawrVersion: String by lazy { checkNotNull(DawrHome::class.java.getResource("/dawr/version")).readText().trim() }

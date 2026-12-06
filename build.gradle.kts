// Plugin versions live here; modules apply them without a version.
// Chaquopy 16.1.0 is used instead of 17.x: it is documented to work with the AGP 8.7 line
// that CI's Gradle 8.14.3 runs. Python stays 3.13 (ADR-001 section 3).
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("com.chaquo.python") version "16.1.0" apply false
}

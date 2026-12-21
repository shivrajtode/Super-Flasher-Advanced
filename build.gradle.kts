// Super Flasher Advanced — toolchain proven on this VM (see kathaagent-apk).
// AGP 9.5.3 has built-in Kotlin support, so no separate kotlin-android plugin.
plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
import java.util.Properties
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.shivrajtode.superflasher"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.shivrajtode.superflasher"
        minSdk = 26
        targetSdk = 34
        versionCode = 57
        versionName = "1.0.4-beta"
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("KEYSTORE_PATH") ?: "../private/release.keystore"
            val propsFile = file("../private/signing.properties")
            val props = Properties()
            if (propsFile.exists()) propsFile.inputStream().use { props.load(it) }
            if (file(ksPath).exists()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: props.getProperty("storePassword")
                keyAlias = System.getenv("KEY_ALIAS") ?: props.getProperty("keyAlias") ?: "superflasher"
                keyPassword = System.getenv("KEY_PASSWORD") ?: props.getProperty("keyPassword")
            }
        }
    }

    // Permanent release signing when the keystore is present (local /
    // private CI secrets). Public CI without secrets falls back to the
    // default debug key so the build still runs.
    val hasReleaseKey = file(
        System.getenv("KEYSTORE_PATH") ?: "../private/release.keystore"
    ).exists()
    buildTypes {
        debug {
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
        }
        release {
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    packaging {
        jniLibs {
            // Bundled adb/fastboot executables (libadb.so/libfastboot.so)
            // must be extracted to nativeLibraryDir to be executable.
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    // vc57: installs the baseline profile below on first run so
    // startup classes are AOT-compiled instead of interpreted/JIT.
    implementation("androidx.profileinstaller:profileinstaller:1.4.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    // Aligned with activity 1.13 / lifecycle 2.11 / compose BOM 2026.11.
    // Explicit: LocalLifecycleOwner + BackHandler need NavigationEvent at
    // runtime; excluding it (old miuix block) crashed vc20 on 3-dot menu
    // with NoClassDefFoundError NavigationEventDispatcherOwner.
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.navigationevent:navigationevent:1.2.0")
    implementation("androidx.navigationevent:navigationevent-compose:1.2.0")
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    // Material 3 Expressive: MaterialExpressiveTheme, MotionScheme.expressive().
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.material:material-icons-core")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:0.9.4")
implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.4")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // QR code generation for Wireless ADB pairing (Apache-2.0).
    implementation("com.google.zxing:core:3.5.3")

    // Payload/OTA extraction codecs (pure Java).
    implementation("org.tukaani:xz:1.10")
    implementation("org.brotli:dec:0.1.2")
    implementation("org.apache.commons:commons-compress:1.27.1")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for unit tests (Android stub throws on JVM).
    testImplementation("org.json:json:20240303")
}
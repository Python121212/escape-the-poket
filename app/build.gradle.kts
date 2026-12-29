import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val signingPropsFile = file("signing/signing.properties")
val signingProps = Properties().apply {
    if (signingPropsFile.exists()) {
        signingPropsFile.inputStream().use { load(it) }
    }
}

val envKeystorePath = System.getenv("ANDROID_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val envKeystoreType = System.getenv("ANDROID_KEYSTORE_TYPE")?.takeIf { it.isNotBlank() }
val envKeystorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val envKeyAlias = System.getenv("ANDROID_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val envKeyPassword = System.getenv("ANDROID_KEY_PASSWORD")?.takeIf { it.isNotBlank() }

android {
    namespace = "com.escapethepoket.launcher"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.escapethepoket.launcher"
        minSdk = 26
        targetSdk = 35
        versionCode = 17
        versionName = "0.11.1"

        ndk {
            abiFilters.addAll(listOf("arm64-v8a"))
        }
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.SF",
                "META-INF/*.DSA",
                "META-INF/*.RSA",
                "META-INF/INDEX.LIST"
            )
        }
    }

    signingConfigs {
        create("release") {
            val defaultStoreFile = file("signing/${signingProps.getProperty("storeFile", "mimi-dev.p12")}")
            storeFile = if (envKeystorePath != null) file(envKeystorePath) else defaultStoreFile
            storeType = envKeystoreType ?: signingProps.getProperty("storeType", "PKCS12")
            storePassword = envKeystorePassword ?: signingProps.getProperty("storePassword", "mimi-dev-password")
            keyAlias = envKeyAlias ?: signingProps.getProperty("keyAlias", "mimi-dev")
            keyPassword = envKeyPassword ?: signingProps.getProperty("keyPassword", "mimi-dev-password")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    // Steam CM / Content / Depot downloader stack (same core library family as GameNative)
    // NOTE: JavaSteam 1.8.0 is built with Kotlin 2.2.21, so the Kotlin plugin above is pinned to 2.2.21.
    // Bouncy Castle is intentionally NOT bundled: JavaSteam loads a JCE provider via reflection,
    // and Android already ships a Bouncy Castle provider in the platform.
    // Steam depot chunks/manifests are Zstd-compressed. On Android the native library must come
    // from the AAR (jniLibs) so System.loadLibrary("zstd-jni-<version>") finds it in the APK;
    // the plain jar's natives are never packaged into lib/. 1.5.6-9 had no AAR (that was a build
    // failure cause); 1.5.7-12 ships an AAR without a minimum compileSdk constraint.
    implementation("in.dragonbra:javasteam:1.8.0")
    // Declared explicitly (same version JavaSteam 1.8.0 uses) so okhttp3.Dns /
    // OkHttpClient are visible at compile time for the DoH resolver in SteamHttp.kt.
    // SteamPipe CDN hostnames sometimes fail to resolve via carrier DNS on-device
    // (EAI_NODATA); DohDns routes lookups over HTTPS (Google/Cloudflare DoH) instead.
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    // JavaSteam's CryptoHelper on Android first looks for this Spongy Castle provider
    // (org.spongycastle.jce.provider.BouncyCastleProvider) and falls back to the platform
    // Bouncy Castle, whose registration fails on some Android versions. Bundling Spongy
    // Castle makes manifest filename decryption / chunk decryption work on Android.
    implementation("com.madgag.spongycastle:prov:1.58.0.0")
    implementation("org.tukaani:xz:1.11")
    implementation("com.github.luben:zstd-jni:1.5.7-12@aar")
}

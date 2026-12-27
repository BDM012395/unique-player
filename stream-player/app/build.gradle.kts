plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.manutech.universalstreamplayer"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.manutech.uniqueplayer"
        minSdk = 23
        targetSdk = 35
        versionCode = 123
        versionName = "1.10.83"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    val uniqueKeystorePath = System.getenv("UNIQUE_KEYSTORE_PATH")
    val uniqueKeystorePassword = System.getenv("UNIQUE_KEYSTORE_PASSWORD")
    val uniqueKeyAlias = System.getenv("UNIQUE_KEY_ALIAS")
    val uniqueKeyPassword = System.getenv("UNIQUE_KEY_PASSWORD")

    if (uniqueKeystorePath.isNullOrBlank() ||
        uniqueKeystorePassword.isNullOrBlank() ||
        uniqueKeyAlias.isNullOrBlank() ||
        uniqueKeyPassword.isNullOrBlank()
    ) {
        throw GradleException("Stable release signing is required. Configure all UNIQUE_* signing environment variables.")
    }

    signingConfigs {
        create("uniqueStable") {
            storeFile = file(uniqueKeystorePath)
            storePassword = uniqueKeystorePassword
            keyAlias = uniqueKeyAlias
            keyPassword = uniqueKeyPassword
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("uniqueStable")
        }
        getByName("release") {
            signingConfig = signingConfigs.getByName("uniqueStable")
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }
}
dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.1")
    implementation("androidx.media3:media3-exoplayer-smoothstreaming:1.5.1")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    // Start.io monetization SDK (pinned to the current documented release).
    implementation("com.startapp:inapp-sdk:6.0.0")
}

// Unique Player — update manifest integration remains unchanged.

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.manutech.universalstreamplayer"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.manutech.allinoneplayer"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // Use the same private keystore for every APK build once GitHub Actions
    // secrets are configured. Until then, retain the normal debug signing.
    val novaKeystorePath = System.getenv("NOVA_KEYSTORE_PATH")
    val novaKeystorePassword = System.getenv("NOVA_KEYSTORE_PASSWORD")
    val novaKeyAlias = System.getenv("NOVA_KEY_ALIAS")
    val novaKeyPassword = System.getenv("NOVA_KEY_PASSWORD")
    if (!novaKeystorePath.isNullOrBlank() &&
        !novaKeystorePassword.isNullOrBlank() &&
        !novaKeyAlias.isNullOrBlank() &&
        !novaKeyPassword.isNullOrBlank()
    ) {
        signingConfigs {
            create("novaStable") {
                storeFile = file(novaKeystorePath)
                storePassword = novaKeystorePassword
                keyAlias = novaKeyAlias
                keyPassword = novaKeyPassword
            }
        }
        buildTypes {
            getByName("debug") {
                signingConfig = signingConfigs.getByName("novaStable")
            }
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
}

// All in One Player 1.0.0 — fetch update manifest from GitHub Contents API to avoid stale raw CDN responses.

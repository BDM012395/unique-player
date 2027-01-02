// MultiPlayer v1.3.8: preserve complete Series season and episode lists on MORE navigation.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    buildFeatures {
        buildConfig = true
    }

    namespace = "com.manutech.universalstreamplayer"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.manutech.allinoneplayer"
        minSdk = 23
        targetSdk = 35
        versionCode = 41
        versionName = "1.3.10"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    val keystorePath = System.getenv("MULTIPLAYER_KEYSTORE_PATH")
    val keystorePassword = System.getenv("MULTIPLAYER_KEYSTORE_PASSWORD")
    val keyAliasValue = System.getenv("MULTIPLAYER_KEY_ALIAS")
    val keyPasswordValue = System.getenv("MULTIPLAYER_KEY_PASSWORD")

    if (!keystorePath.isNullOrBlank() &&
        !keystorePassword.isNullOrBlank() &&
        !keyAliasValue.isNullOrBlank() &&
        !keyPasswordValue.isNullOrBlank()
    ) {
        signingConfigs {
            create("multiplayerStable") {
                storeFile = file(keystorePath)
                storePassword = keystorePassword
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
        buildTypes {
            getByName("debug") {
                signingConfig = signingConfigs.getByName("multiplayerStable")
            }
            getByName("release") {
                signingConfig = signingConfigs.getByName("multiplayerStable")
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
    implementation("com.startapp:inapp-sdk:5.5.2")
}

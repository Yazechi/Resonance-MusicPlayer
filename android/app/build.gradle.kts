plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.resonance.player"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.resonance.player"
        minSdk = 26
        targetSdk = 34
        versionCode = 111
        versionName = "1.1.1"
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("RESONANCE_KEYSTORE") ?: rootProject.file("resonance-release.jks").absolutePath
            val ksFile = file(ksPath)
            if (ksFile.exists()) {
                storeFile = ksFile
                storePassword = System.getenv("RESONANCE_KS_PASS") ?: "resonance2026"
                keyAlias = System.getenv("RESONANCE_KEY_ALIAS") ?: "resonance"
                keyPassword = System.getenv("RESONANCE_KEY_PASS") ?: "resonance2026"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val relCfg = signingConfigs.findByName("release")
            signingConfig = if (relCfg?.storeFile?.exists() == true) relCfg else signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    implementation("androidx.media3:media3-common:1.4.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}

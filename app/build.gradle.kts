plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.cliptagger.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cliptagger.app"
        minSdk = 31          // Android 12+ (needed for "Media management" access)
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    // A fixed key, so each new build installs as an update over the last one.
    // Fine for a personal app; don't reuse this key for anything published.
    signingConfigs {
        create("personal") {
            storeFile = file("cliptagger.keystore")
            storePassword = "cliptagger"
            keyAlias = "cliptagger"
            keyPassword = "cliptagger"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("personal")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("personal")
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
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.google.android.material:material:1.12.0")
}

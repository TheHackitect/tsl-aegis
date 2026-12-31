plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "site.tslweb.aegis.client"
    compileSdk = 35

    defaultConfig {
        applicationId = "site.tslweb.aegis.client"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "1.6.0"
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("AEGIS_KEYSTORE_PATH") ?: findProperty("AEGIS_KEYSTORE_PATH")?.toString()
            if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("AEGIS_KEYSTORE_PASSWORD") ?: findProperty("AEGIS_KEYSTORE_PASSWORD")?.toString() ?: ""
                keyAlias = System.getenv("AEGIS_KEY_ALIAS") ?: findProperty("AEGIS_KEY_ALIAS")?.toString() ?: "tsl-aegis-release"
                keyPassword = System.getenv("AEGIS_KEY_PASSWORD") ?: findProperty("AEGIS_KEY_PASSWORD")?.toString() ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val relCfg = signingConfigs.getByName("release")
            signingConfig = if (relCfg.storeFile != null) relCfg else signingConfigs.getByName("debug")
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
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
}

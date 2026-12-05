plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services")
}

// Numéro de version : la TWA actuelle est la version 1 ; l'application native commence à 2.
// GitHub Actions peut le changer sans toucher au code (VERSION_CODE / VERSION_NAME).
val eajiVersionCode = (System.getenv("VERSION_CODE") ?: "3").toInt()
val eajiVersionName = System.getenv("VERSION_NAME") ?: "2.0.0"

android {
    namespace = "org.eaji.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.eaji.app" // le MÊME nom que la TWA sur Play Store
        minSdk = 24
        targetSdk = 37
        versionCode = eajiVersionCode
        versionName = eajiVersionName
    }

    // Signature : la clé reste chez Jimmy. GitHub Actions la reçoit par les Secrets
    // (SIGNING_KEYSTORE_BASE64, SIGNING_STORE_PASSWORD, SIGNING_KEY_ALIAS, SIGNING_KEY_PASSWORD).
    val ksPath = System.getenv("SIGNING_KEYSTORE_PATH")
    signingConfigs {
        if (ksPath != null && file(ksPath).exists()) {
            create("eaji") {
                storeFile = file(ksPath)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("eaji")?.let { signingConfig = it }
            // Avertissement Play Console « code natif » : les symboles de débogage sont joints au .aab.
            ndk { debugSymbolLevel = "SYMBOL_TABLE" }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.browser:browser:1.8.0")
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-messaging")
}

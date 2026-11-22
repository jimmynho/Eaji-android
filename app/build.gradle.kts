plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
// google-services.json (projet Firebase) : ajouté par GitHub Actions depuis les Secrets, jamais dans le code.
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")

android {
    namespace = "org.eaji.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "org.eaji.app"     // même nom de paquet que l'application TWA actuelle
        minSdk = 24
        targetSdk = 35
        versionCode = (System.getenv("EAJI_VERSION_CODE") ?: "2").toInt()   // TWA = 1 → native = 2
        versionName = System.getenv("EAJI_VERSION_NAME") ?: "2.0.0"
    }
    // Clé de signature : uniquement dans les Secrets GitHub de Jimmy (jamais dans le dépôt).
    signingConfigs {
        create("release") {
            val ks = System.getenv("EAJI_KEYSTORE_PATH")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("EAJI_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("EAJI_KEY_ALIAS")
                keyPassword = System.getenv("EAJI_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (System.getenv("EAJI_KEYSTORE_PATH") != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
    implementation("com.google.firebase:firebase-messaging")
}

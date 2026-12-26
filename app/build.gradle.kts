plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.aalysy.pocketcat"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aalysy.pocketcat"
        minSdk = 29          // Android 10 : MediaProjection en foreground service
        targetSdk = 36
        versionCode = 3
        versionName = "0.3.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }   // téléphones réels seulement
    }

    // Deux éditions :
    //  - standard : sans accès aux notifications → s'installe depuis le navigateur (Play Protect OK)
    //  - full     : + alertes messages anti-arnaque (NotificationListener) → à installer via adb
    flavorDimensions += "edition"
    productFlavors {
        create("standard") { dimension = "edition" }
        create("full") { dimension = "edition" }
    }

    // Clé de debug fixe, versionnée dans le repo : chaque APK construit par la CI a la même signature,
    // donc une nouvelle version s'installe par-dessus l'ancienne sans désinstaller.
    // (Clé de debug uniquement, mot de passe public « android ». Pour le Play Store il faudra une vraie clé, gardée secrète.)
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Les sprites sont déjà compressés : inutile de les recompresser dans l'APK
    androidResources {
        noCompress += "png"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Reconnaissance de texte SUR le téléphone (aucun envoi réseau du texte) : le chat lit l'écran
    // ou une capture sans qu'on ait à toucher le message suspect. Version « Google Play services » :
    // le modèle est téléchargé une fois par le téléphone au lieu d'alourdir l'APK de ~55 Mo.
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.1")
    // « Hey Pixel » : fait tourner le petit modèle de détection sur le téléphone
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "pt.jarvis.telemovel"
    compileSdk = 35
    defaultConfig {
        applicationId = "pt.jarvis.telemovel"
        minSdk = 26
        targetSdk = 35
        versionCode = 6
        versionName = "1.5"
    }
    buildTypes {
        getByName("debug") { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // Leitor de QR da Google (Play Services): sem pedir a permissão da câmara à app
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
}

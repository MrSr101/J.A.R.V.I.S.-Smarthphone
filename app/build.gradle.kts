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
        versionCode = 11
        versionName = "2.3"
        // o emulador de testes é x86_64; os telemóveis são ARM
        ndk { abiFilters += if (project.hasProperty("emulador")) listOf("x86_64") else listOf("arm64-v8a", "armeabi-v7a") }
    }
    // normal = a que se publica; completa = também lê as notificações do telemóvel (ver src/completa)
    flavorDimensions += "acesso"
    productFlavors {
        create("normal") { dimension = "acesso"; isDefault = true }
        create("completa") { dimension = "acesso" }
    }
    buildTypes {
        getByName("debug") { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources { noCompress += "tflite" }
    packaging { jniLibs { useLegacyPackaging = true } }     // APK com metade do tamanho
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // Leitor de QR da Google (Play Services): sem pedir a permissão da câmara à app
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // Ligação de voz ao PC (WebSocket)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // "Hey Jarvis" no próprio telemóvel (modelos do openWakeWord)
    implementation("com.google.ai.edge.litert:litert:1.4.0")
    testImplementation("junit:junit:4.13.2")
}

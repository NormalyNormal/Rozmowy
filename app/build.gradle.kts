plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

android {
    namespace = "pl.rozmowy.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "pl.rozmowy.app"
        minSdk = 24
        targetSdk = 36
        versionCode = 20
        versionName = "1.15.1"
        // Bez 32-bitowych emulatorów x86 – biblioteki SIP i WebRTC są duże.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    // Biblioteki natywne skompresowane w APK, żeby plik do pobrania był mniejszy.
    packaging { jniLibs { useLegacyPackaging = true } }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

    // Zbudowany plik nazywa się jak aplikacja: Rozmowy.apk (zamiast app-debug.apk).
    applicationVariants.all {
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName = "Rozmowy.apk"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.06.00")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.12.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("io.github.webrtc-sdk:android:150.7871.09")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    // Połączenia SIP z własnego konta użytkownika (Linphone SDK, GPLv3).
    implementation("org.linphone:linphone-sdk-android:5.5.48")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

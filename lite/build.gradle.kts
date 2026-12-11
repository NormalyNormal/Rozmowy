// Rozmowy Lite – lekka wersja na starsze telefony (Android 4.4–6).
// Bez Google Play Services i bez dużych bibliotek: łączy się z tą samą bazą (Firebase) przez zwykłe HTTPS.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "pl.rozmowy.lite"
    compileSdk = 36

    defaultConfig {
        applicationId = "pl.rozmowy.lite"
        minSdk = 19
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        vectorDrawables.generatedDensities("mdpi", "hdpi", "xhdpi", "xxhdpi")
    }
    buildTypes {
        getByName("release") { isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt")) }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

    applicationVariants.all {
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName = "Rozmowy-Lite.apk"
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

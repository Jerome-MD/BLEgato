plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.jeromemd.blegato"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.jeromemd.blegato"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "0.1-proto"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "vn.openguard.phone.child"
    compileSdk = 34

    defaultConfig {
        applicationId = "vn.openguard.phone.child"
        minSdk = 30
        targetSdk = 34
        versionCode = 25
        versionName = "0.3.22"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

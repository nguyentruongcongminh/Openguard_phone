plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "vn.openguard.phone.parent"
    compileSdk = 34

    defaultConfig {
        applicationId = "vn.openguard.phone.parent"
        minSdk = 30
        targetSdk = 34
        versionCode = 8
        versionName = "0.4.7"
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

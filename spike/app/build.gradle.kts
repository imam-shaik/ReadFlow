plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.readflow.spike"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.example.readflow.spike"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

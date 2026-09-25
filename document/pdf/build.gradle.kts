plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.serialization)
}

android {
    namespace = "com.example.readflow.document.pdf"
    compileSdk = 37

    defaultConfig {
        minSdk = 28
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":document:api"))
    implementation(libs.pdf.viewer.fragment)
    implementation(libs.pdf.core)
    implementation(libs.coroutines.android)
    implementation(libs.annotation)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}

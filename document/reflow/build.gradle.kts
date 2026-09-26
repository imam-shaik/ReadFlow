plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.serialization)
}

android {
    namespace = "com.example.readflow.document.reflow"
    compileSdk = 37

    defaultConfig {
        minSdk = 28
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    api(project(":document:api"))
    api(libs.readium.shared)
    api(libs.readium.streamer)
    api(libs.readium.navigator)
    // Engine-owned reader fragment is surfaced through the androidx FragmentFactory API.
    api(libs.fragment.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.annotation)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // XmlPullParser is Android-runtime-only; Robolectric supplies it for JVM tests.
    testImplementation(libs.robolectric)
    testImplementation(libs.test.ext.junit)
}

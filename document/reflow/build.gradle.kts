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

    testOptions {
        unitTests {
            // RP-080: the fragment-lifecycle tests install the real wrapper, so
            // Robolectric has to inflate Readium's navigator layout — it only
            // resolves library resources when the merged resources are on the
            // test classpath.
            isIncludeAndroidResources = true
        }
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

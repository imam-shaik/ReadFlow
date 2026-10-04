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

    testOptions {
        unitTests {
            // Robolectric (RP-095) needs the merged resources/manifest.
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    api(project(":document:api"))
    implementation(libs.coroutines.android)
    implementation(libs.annotation)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // RP-095: the block/line bounds geometry is `android.graphics.RectF`, which
    // the plain JVM stub refuses to construct — Robolectric supplies the real
    // class, exactly as `document:reflow` already does for its XML fixtures.
    testImplementation(libs.robolectric)
    testImplementation(libs.test.ext.junit)
}

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "com.example.readflow.ui"
    compileSdk = 37

    defaultConfig {
        minSdk = 28
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            // RP-175: the HeatMap empty-input test runs the composable under
            // Robolectric inside testDebugUnitTest, so include the module
            // resources and the ui-test manifest.
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.material3)
    api(libs.compose.material.icons)
    api(libs.compose.animation)
    api(libs.lifecycle.runtime.compose)
    api(libs.lifecycle.viewmodel.compose)
    api(libs.annotation)
    // WindowCompat (status-bar icon appearance, StatusBarAppearance.kt): the
    // Compose BOM does not expose androidx.core to this module, and minSdk 28
    // predates the framework WindowInsetsController (API 30).
    implementation(libs.core.ktx)
    // No :core:model dependency by design (§4.2): components take primitives/slots
    // so the design system stays decoupled from domain types.

    implementation(libs.compose.ui.tooling.preview)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // RP-175: HeatMap is exercised as a composable under Robolectric, which
    // needs the same ui-test stack the reader module uses.
    testImplementation(libs.robolectric)
    testImplementation(libs.test.ext.junit)
    testImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.test.ext.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}

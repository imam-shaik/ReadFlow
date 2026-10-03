plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.example.readflow.feature.speedread"
    compileSdk = 37

    defaultConfig {
        minSdk = 28
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            // Robolectric: include dependent-module resources in the unit tests,
            // and merge the test host activity (ui-test-manifest) into the
            // debugUnitTest manifest - both are needed by the RP-113 UI test.
            isIncludeAndroidResources = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core:ui"))
    implementation(project(":core:data"))
    implementation(project(":document:api"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    // RP-120: previews for the speed screen's own components (rule: a component
    // ships with a preview) - the same pair feature:reader/goals/settings use.
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.animation)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // RP-105/RP-142 exit-position tests run the real repository stack on
    // Robolectric Room with a fake DocumentSession (N6 boundary).
    testImplementation(libs.robolectric)
    testImplementation(libs.test.ext.junit)
    testImplementation(libs.room.runtime)
    testImplementation(libs.room.ktx)
    testImplementation(libs.core.testing)
    // RP-113: the context-reveal UI test runs under Robolectric inside
    // testDebugUnitTest, so the phase gate actually executes it.
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

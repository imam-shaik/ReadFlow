plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.example.readflow.feature.settings"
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
}

dependencies {
    implementation(project(":core:ui"))
    implementation(project(":core:data"))
    // D.2: typography constants (supported font families, size base) live on the
    // neutral engine payload — the UI reads them, never engine types (N6).
    implementation(project(":document:api"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    // Rule 8: every component ships a preview.
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // SettingsViewModel tests run the real repository stack on Robolectric DataStore.
    testImplementation(libs.robolectric)
    testImplementation(libs.test.ext.junit)
    // Reminder-health tests build the real ReminderRepository over in-memory Room.
    testImplementation(libs.room.runtime)
    testImplementation(libs.room.ktx)
    // RP-201: compose UI test for the disabled privacy switches (same harness as annotations/reader).
    testImplementation(libs.compose.ui.test.junit4)
}
android {
    testOptions {
        unitTests {
            // Robolectric: include dependent-module resources in the test apks.
            isIncludeAndroidResources = true
        }
    }
}

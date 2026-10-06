plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.example.readflow.feature.annotations"
    compileSdk = 37

    defaultConfig {
        minSdk = 28
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            // RP-148: the search/filter ViewModel test runs the real
            // repository stack on Robolectric Room, so include the module
            // resources in unit tests.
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
    implementation(platform(libs.compose.bom))
    // RP-180: the export SAF launchers use
    // androidx.activity.compose.rememberLauncherForActivityResult — declare
    // it directly like every other feature module instead of riding a
    // transitive chain; drop :document:api, which nothing here imports.
    implementation(libs.activity.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    // Rule 8: every component ships a preview (RP-177).
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // RP-148: query+type-filter tests run the real AnnotationRepository and
    // BookRepository on Robolectric Room (same stack as reader/library).
    testImplementation(libs.robolectric)
    testImplementation(libs.test.ext.junit)
    testImplementation(libs.room.runtime)
    testImplementation(libs.room.ktx)
    testImplementation(libs.core.testing)
    // RP-156: the F9.6 confirm flows (delete-all, attachments prompt) are
    // dialog tests, so this module needs the compose test rule like the
    // other feature modules.
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

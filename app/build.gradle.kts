plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    // RP-205: type-safe nav routes are @Serializable (nav 2.10 / BUILD_PLAN 140).
    alias(libs.plugins.serialization)
}

android {
    namespace = "com.example.readflow"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.readflow"
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    lint {
        // Deliberate pins (AGENTS rule 3 / D4): Kotlin plugins track AGP 9's built-in KGP,
        // Readium 3.3.0 is pending ADR-001 evaluation of 3.4.0. Not staleness bugs.
        disable += "NewerVersionAvailable"
    }

    testOptions {
        unitTests {
            // Robolectric: tests must see the real merged manifest (deep-link
            // intent filters) and app resources.
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(project(":core:model"))
    implementation(project(":core:data"))
    implementation(project(":core:ui"))
    implementation(project(":document:api"))
    implementation(project(":document:pdf"))
    implementation(project(":document:reflow"))
    implementation(project(":feature:library"))
    implementation(project(":feature:reader"))
    implementation(project(":feature:annotations"))
    implementation(project(":feature:speedread"))
    implementation(project(":feature:goals"))
    implementation(project(":feature:settings"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.animation)
    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.work.runtime.ktx)
    implementation(libs.hilt.android)
    implementation(libs.hilt.androidx.work)
    implementation(libs.hilt.navigation.compose)
    // RP-205: @Serializable route classes (plugin above; json is the pinned
    // catalog artifact already used by core:data - no new version).
    implementation(libs.serialization.json)
    // MainActivity hosts engine-owned reader fragments (F4/N6).
    implementation(libs.fragment.ktx)
    ksp(libs.hilt.compiler)
    ksp(libs.hilt.androidx.compiler)

    testImplementation(libs.junit)
    // E.1: Robolectric resolves the merged manifest for the deep-link filter test.
    testImplementation(libs.robolectric)
    testImplementation(libs.test.ext.junit)
    // RP-159: CoverRegenerateTest drives the real Room book table (same
    // stack as the feature-module tests; core:data keeps Room internal).
    testImplementation(libs.room.runtime)
    testImplementation(libs.room.ktx)
    androidTestImplementation(libs.test.ext.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}

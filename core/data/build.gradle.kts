plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.example.readflow.data"
    compileSdk = 37

    defaultConfig {
        minSdk = 28
        // RP-004: instrumented migration tests need the JUnit4 runner.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Room migration tests (instrumented, WS-5.2) read exported schemas from assets.
    sourceSets {
        getByName("androidTest") {
            assets.directories.add("$projectDir/schemas")
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // Robolectric loads a full android-all image per test JVM; the 512 MB
            // default OOMs the DAO suite (verified: "Java heap space"). AGP 9 unit-test
            // tasks are AndroidUnitTest (not Gradle Test), so the DSL below is the only
            // place the forked JVM heap is honoured. 2 GB: one Roblectric fork at a
            // time (max-workers=1) plus the daemon fits free RAM; 1 GB OOMs the sandbox.
            all { test ->
                test.maxHeapSize = TEST_JVM_HEAP
            }
        }
    }
}

private val TEST_JVM_HEAP = "2g"

// Export Room schemas alongside the module so migrations are reviewable (spec F12.6).
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    api(project(":core:model"))

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    // api: SettingsRepository's Flow<Preferences>-based surface is consumed by feature modules.
    api(libs.datastore.preferences)
    implementation(libs.work.runtime.ktx)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.androidx.work)
    ksp(libs.hilt.androidx.compiler)

    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.annotation)
    implementation(libs.core.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.core.testing)
    testImplementation(libs.room.testing)
    testImplementation(libs.work.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.test.ext.junit)

    // RP-004: instrumented migration harness (WS-5.2) — compile + package here,
    // execute on a device/CI runner.
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.test.ext.junit)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.room.testing)
    androidTestImplementation(libs.coroutines.test)
}

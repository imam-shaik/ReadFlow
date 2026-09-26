plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.serialization)
}

android {
    namespace = "com.example.readflow.document"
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
    api(project(":core:model"))
    api(libs.coroutines.android)
    // ReaderFragmentHost surface — lets engines hand the UI an embeddable reader
    // fragment without leaking any engine type (spec F4, N6).
    api(libs.fragment.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}

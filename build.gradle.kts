// AGP 9 built-in Kotlin: do NOT apply org.jetbrains.kotlin.android anywhere.
// KGP default of AGP 9.4.1 is 2.2.10; compose/serialization plugins must match it.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}

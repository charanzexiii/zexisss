plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    // 👇 Make sure this line is here:
    alias(libs.plugins.google.services) apply false
}
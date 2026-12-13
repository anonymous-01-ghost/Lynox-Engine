plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
}

// JitPack supplies GROUP and VERSION for the requested repository/module build.
// Keep the normal dev.lynox coordinates when building and publishing locally.
group = providers.environmentVariable("GROUP")
    .map { "$it.Lynox-Engine" }
    .orElse("dev.lynox")
    .get()

version = providers.environmentVariable("VERSION")
    .orElse(providers.gradleProperty("VERSION_NAME"))
    .orElse("0.1.0-SNAPSHOT")
    .get()

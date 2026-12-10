plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}

val customBuildRoot = providers.gradleProperty("customBuildDir").orNull
if (!customBuildRoot.isNullOrBlank()) {
    allprojects {
        layout.buildDirectory.set(file("$customBuildRoot/${project.name}"))
    }
}

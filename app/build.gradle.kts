plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val arm64Only = providers.gradleProperty("veloArm64Only").map(String::toBoolean).orElse(false)

android {
    namespace = "com.vlcxplayer.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.vlcxplayer.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 14
        versionName = "2.3.6"

        if (arm64Only.get()) ndk { abiFilters += "arm64-v8a" }

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = true
            // Apply at packaging as well as NDK selection: LibVLC supplies prebuilt
            // AAR libraries, not just artifacts produced by this project's NDK build.
            if (arm64Only.get()) excludes += setOf(
                "lib/armeabi-v7a/**", "lib/x86/**", "lib/x86_64/**"
            )
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Pin the instrumented Android jar used by native SQLite migration tests through
// Gradle. Robolectric must not fetch a second, unmanaged SDK during test execution.
val migrationTestSdk by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

tasks.withType<Test>().configureEach {
    inputs.files(migrationTestSdk)
    doFirst {
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", migrationTestSdk.singleFile.parent)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    // ActivityResult lint requires a current Fragment runtime; no fragment-ktx extensions are used.
    implementation("androidx.fragment:fragment:1.8.5")
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)

    // LibVLC - official VideoLAN Android playback engine
    implementation(libs.libvlc.all)

    // Room for playback resume history & cached subtitles
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Preferences DataStore
    implementation(libs.androidx.datastore.preferences)

    // Networking & JSON for online subtitle search & IMDb lookup
    implementation(libs.okhttp)
    implementation(libs.gson)

    // Video thumbnails (OS-cached FastVideoThumbFetcher + Coil)
    implementation(libs.coil.compose)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.14.1")
    migrationTestSdk("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
}

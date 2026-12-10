plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.backseat.remote.android"
    // Not :child's 36: Compose Multiplatform 1.13's Android artifacts need compileSdk 37.1 or later.
    // targetSdk (the runtime behaviour) is :child's.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "app.backseat.remote"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildFeatures {
        compose = true
    }

    lint {
        // The Android code is in :remote's androidMain; check it here too (MissingPermission, NewApi).
        checkDependencies = true
    }
}

dependencies {
    implementation(project(":remote"))
    implementation(libs.androidx.activity.compose)
}

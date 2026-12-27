plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.android.lint) // lint for the androidMain code: `:remote:lintAndroidMain`
}

kotlin {
    jvm()
    // The Android remote (`:remote-android` is the app). AGP 9's Android-KMP library plugin: one variant,
    // configured here rather than in a top-level `android {}` block.
    android {
        namespace = "app.backseat.remote"
        // Compose Multiplatform 1.13's Android artifacts (androidx Compose 1.13, androidx.core 1.19) need
        // compileSdk 37.1 or later in every module that uses them; :child stays on 36.
        compileSdk {
            version = release(37) { minorApiLevel = 1 }
        }
        minSdk = 26
        // Compose resources (the bundled Rubik font) are packed into Android assets only with this on.
        androidResources.enable = true
        withHostTest {} // androidHostTest: the pure parts of the Android pieces, on the JVM
    }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Remote"
            isStatic = true
        }
    }

    sourceSets {
        matching { it.name.endsWith("Test") }.configureEach {
            languageSettings.optIn("kotlinx.coroutines.ExperimentalCoroutinesApi") // runTest, currentTime, advanceTimeBy
        }

        commonMain.dependencies {
            api(project(":protocol"))
            api(libs.kotlinx.coroutines.core)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.compose.components.resources) // decodeToImageBitmap, Skia on desktop and iOS
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.websockets)
            implementation(libs.okio) // the videos on this phone
        }
        jvmMain.dependencies {
            implementation(libs.ktor.client.cio)
            implementation(libs.kotlinx.coroutines.swing) // Dispatchers.Main: the UI thread the view model must be confined to
            @Suppress("DEPRECATION") // the explicit per-OS artifacts would tie the build to one OS
            implementation(compose.desktop.currentOs)
            runtimeOnly(libs.slf4j.nop) // Ktor logs through SLF4J; the runner has no log output
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.cio)
            implementation(libs.kotlinx.coroutines.android) // Dispatchers.Main on the main looper
            implementation(libs.androidx.activity.compose) // BackHandler: system Back on the Videos screen
        }
        getByName("androidHostTest").dependencies {
            implementation(kotlin("test"))
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
            implementation(libs.okio.fakefilesystem)
        }
        jvmTest.dependencies {
            implementation(libs.compose.ui.test)
            @Suppress("DEPRECATION") // the explicit per-OS artifacts would tie the build to one OS
            implementation(compose.desktop.currentOs)
        }
    }
}

// The bundled Rubik font (composeResources/font, with its OFL.txt) is read through this class.
compose.resources {
    publicResClass = false
    packageOfResClass = "app.backseat.remote.resources"
}

compose.desktop {
    application {
        mainClass = "app.backseat.remote.MainKt"
    }
}

// The tests read the screens' English texts, whatever language the computer is set to; the language tests set their own.
tasks.withType<Test>().configureEach { systemProperties("user.language" to "en", "user.country" to "US") }

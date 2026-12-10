plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvm()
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
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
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

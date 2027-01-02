pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "backseat"

include(":protocol")

include(":child")

include(":remote")

// The remote as an Android app (the parent's Android phone); `:remote` holds everything it shows.
include(":remote-android")
project(":remote-android").projectDir = file("remoteApp")

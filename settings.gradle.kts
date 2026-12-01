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

rootProject.name = "devicemesh"

// Root build = the pure-Kotlin mesh engine, testable with ./gradlew :mesh-core:test.
// The Flutter app (app/) pulls it in through a composite build (app/android/settings.gradle.kts).
include(":mesh-core")

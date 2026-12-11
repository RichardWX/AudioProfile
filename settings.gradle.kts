// Where Gradle finds build plugins (the Android Gradle plugin comes from Google's repository).
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
// Dependencies may only come from these repositories; a module declaring its own is an error.
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

// The root name also becomes the APK file name (see archivesName in app/build.gradle.kts).
rootProject.name = "AudioProfile"
include(":app")

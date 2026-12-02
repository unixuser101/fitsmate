pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
    plugins {
        // Declared here, not in the root build, so the core can build without Google's Maven.
        id("com.android.application") version "8.7.3"
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "fitsmate"
include(":core")
// The Android app needs the Android SDK. Set FITSMATE_CORE_ONLY=1 to build and test
// only the pure Kotlin core on a machine without it.
if (System.getenv("FITSMATE_CORE_ONLY") == null) include(":app")

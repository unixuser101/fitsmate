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
        // Versions live here and each module applies what it needs, so the core can build
        // without Google's Maven and the Android plugins share one classloader in :app.
        id("com.android.application") version "8.7.3"
        id("org.jetbrains.kotlin.android") version "2.0.21"
        id("org.jetbrains.kotlin.jvm") version "2.0.21"
        id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
        id("org.jetbrains.compose") version "1.7.3"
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
        maven("https://maven.pkg.jetbrains.space/public/p/compose/dev")
    }
}

rootProject.name = "fitsmate"
include(":core")
// The Android app needs the Android SDK. Set FITSMATE_CORE_ONLY=1 to build and test
// only the pure Kotlin core on a machine without it.
if (System.getenv("FITSMATE_CORE_ONLY") == null && System.getenv("FITSMATE_DESKTOP_ONLY") == null) include(":app")
// The Windows (and Mac/Linux) desktop app, built with Compose for Desktop.
if (System.getenv("FITSMATE_CORE_ONLY") == null) include(":desktop")

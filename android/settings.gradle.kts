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
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Odyssey"

// :core is the Kotlin twin of ios/OdysseyKit: models, the API client, hours and formatting,
// and the planner and trip state machines. Plain JVM, so its tests need no emulator.
include(":core")
include(":app")

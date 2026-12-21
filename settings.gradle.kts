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
        // Shizuku is only on Maven Central; google() 404s break resolution
        // through this VM's proxy, so pin the group to Central exclusively.
        exclusiveContent {
            forRepository { mavenCentral() }
            filter { includeGroupByRegex("^(?!androidx\\.|com\\.android\\.|com\\.google\\.android).*") }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "SuperFlasherAdvanced"
include(":app")
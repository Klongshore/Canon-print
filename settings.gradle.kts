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
rootProject.name = "FlipsidePrint"
include(":core")
// `-PcoreOnly` builds and tests the plain Kotlin half on a machine without the Android SDK.
if (!providers.gradleProperty("coreOnly").isPresent) include(":app")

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

rootProject.name = "carro"

include(
    ":app",
    ":core-transport",
    ":core-protocol",
    ":core-video",
    ":core-input",
    ":core-audio",
    ":ui-launcher",
)

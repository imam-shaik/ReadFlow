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

rootProject.name = "ReadFlow"

include(
    ":app",
    ":core:model",
    ":core:data",
    ":core:ui",
    ":document:api",
    ":document:pdf",
    ":document:reflow",
    ":feature:library",
    ":feature:reader",
    ":feature:annotations",
    ":feature:speedread",
    ":feature:goals",
    ":feature:settings",
)

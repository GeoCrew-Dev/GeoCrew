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

rootProject.name = "geocrew-android"
include(":app", ":core:action", ":core:ai", ":core:edit", ":core:files", ":core:geology", ":core:layers", ":core:project", ":core:report", ":core:style", ":core:sync", ":storage")

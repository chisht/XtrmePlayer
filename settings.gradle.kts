pluginManagement {
    repositories {
        google()
        // Google's copy of Maven Central, asked first: Maven Central itself often refuses CI servers (HTTP 429), which failed builds.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google's copy of Maven Central, asked first: Maven Central itself often refuses CI servers (HTTP 429), which failed builds.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "XtrmePlayer"
include(":app")

pluginManagement {
    repositories {
        google()
        mavenCentral()
        // Fallback mirror of Maven Central, in case repo.maven.apache.org is flaky.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Fallback mirror of Maven Central, in case repo.maven.apache.org is flaky.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
    }
}

rootProject.name = "UnlockAgent"
include(":app")

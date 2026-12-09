// Maven Central answers 429 (Too Many Requests) to shared CI IPs, which failed PR builds on Robolectric.
// Google's mirror of Central comes first; Central itself stays as the fallback for anything not mirrored yet.
pluginManagement {
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "SpectrumNotify"
include(":app")

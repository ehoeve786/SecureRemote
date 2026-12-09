// Google's mirror of Maven Central comes first: Maven Central itself rate-limits CI runners (HTTP 429).
// Maven Central stays as the fallback for anything the mirror lacks.
pluginManagement {
    repositories {
        google()
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        mavenCentral()
        gradlePluginPortal()
    }
}
val centralMirror = "https://maven-central.storage-download.googleapis.com/maven2/"

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven { url = uri(centralMirror) }
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "SecureRemoteManager"
include(":app")
include(
    ":core:design", ":core:security", ":core:tunnel", ":core:ssh",
    ":core:domain", ":core:ssh-tools", ":core:terminal", ":core:gonet",
    ":core:server-mcp", ":core:server-http", ":core:mcp"
)

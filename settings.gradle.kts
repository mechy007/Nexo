pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // Cloudburst / NukkitX Maven repos for bedrock-connection and transitive math/natives.
        maven {
            name = "opencollab-snapshots"
            url = uri("https://repo.opencollab.dev/maven-snapshots/")
            content {
                includeGroupByRegex("org\\.cloudburstmc.*")
                includeGroup("com.nukkitx")
            }
        }
        maven {
            name = "opencollab-releases"
            url = uri("https://repo.opencollab.dev/maven-releases/")
            content {
                includeGroupByRegex("org\\.cloudburstmc.*")
                includeGroup("com.nukkitx")
            }
        }
        // dev.kastle.netty transports (raknet / nethernet) are on Maven Central.
    }
}

rootProject.name = "Nexo"
include(":app")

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
        // Cloudburst snapshot Maven repo for bedrock-connection (Beta14-SNAPSHOT).
        maven {
            name = "opencollab-snapshots"
            url = uri("https://repo.opencollab.dev/maven-snapshots/")
            content {
                includeGroup("org.cloudburstmc.protocol")
            }
        }
        // dev.kastle.netty transports (raknet / nethernet) are on Maven Central.
    }
}

rootProject.name = "Nexo"
include(":app")

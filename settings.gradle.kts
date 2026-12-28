plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "kdav"
include("kdav-compression", "kdav-core", "kdav-fuse", "kdav-server", "kdav-web")

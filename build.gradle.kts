import kotlinx.kover.gradle.plugin.dsl.CoverageUnit

plugins {
    base
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kover)
}

allprojects {
    group = "io.bouckaert"
    version = "1.0-SNAPSHOT"
}

// Coverage is that of all modules together, whichever of them has the test.
dependencies {
    kover(project(":kdav-compression"))
    kover(project(":kdav-core"))
    kover(project(":kdav-fuse"))
    kover(project(":kdav-server"))
}

kover {
    reports {
        verify {
            rule("Lines that the tests run") {
                minBound(98)
            }
            rule("Branches that the tests take") {
                minBound(95, CoverageUnit.BRANCH)
            }
        }
    }
}

import kotlinx.kover.gradle.plugin.dsl.CoverageUnit
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    base
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kover)
}

allprojects {
    group = "io.bouckaert"
    version = "1.0-SNAPSHOT"
}

// What all modules in Kotlin have in common.
subprojects {
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        pluginManager.apply("org.jetbrains.kotlinx.kover")
        configure<KotlinJvmProjectExtension> {
            jvmToolchain(rootProject.libs.versions.java.get().toInt())
        }
        dependencies {
            "testImplementation"(kotlin("test"))
        }
        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            // Every module calls native code, or uses one that does. A future Java release will block that otherwise.
            jvmArgs("--enable-native-access=ALL-UNNAMED")
        }
    }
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

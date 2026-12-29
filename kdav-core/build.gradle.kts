plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
    `java-test-fixtures` // for the tests of the other modules
}

/** The page for browsers, which `kdav-web` builds. */
val page = configurations.create("page") {
    isCanBeConsumed = false
}

dependencies {
    api(libs.ktor.server.core)
    implementation(project(":kdav-compression"))
    page(project(":kdav-web", configuration = "page"))
    testImplementation(libs.ktor.server.netty)
    testImplementation(libs.ktor.server.test.host)
}

kotlin {
    explicitApi()
}

tasks.processResources {
    from(page) {
        into("io/bouckaert/kdav/listing")
    }
}

tasks.test {
    maxParallelForks = 6 // every test class has its own directory
}

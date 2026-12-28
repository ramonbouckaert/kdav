plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kover)
    `java-library`
}

/** The page for browsers, which `kdav-web` builds. */
val page = configurations.create("page") {
    isCanBeConsumed = false
}

dependencies {
    api(libs.ktor.server.core)
    implementation(project(":kdav-compression"))
    page(project(":kdav-web", configuration = "page"))
    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.netty)
    testImplementation(libs.ktor.server.test.host)
}

kotlin {
    explicitApi()
    jvmToolchain(libs.versions.java.get().toInt())
}

tasks.processResources {
    from(page) {
        into("io/bouckaert/kdav/listing")
    }
}

tasks.test {
    useJUnitPlatform()
    maxParallelForks = 6 // every test class has its own directory
    jvmArgs("--enable-native-access=ALL-UNNAMED") // for storage.linux
}

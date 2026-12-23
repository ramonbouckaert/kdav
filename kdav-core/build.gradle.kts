plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
}

dependencies {
    api(libs.ktor.server.core)
    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
}

kotlin {
    explicitApi()
    jvmToolchain(27)
}

tasks.test {
    useJUnitPlatform()
}

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
}

dependencies {
    api(libs.ktor.server.core)
    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.netty)
    testImplementation(libs.ktor.server.test.host)
}

kotlin {
    explicitApi()
    jvmToolchain(27)
}

tasks.test {
    useJUnitPlatform()
    maxParallelForks = 6 // every test class has its own directory
    jvmArgs("--enable-native-access=ALL-UNNAMED") // for SystemError
}

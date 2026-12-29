plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

dependencies {
    implementation(project(":kdav-core"))
    implementation(libs.ktor.server.netty)
    implementation(libs.kotlinx.serialization.json)
    runtimeOnly(libs.logback.classic)
    testImplementation(testFixtures(project(":kdav-core")))
}

application {
    mainClass = "io.bouckaert.kdav.server.MainKt"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED") // for Netty and kdav-core
}

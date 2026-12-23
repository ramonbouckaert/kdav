plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

dependencies {
    implementation(project(":kdav-core"))
    implementation(libs.ktor.server.netty)
    runtimeOnly(libs.logback.classic)
}

kotlin {
    jvmToolchain(27)
}

application {
    mainClass = "io.bouckaert.kdav.server.MainKt"
    // Netty loads a native library, which a future Java release will block without this.
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

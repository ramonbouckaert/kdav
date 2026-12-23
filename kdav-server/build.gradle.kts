plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

dependencies {
    implementation(project(":kdav-core"))
    implementation(libs.ktor.server.netty)
    runtimeOnly(libs.logback.classic)
    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(27)
}

// Netty and kdav-core call native code, which a future Java release will block without this.
val nativeAccess = "--enable-native-access=ALL-UNNAMED"

application {
    mainClass = "io.bouckaert.kdav.server.MainKt"
    applicationDefaultJvmArgs = listOf(nativeAccess)
}

tasks.test {
    useJUnitPlatform()
    jvmArgs(nativeAccess)
}

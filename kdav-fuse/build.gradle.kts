plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kover)
    application
}

dependencies {
    implementation(project(":kdav-compression"))
    implementation(libs.jfuse.api)
    runtimeOnly(libs.jfuse.linux.aarch64)
    runtimeOnly(libs.jfuse.linux.amd64)
    testImplementation(kotlin("test"))
    testImplementation(project(":kdav-core"))
    testRuntimeOnly(project(":kdav-server"))
    testImplementation(libs.ktor.server.netty)
}

kotlin {
    jvmToolchain(libs.versions.java.get().toInt())
}

// libfuse is native code, which a future Java release will block without this.
val nativeAccess = "--enable-native-access=ALL-UNNAMED"

application {
    mainClass = "io.bouckaert.kdav.fuse.MainKt"
    applicationDefaultJvmArgs = listOf(
        nativeAccess,
        // It runs all the time and does little, so these are for as little memory as possible, and quick starts.
        "-XX:+UseSerialGC",
        "-XX:TieredStopAtLevel=1",
        "-Xmx64m",
        // For HTTP. Larger buffers and one thread less to wait for take less of the processor.
        "-Djdk.httpclient.bufsize=65536",
        "-Djdk.internal.httpclient.tcp.selector.useVirtualThreads=never",
        // With HTTP/3, what does not fit into this is lost, and the server then sends more slowly. Linux allows less
        // by default, but would give even less than that without this.
        "-Djdk.httpclient.quic.receiveBufferSize=2097152",
    )
}

tasks.startScripts {
    doLast {
        // By default, the C library keeps free memory for each thread, which is a third of all that kdav-fuse has.
        val start = "\nexec "
        val script = unixScript.readText()
        check(start in script)
        unixScript.writeText(script.replace(start, "\nexport MALLOC_ARENA_MAX=${'$'}{MALLOC_ARENA_MAX:-1}$start"))
    }
}

tasks.test {
    useJUnitPlatform()
    maxParallelForks = 4 // every test has its own directory and its own server
    jvmArgs(nativeAccess)
}

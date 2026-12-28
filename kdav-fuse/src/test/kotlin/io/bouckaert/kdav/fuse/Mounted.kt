package io.bouckaert.kdav.fuse

import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.test.fail

/** Whether there is another file system at this folder. */
internal fun Path.isMounted() = " $this " in Path.of("/proc/mounts").readText()

/** Waits until this process of kdav-fuse shows its files at [folder]. */
internal fun Process.awaitMount(folder: Path) {
    while (!folder.isMounted()) {
        check(isAlive) { inputReader().readText() }
        Thread.sleep(20)
    }
}

/** Unmounts this folder, like a user. As long as any program on this computer uses it, that is refused. */
internal fun Path.unmount() {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (true) {
        val process = ProcessBuilder("fusermount3", "-u", "$this").redirectErrorStream(true).start()
        val output = process.inputReader().readText()
        if (process.waitFor() == 0) return
        if (System.nanoTime() > end) fail(output)
        Thread.sleep(50)
    }
}

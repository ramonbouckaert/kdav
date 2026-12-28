package io.bouckaert.kdav.fuse

import java.nio.file.Path
import kotlin.io.path.readText

/** Whether there is another file system at this folder. */
internal fun Path.isMounted() = " $this " in Path.of("/proc/mounts").readText()

/** Waits until this process of kdav-fuse shows its files at [folder]. */
internal fun Process.awaitMount(folder: Path) {
    while (!folder.isMounted()) {
        check(isAlive) { inputReader().readText() }
        Thread.sleep(20)
    }
}

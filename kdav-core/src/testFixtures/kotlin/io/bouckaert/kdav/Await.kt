package io.bouckaert.kdav

import java.util.concurrent.TimeUnit

/**
 * Waits for something that another thread or process does, until [condition] is true. If that takes longer than 10
 * seconds, this fails, and says what there is [instead].
 */
public fun awaitUntil(instead: () -> Any = { "Nothing happens" }, condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (!condition()) {
        check(System.nanoTime() < deadline, instead)
        Thread.sleep(5)
    }
}

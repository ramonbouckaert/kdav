package io.bouckaert.kdav.fuse.mount

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Gives numbers to things that are open, because that is what the kernel has for them. */
internal class Table<T : Any> {
    private val last = AtomicLong()
    private val things = ConcurrentHashMap<Long, T>()

    fun add(thing: T): Long = last.incrementAndGet().also { things[it] = thing }

    operator fun get(number: Long): T = things.getValue(number)

    fun remove(number: Long): T = get(number).also { things.remove(number) }
}

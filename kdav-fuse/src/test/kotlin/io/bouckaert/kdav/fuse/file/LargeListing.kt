package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes

/**
 * Makes a list of very many files. [ListingTest] runs this in a process of its own, because it is about how much memory
 * that takes.
 */
fun main() {
    val listing = Listing().apply { open() }
    listing.fill { found ->
        repeat(400_000) {
            found("a file with a name of 32 " + "$it".padStart(7, '0'), Attributes(size = it.toLong()))
        }
    }
    var sum = 0L
    listing.forEachFrom(0) { entry -> true.also { sum += entry.attributes.size } }
    println("${listing.count - 2} files with $sum bytes")
}

package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes

/**
 * Makes a list of very many files. [ListingTest] runs this in a process of its own, because it is about how much memory
 * that takes.
 */
fun main() {
    val listing = Listing()
    repeat(400_000) {
        listing.add("a file with a name of 32 " + "$it".padStart(7, '0'), Attributes(size = it.toLong()))
    }
    var sum = 0L
    listing.forEachFrom(0) { _, attributes, _ -> true.also { sum += attributes.size } }
    println("${listing.count} files with $sum bytes")
}

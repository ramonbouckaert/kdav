package io.bouckaert.kdav.fuse.mount

import io.bouckaert.kdav.compression.Coding

/** On a computer without libzstd. */
class GzipMountTest : ExtensionsMountTest(listOf(Coding.Gzip))

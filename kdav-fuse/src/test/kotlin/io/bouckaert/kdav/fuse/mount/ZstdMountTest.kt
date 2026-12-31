package io.bouckaert.kdav.fuse.mount

import io.bouckaert.kdav.compression.Coding

/** With the best way to compress. */
class ZstdMountTest : ExtensionsMountTest(listOf(Coding.Zstd))

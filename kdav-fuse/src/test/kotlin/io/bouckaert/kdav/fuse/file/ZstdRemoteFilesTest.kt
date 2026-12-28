package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.compression.Coding

/** With the best way to compress. */
class ZstdRemoteFilesTest : RemoteFilesTest(listOf(Coding.Zstd))

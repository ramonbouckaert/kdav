package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.compression.Coding

/** On a computer without libzstd. */
class GzipRemoteFilesTest : RemoteFilesTest(listOf(Coding.Gzip))

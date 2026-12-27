package io.bouckaert.kdav.fuse.file

import java.io.IOException

/** Something cannot be done, for a reason that a program can expect. */
internal class FileException(val failure: Failure) : IOException(failure.name)

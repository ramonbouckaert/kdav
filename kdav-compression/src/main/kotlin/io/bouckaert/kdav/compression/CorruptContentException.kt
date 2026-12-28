package io.bouckaert.kdav.compression

import java.io.IOException

/** Something is not compressed in the way that it should be. */
public class CorruptContentException(message: String, cause: Throwable? = null) : IOException(message, cause)

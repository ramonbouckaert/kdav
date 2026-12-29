package io.bouckaert.kdav.fuse.client

import java.io.IOException

/**
 * This computer is going to sleep, so nothing is sent to the server. Whatever was asked for has not been done, or can
 * be done again, once it is awake.
 */
internal class PausedException : IOException("This computer is going to sleep")

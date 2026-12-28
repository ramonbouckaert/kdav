package io.bouckaert.kdav.fuse.client

import java.nio.ByteBuffer

/** What the server says about a file, together with the first bytes of the same version. */
internal class Opening(val attributes: Attributes, val content: ByteBuffer)

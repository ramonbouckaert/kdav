package io.bouckaert.kdav.fuse.client

import java.net.ProtocolException

/** The server does not know the unit of a range, for which it answers as if there were none (RFC 9110 section 14.2). */
internal class UnitRefusedException : ProtocolException("The server cannot compress a part of a file")

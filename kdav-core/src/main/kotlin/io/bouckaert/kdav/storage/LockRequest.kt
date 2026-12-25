package io.bouckaert.kdav.storage

import org.w3c.dom.Element
import java.time.Duration

/** What a client asks for in a new lock. The properties are those of [Lock]. */
public class LockRequest(
    public val isExclusive: Boolean,
    public val isInfinite: Boolean,
    public val owner: Element?,
    public val timeout: Duration,
)

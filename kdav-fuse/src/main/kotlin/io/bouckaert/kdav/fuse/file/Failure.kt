package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Status
import io.bouckaert.kdav.fuse.client.StatusException
import java.net.http.HttpTimeoutException

/** Why something cannot be done, with the [number] that Linux has for it. */
internal enum class Failure(val number: Int) {
    NotPermitted(1),
    NotFound(2),
    InputOutput(5),
    OutOfMemory(12),
    AccessDenied(13),
    Busy(16),
    Exists(17),
    OtherFileSystem(18),
    NotFolder(20),
    IsFolder(21),
    InvalidArgument(22),
    NoSpace(28),
    NameTooLong(36),
    NotEmpty(39),
    TooManyLinks(40),
    IllegalSequence(84),
    TimedOut(110),

    /** The file has changed on the server, so what a program has of it does not fit the rest. */
    Stale(116),
    ;

    companion object {
        fun of(e: Throwable): Failure = when (e) {
            is FileException -> e.failure
            is StatusException -> of(e.status)
            is HttpTimeoutException -> TimedOut
            is OutOfMemoryError -> OutOfMemory
            else -> InputOutput
        }

        private fun of(status: Int): Failure = when (status) {
            Status.UNAUTHORIZED, 403, Status.NOT_ALLOWED -> AccessDenied
            Status.NOT_FOUND, Status.CONFLICT -> NotFound
            408, 504 -> TimedOut
            Status.CONDITION_FAILED -> Stale
            414 -> NameTooLong
            423 -> Busy
            502 -> OtherFileSystem // on the server, so that it can only be copied there
            507 -> NoSpace
            else -> InputOutput
        }
    }
}

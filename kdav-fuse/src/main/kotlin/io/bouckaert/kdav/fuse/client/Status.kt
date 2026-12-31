package io.bouckaert.kdav.fuse.client

/** What the numbers in the answers of the server mean (RFC 9110 section 15). */
internal object Status {
    /** Every other status is a failure, also one that is not known. */
    val SUCCESS = 200..299

    const val OK = 200

    /** The part of a file that the request was for. */
    const val PARTIAL_CONTENT = 206

    /** Each thing in the answer has a status of its own (RFC 4918 section 13). */
    const val MULTI_STATUS = 207

    /** The server wants a user name and a password, or others. */
    const val UNAUTHORIZED = 401
    const val NOT_FOUND = 404

    /** The method makes no sense for what is there. For a new folder, that means that there is something already. */
    const val NOT_ALLOWED = 405

    /** The folder for something new is not there. For a new link, it can also mean that there is something already. */
    const val CONFLICT = 409

    /** What is there is not what the request says that it should be, for example because somebody has changed it. */
    const val CONDITION_FAILED = 412

    /** Also if the server does not know how the request is compressed. */
    const val UNSUPPORTED = 415

    /** The part of a file that the request was for would start after its end. */
    const val AFTER_END = 416

    /** The server does not have this method at all. */
    const val NOT_IMPLEMENTED = 501
}

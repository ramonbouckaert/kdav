package io.bouckaert.kdav.authentication

import io.bouckaert.kdav.User

/** What comes of an attempt to log in. */
internal sealed interface Login {
    class Accepted(val user: User) : Login

    data object Refused : Login

    /** The password is right, but the client has to use a new nonce. */
    data object Stale : Login

    /** The login is for a different URL. */
    data object Misdirected : Login
}

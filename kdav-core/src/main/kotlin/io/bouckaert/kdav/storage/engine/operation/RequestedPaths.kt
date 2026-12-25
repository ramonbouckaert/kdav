package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath

/** Reports a failure at or beneath the path [stored] with the spelling of the path that was [requested]. */
internal fun ResourceFailure.requestedAs(requested: ResourcePath, stored: ResourcePath): ResourceFailure =
    if (requested == stored || !path.isWithin(stored)) this
    else ResourceFailure(path.moved(stored, requested), isCollection, cause)

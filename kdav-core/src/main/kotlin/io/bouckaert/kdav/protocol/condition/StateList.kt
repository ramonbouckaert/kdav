package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.storage.Resource

/** Conditions in an `If` header that must all hold for one resource. */
internal class StateList(private val subject: Subject, val conditions: List<StateCondition>) {
    /** Whether they do, if [requested] is what is at the request's URL. */
    fun matches(requested: Resource?): Boolean {
        val resource = when (subject) {
            Subject.RequestUri -> requested
            is Subject.Other -> subject.resource
        }
        return conditions.all { it.matches(resource) }
    }
}

package io.bouckaert.kdav.protocol.access.report

import io.bouckaert.kdav.protocol.access.principal.Principals
import io.bouckaert.kdav.protocol.answer.answer
import io.bouckaert.kdav.protocol.answer.respondAnswers
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.storage.Grantee
import javax.xml.namespace.QName

/** Answers with the properties called [names] of each of the [principals]. */
internal suspend fun Exchange.respondPrincipals(principals: List<Grantee.Named>, names: Set<QName>?) =
    respondAnswers { style ->
        for (principal in principals) {
            val resource = checkNotNull(resources.find(Principals.pathOf(principal)))
            write { answer(resource, style, names) }
        }
    }

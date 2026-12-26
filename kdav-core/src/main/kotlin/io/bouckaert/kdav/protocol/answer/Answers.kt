package io.bouckaert.kdav.protocol.answer

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.http.MINIMAL
import io.bouckaert.kdav.protocol.http.preferences
import io.bouckaert.kdav.protocol.http.preferencesApplied
import io.bouckaert.kdav.protocol.redirect.appliesToReferences
import io.bouckaert.kdav.protocol.response.MultiStatus
import io.bouckaert.kdav.protocol.response.respondMultiStatus

/** What the client wants the answer to be like. */
internal fun Exchange.answerStyle() =
    AnswerStyle(urls.server, call.appliesToReferences, omitsMissing = call.preferences.isMinimal)

/** Answers with a multistatus about properties, in the style that the client wants. */
internal suspend fun Exchange.respondAnswers(content: suspend MultiStatus.(AnswerStyle) -> Unit) {
    val style = answerStyle()
    call.preferencesApplied(MINIMAL.takeIf { style.omitsMissing })
    call.respondMultiStatus { content(style) }
}

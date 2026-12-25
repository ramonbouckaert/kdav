package io.bouckaert.kdav.protocol.method.read

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.PREFER
import io.bouckaert.kdav.protocol.http.REPORT
import io.bouckaert.kdav.protocol.http.depth
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.report.Reports
import io.ktor.http.HttpHeaders
import io.ktor.server.response.header

/** Answers with one of the [reports] (RFC 3253 section 3.6). */
internal class ReportMethod(private val reports: Reports) : DavMethod {
    override val name = REPORT

    override suspend fun Exchange.answer() {
        call.response.header(HttpHeaders.Vary, PREFER)
        val depth = call.depth(default = 0)
        val resource = findReadable()
        val report = reports.parse(call.receiveXml(), resource)
        if (depth > 0 && !report.canHaveDepth) badRequest()
        with(report) { answer(resource, depth) }
    }
}

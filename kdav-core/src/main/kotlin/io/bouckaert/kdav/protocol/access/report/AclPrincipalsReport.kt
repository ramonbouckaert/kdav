package io.bouckaert.kdav.protocol.access.report

import io.bouckaert.kdav.protocol.access.acl.aces
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.propertyNames
import io.bouckaert.kdav.protocol.report.Report
import io.bouckaert.kdav.protocol.report.ReportType
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.dav
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** Everyone in the access control list of a resource (RFC 3744 section 9.2). */
internal class AclPrincipalsReport(private val properties: Set<QName>?) : Report {
    override suspend fun Exchange.answer(resource: Described, depth: Int) =
        respondPrincipals((resource as? LocatedResource)?.principals().orEmpty(), properties)

    private fun LocatedResource.principals(): List<Grantee.Named> {
        val permissions = resource.permissions ?: return emptyList()
        val grantees = listOf(Grantee.Owner) + permissions.aces().map { it.grantee }
        return grantees.mapNotNull {
            when (it) {
                Grantee.Owner -> Grantee.User(permissions.owner)
                Grantee.OwningGroup -> Grantee.Group(permissions.group)
                Grantee.Others -> null
                is Grantee.Named -> it
            }
        }.distinct()
    }

    companion object : ReportType {
        override val name = dav("acl-principal-prop-set")

        override fun parse(request: Element) = AclPrincipalsReport(request.child(dav("prop"))?.propertyNames())
    }
}

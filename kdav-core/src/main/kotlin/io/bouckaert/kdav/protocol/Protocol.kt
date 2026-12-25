package io.bouckaert.kdav.protocol

import io.bouckaert.kdav.protocol.access.acl.aclProperties
import io.bouckaert.kdav.protocol.access.acl.aclPropertiesOfPrincipals
import io.bouckaert.kdav.protocol.access.principal.PrincipalResource
import io.bouckaert.kdav.protocol.access.principal.currentUserPrincipal
import io.bouckaert.kdav.protocol.access.principal.principalCollections
import io.bouckaert.kdav.protocol.access.principal.principalProperties
import io.bouckaert.kdav.protocol.access.report.AclPrincipalsReport
import io.bouckaert.kdav.protocol.access.report.PrincipalMatchReport
import io.bouckaert.kdav.protocol.access.report.PrincipalSearchReport
import io.bouckaert.kdav.protocol.access.report.SearchablePropertiesReport
import io.bouckaert.kdav.protocol.binding.resourceId
import io.bouckaert.kdav.protocol.content.addMember
import io.bouckaert.kdav.protocol.lock.lockProperties
import io.bouckaert.kdav.protocol.method.DavMethods
import io.bouckaert.kdav.protocol.method.lock.LockMethod
import io.bouckaert.kdav.protocol.method.lock.UnlockMethod
import io.bouckaert.kdav.protocol.method.namespace.BindMethod
import io.bouckaert.kdav.protocol.method.namespace.CopyMethod
import io.bouckaert.kdav.protocol.method.namespace.DeleteMethod
import io.bouckaert.kdav.protocol.method.namespace.MkcolMethod
import io.bouckaert.kdav.protocol.method.namespace.MkredirectrefMethod
import io.bouckaert.kdav.protocol.method.namespace.MoveMethod
import io.bouckaert.kdav.protocol.method.namespace.RebindMethod
import io.bouckaert.kdav.protocol.method.namespace.UnbindMethod
import io.bouckaert.kdav.protocol.method.read.GetMethod
import io.bouckaert.kdav.protocol.method.read.OptionsMethod
import io.bouckaert.kdav.protocol.method.read.PropfindMethod
import io.bouckaert.kdav.protocol.method.read.ReportMethod
import io.bouckaert.kdav.protocol.method.read.SearchMethod
import io.bouckaert.kdav.protocol.method.supportedMethods
import io.bouckaert.kdav.protocol.method.version.CheckinMethod
import io.bouckaert.kdav.protocol.method.version.UpdateMethod
import io.bouckaert.kdav.protocol.method.version.VersionControlMethod
import io.bouckaert.kdav.protocol.method.write.AclMethod
import io.bouckaert.kdav.protocol.method.write.OrderpatchMethod
import io.bouckaert.kdav.protocol.method.write.PostMethod
import io.bouckaert.kdav.protocol.method.write.ProppatchMethod
import io.bouckaert.kdav.protocol.method.write.PutMethod
import io.bouckaert.kdav.protocol.method.write.UpdateredirectrefMethod
import io.bouckaert.kdav.protocol.ordering.orderingType
import io.bouckaert.kdav.protocol.property.LiveProperties
import io.bouckaert.kdav.protocol.property.supportedLiveProperties
import io.bouckaert.kdav.protocol.property.update.PropertyRules
import io.bouckaert.kdav.protocol.property.update.rule.ContentLanguageRule
import io.bouckaert.kdav.protocol.property.update.rule.DatatypeRule
import io.bouckaert.kdav.protocol.property.update.rule.ExecutableRule
import io.bouckaert.kdav.protocol.property.update.rule.FileTimeRule
import io.bouckaert.kdav.protocol.property.update.rule.ProtectedPropertyRule
import io.bouckaert.kdav.protocol.property.update.rule.UnsupportedPropertyRule
import io.bouckaert.kdav.protocol.redirect.redirectProperties
import io.bouckaert.kdav.protocol.report.ExpandPropertyReport
import io.bouckaert.kdav.protocol.report.Reports
import io.bouckaert.kdav.protocol.reserved.PageFileUrls
import io.bouckaert.kdav.protocol.reserved.PrincipalUrls
import io.bouckaert.kdav.protocol.reserved.ReservedUrls
import io.bouckaert.kdav.protocol.reserved.VersionUrls
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.protocol.resource.executable
import io.bouckaert.kdav.protocol.resource.quotaProperties
import io.bouckaert.kdav.protocol.resource.resourceProperties
import io.bouckaert.kdav.protocol.search.BasicSearchSchema
import io.bouckaert.kdav.protocol.search.supportedGrammars
import io.bouckaert.kdav.protocol.sync.SyncCollectionReport
import io.bouckaert.kdav.protocol.sync.SyncTokenProperty
import io.bouckaert.kdav.protocol.version.VersionTreeReport
import io.bouckaert.kdav.protocol.version.versionName
import io.bouckaert.kdav.protocol.version.versionProperties
import io.ktor.http.HttpMethod

/**
 * Puts together everything that kdav knows of WebDAV. Each feature has a package of its own, and nothing else has to
 * know all of them. Clients get properties and reports in the order that they have here.
 */
internal object Protocol {
    private val reports = Reports(
        listOf(
            ExpandPropertyReport,
            AclPrincipalsReport,
            PrincipalMatchReport,
            PrincipalSearchReport,
            SearchablePropertiesReport,
            SyncCollectionReport,
            VersionTreeReport,
        ),
    )

    val propertiesOfResources: LiveProperties<LocatedResource> = LiveProperties(
        resourceProperties + quotaProperties + versionName + executable + lockProperties + addMember +
            currentUserPrincipal + resourceId + redirectProperties + orderingType +
            supportedLiveProperties + supportedMethods + reports.supported + supportedGrammars +
            aclProperties + principalCollections + SyncTokenProperty + versionProperties,
    )

    val propertiesOfPrincipals: LiveProperties<PrincipalResource> = LiveProperties(
        principalProperties + currentUserPrincipal + supportedMethods + reports.supported + supportedLiveProperties +
            aclPropertiesOfPrincipals + principalCollections + resourceId,
    )

    private val rules = PropertyRules(
        listOf(
            ProtectedPropertyRule(propertiesOfResources),
            UnsupportedPropertyRule,
            DatatypeRule,
            FileTimeRule,
            ExecutableRule,
            ContentLanguageRule,
        ),
    )

    val methods = DavMethods(
        listOf(
            OptionsMethod,
            GetMethod(HttpMethod.Get),
            GetMethod(HttpMethod.Head),
            PropfindMethod,
            ReportMethod(reports),
            SearchMethod(BasicSearchSchema(propertiesOfResources)),
            PutMethod,
            PostMethod,
            ProppatchMethod(rules),
            AclMethod,
            OrderpatchMethod,
            UpdateredirectrefMethod,
            MkcolMethod(rules),
            MkredirectrefMethod,
            DeleteMethod,
            CopyMethod,
            MoveMethod,
            BindMethod,
            UnbindMethod,
            RebindMethod,
            LockMethod,
            UnlockMethod,
            VersionControlMethod,
            CheckinMethod,
            UpdateMethod,
        ),
    )

    /** What there is besides the resources in the store. */
    val reserved: List<ReservedUrls> = listOf(PrincipalUrls, VersionUrls, PageFileUrls)
}

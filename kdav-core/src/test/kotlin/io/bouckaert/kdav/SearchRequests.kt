package io.bouckaert.kdav

import io.ktor.client.statement.HttpResponse

/** A `DAV:scope`. The [more] is XML too. */
fun scope(href: String, depth: String = "infinity", more: String = ""): String =
    "<scope><href>$href</href><depth>$depth</depth>$more</scope>"

/** A query in the `DAV:basicsearch` grammar. The parts are XML, and are left out if they are null. */
fun searchBody(
    where: String? = null,
    scopes: String = scope("/"),
    select: String = "<prop><getetag/></prop>",
    order: String? = null,
    limit: String? = null,
): String = "<searchrequest xmlns='DAV:' xmlns:x='urn:x' xmlns:xs='http://www.w3.org/2001/XMLSchema' " +
    "xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'><basicsearch>" +
    "<select>$select</select><from>$scopes</from>" +
    (if (where == null) "" else "<where>$where</where>") +
    (if (order == null) "" else "<orderby>$order</orderby>") +
    (if (limit == null) "" else "<limit><nresults>$limit</nresults></limit>") +
    "</basicsearch></searchrequest>"

suspend fun WebDavTestScope.requestSearch(body: String, path: String = "/"): HttpResponse = send("SEARCH", path, body)

suspend fun WebDavTestScope.search(body: String, path: String = "/"): MultiStatus =
    multiStatus(requestSearch(body, path))

/** The URLs of everything that meets the condition [where], in alphabetical order. */
suspend fun WebDavTestScope.found(where: String?): List<String> = search(searchBody(where)).hrefs.sorted()

/** The URLs of everything in the root collection that has the property `urn:x x`, in this [order]. */
suspend fun WebDavTestScope.sorted(order: String): List<String> =
    search(searchBody("<not><is-collection/></not>", order = order)).hrefs

/** Creates a file, with `urn:x x` set to each of [values] in turn. An empty value is not the same as null. */
suspend fun WebDavTestScope.filesWith(vararg values: Pair<String, String?>) {
    for ((path, value) in values) {
        send("PUT", path, "x")
        if (value != null) setProperty(path, "<x:x>$value</x:x>")
    }
}

suspend fun WebDavTestScope.setProperty(path: String, property: String) = proppatch(
    path,
    "<propertyupdate xmlns='DAV:' xmlns:x='urn:x' xmlns:xs='http://www.w3.org/2001/XMLSchema' " +
        "xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'><set><prop>$property</prop></set></propertyupdate>",
)

/** A comparison of `urn:x x` with a literal. */
fun compare(operator: String, literal: String, attributes: String = "", property: String = "<x:x/>"): String =
    "<$operator $attributes><prop>$property</prop><literal>$literal</literal></$operator>"

/** A comparison of `urn:x x` with a literal that has a [type] of XML Schema. */
fun compareTyped(operator: String, type: String, literal: String, property: String = "<x:x/>"): String =
    "<$operator><prop>$property</prop><typed-literal xsi:type='$type'>$literal</typed-literal></$operator>"

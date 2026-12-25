package io.bouckaert.kdav

import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Puts the file at [path] under version control, and returns the URL of its present version. */
suspend fun WebDavTestScope.versionControl(path: String): String {
    assertEquals(200, status("VERSION-CONTROL", path), "VERSION-CONTROL $path")
    return assertNotNull(checkedIn(path), "$path is not checked in")
}

/** Creates a file under version control with this [content], and returns the URL of its first version. */
suspend fun WebDavTestScope.versionedFile(path: String, content: String = "one"): String {
    assertEquals(201, status("PUT", path, body = content))
    return versionControl(path)
}

/** Checks in a file that has been changed, and returns the URL of the new version. */
suspend fun WebDavTestScope.checkIn(path: String, vararg headers: Pair<String, String>): String {
    val response = send("CHECKIN", path) { headers.forEach { (name, value) -> this.headers[name] = value } }
    assertEquals(HttpStatusCode.Created, response.status, "CHECKIN $path")
    return assertNotNull(response.headers["Location"])
}

/** Changes the content of a file and checks it in, and returns the URL of the new version. */
suspend fun WebDavTestScope.nextVersion(path: String, content: String): String {
    assertEquals(204, status("PUT", path, body = content))
    return checkIn(path)
}

fun updateBody(version: String, properties: String? = null): String =
    "<update xmlns='DAV:'><version><href>$version</href></version>" +
        (if (properties == null) "" else "<prop>$properties</prop>") + "</update>"

/** Changes a file back to a [version]. */
suspend fun WebDavTestScope.update(
    path: String,
    version: String,
    properties: String? = null,
    vararg headers: Pair<String, String>,
): HttpResponse = send("UPDATE", path, updateBody(version, properties)) {
    headers.forEach { (name, value) -> this.headers[name] = value }
}

/** The URLs in a property, or null if it is not defined. */
suspend fun WebDavTestScope.versionHrefs(path: String, property: String): List<String>? {
    val result = propfind(path, body = "<propfind xmlns='DAV:'><prop><$property/></prop></propfind>")
    return result.properties(result.hrefs.single())[davName(property)]?.childElements?.map {
        assertEquals(davName("href"), it.qName)
        it.textContent
    }
}

suspend fun WebDavTestScope.checkedIn(path: String): String? = versionHrefs(path, "checked-in")?.single()

suspend fun WebDavTestScope.checkedOut(path: String): String? = versionHrefs(path, "checked-out")?.single()

/** Every version of the file at [path], or of the one that [path] is a version of. */
suspend fun WebDavTestScope.versionTree(path: String, properties: String = "<version-name/>"): MultiStatus =
    multiStatus(send("REPORT", path, "<version-tree xmlns='DAV:'><prop>$properties</prop></version-tree>"))

/** Makes a snapshot that does not come from kdav, and returns its name without the dataset. */
fun WebDavTestScope.snapshot(name: String): String {
    val label = snapshotPrefix(directory) + name
    zfs("snapshot", "${Files.getFileStore(directory).name()}@$label")
    return label
}

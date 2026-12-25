# Standards progress

Tick an item only when it is implemented and covered by a test. Deviations (`D-...`) are listed in
[PLAN.md](../PLAN.md#deviations-from-the-rfcs). Add a token to the `DAV` response
header only when every mandatory item for that standard is ticked.

Status: ⬜ not started · 🟡 in progress · ✅ complete

| Order | Standard | Track | Status |
|---|---|---|---|
| 1 | [RFC 4918](#rfc-4918-webdav) WebDAV (base) | Standards | ✅ |
| 2 | [RFC 4331](#rfc-4331-quota) Quota | Standards | ✅ |
| 3 | [RFC 5689](#rfc-5689-extended-mkcol) Extended MKCOL | Standards | ✅ |
| 4 | [RFC 8144](#rfc-8144-prefer) Prefer | Standards | ✅ |
| 5 | [RFC 5995](#rfc-5995-post-to-add-members) POST to add members | Standards | ✅ |
| 6 | [RFC 5397](#rfc-5397-current-user-principal) Current user principal | Standards | ✅ |
| 7 | [RFC 5842](#rfc-5842-bindings) Bindings | Experimental | ✅ |
| 8 | [RFC 4437](#rfc-4437-redirect-references) Redirect references | Experimental | ✅ |
| 9 | [RFC 4709](#rfc-4709-mounting) Mounting | Informational | ✅ |
| 10 | [RFC 4316](#rfc-4316-property-datatypes) Property datatypes | Experimental | ✅ |
| 11 | [RFC 3648](#rfc-3648-ordered-collections) Ordered collections | Standards | ✅ |
| 12 | [RFC 6578](#rfc-6578-collection-sync) Collection sync | Standards | ✅ |
| 13 | [RFC 3744](#rfc-3744-access-control) Access control | Standards | ✅ |
| 14 | [RFC 3253](#rfc-3253-deltav) DeltaV versioning | Standards | ✅ |
| 15 | [RFC 5323](#rfc-5323-search) SEARCH | Standards | ✅ |

`REPORT` and `DAV:supported-report-set` are defined by RFC 3253, but came with RFC 3744, which needs them. So
does RFC 6578.

## RFC 4918: WebDAV

Every other standard here extends this one. `DAV: 1, 2, 3`

- [x] OPTIONS, with `DAV: 1, 2, 3`
- [x] GET and HEAD, with ETags and conditional requests
- [x] GET and HEAD on a collection, with a page for browsers
- [x] PUT
- [x] DELETE
- [x] MKCOL
- [x] PROPFIND: `prop`, `allprop`, `propname`, `include`; Depth 0, 1, infinity
- [x] PROPPATCH, atomic, with dead properties
- [x] COPY and MOVE, with `Destination`, `Overwrite`, `Depth`
- [x] Live properties: `creationdate`, `displayname`, `getcontentlanguage`, `getcontentlength`,
      `getcontenttype`, `getetag`, `getlastmodified`, `resourcetype`
- [x] 207 Multi-Status
- [x] Precondition and postcondition error bodies
- [x] XML parsing hardened against external entities and entity expansion
- [x] `If` header, with ETags and lock tokens
- [x] LOCK and UNLOCK: exclusive, shared, Depth infinity, refresh, `Timeout`, unmapped URLs
- [x] `lockdiscovery` and `supportedlock`
- [x] Only the creator of a lock can use it (§6.4)
- [x] Digest authentication, and Basic only over a secure connection (§20.1)

## RFC 4331: Quota

- [x] `quota-available-bytes` and `quota-used-bytes`, on collections
- [x] 507 with `quota-not-exceeded` or `sufficient-disk-space`

## RFC 5689: Extended MKCOL

`DAV: extended-mkcol`

- [x] MKCOL with an XML body, atomic
- [x] `mkcol-response` and `valid-resourcetype` errors

## RFC 8144: Prefer

- [x] `return=minimal` for PROPFIND, PROPPATCH and extended MKCOL
- [x] `return=representation` for PUT, POST, COPY and MOVE, and for failed conditions
- [x] `depth-noroot` for PROPFIND
- [x] `Preference-Applied` and `Vary`
- [x] `return=minimal` for `REPORT`

## RFC 5995: POST to add members

- [x] `DAV:add-member` property
- [x] `DAV:supported-live-property-set` property (RFC 3253 §3.1.4)
- [x] POST creates a member with a server-chosen name and returns `Location`
- [x] POST has the same preconditions as PUT
- [x] `Slug` header (RFC 5023 §9.7)

## RFC 5397: Current user principal

- [x] `DAV:current-user-principal`, including `DAV:unauthenticated`

## RFC 5842: Bindings

`DAV: bind`

- [x] `DAV:resource-id`. `DAV:parent-set` is left out (D-5842-3)
- [x] BIND for non-collections, UNBIND and REBIND for everything, all of them atomic
- [x] Refuse bindings to collections (D-5842-1) and across datasets (D-5842-2)
- [x] Locks and properties shared by all bindings of a resource (§2.6, §9)
- [x] COPY keeps the bindings of what it overwrites, and copies those within a collection (§2.3)
- [x] DELETE and MOVE leave other bindings alone (§2.4, §2.5)

Without bindings to collections there can be no loops, so 208 and 508 (§7) are never needed.

## RFC 4437: Redirect references

`DAV: redirectrefs`

- [x] MKREDIRECTREF and UPDATEREDIRECTREF, for temporary and permanent redirects
- [x] 301 and 302 responses with `Redirect-Ref`, also for everything beneath a reference (§11)
- [x] `Apply-To-Redirect-Ref` header, and `DAV:location` in a PROPFIND without it (§8)
- [x] `DAV:reftarget` and `DAV:redirect-lifetime`
- [x] Relative targets (§10)

## RFC 4709: Mounting

- [x] `application/davmount+xml` documents, from GET with `?action=davmount` on any collection

## RFC 4316: Property datatypes

- [x] `xsi:type` kept on PROPPATCH and returned by PROPFIND
- [x] Values validated against the types that XML Schema defines, and refused with 422 if they do not fit

## RFC 3648: Ordered collections

`DAV: ordered-collections`

- [x] `DAV:ordering-type` property and `Ordering-Type` header on MKCOL
- [x] `Position` header on methods that add members
- [x] ORDERPATCH
- [x] PROPFIND returns members in order
- [x] `DAV:supported-method-set` property (RFC 3253 §3.1.3), which §10 requires

§9, on versions of ordered collections, is listed under RFC 3253.

## RFC 6578: Collection sync

- [x] `sync-collection` REPORT, with `sync-level` 1 and infinite
- [x] `DAV:sync-token` property, and tokens in the `If` header
- [x] `valid-sync-token` error for expired tokens
- [x] Removed members reported as 404 (except D-6578-1)
- [x] Truncated results and `limit`

All of it needs permission to make and destroy snapshots. Without that, nothing is advertised.

## RFC 3744: Access control

`DAV: access-control`

Built on POSIX ACLs. Deviations: D-3744-1 to D-3744-6.

- [x] Principal resources for a user and their own groups: `principal-URL`, `alternate-URI-set`,
      `group-membership`
- [x] Principal resources for everyone that an ACL can name, and `group-member-set`
- [x] `owner`, `group`, `acl`, `acl-restrictions`, `inherited-acl-set`, `principal-collection-set`
- [x] `supported-privilege-set` and `current-user-privilege-set`
- [x] ACL method
- [x] Privileges enforced on every method, with `need-privileges` errors. POST needs `DAV:bind` on the
      collection (RFC 5995 §5)
- [x] Reports: `acl-principal-prop-set`, `principal-match`, `principal-property-search`,
      `principal-search-property-set`, `expand-property`

## RFC 3253: DeltaV

The standard is split into optional features, each with its own `DAV` token. `DAV: version-control, update`

History comes from ZFS snapshots. Deviations: D-3253-1 to D-3253-3, and D-3253-5 to D-3253-16.

- [x] REPORT, `expand-property` and `supported-report-set`, which RFC 3744 needs (`supported-live-property-set` came
      with RFC 5995, `supported-method-set` with RFC 3648)
- [x] `version-control`: VERSION-CONTROL, `version-tree`, and how other methods treat versions and files that have them
- [x] Properties of files: `checked-in`, `checked-out`, `auto-version`
- [x] Properties of versions: `predecessor-set`, `successor-set`, `checkout-set`, `version-name`
- [x] CHECKIN
- `checkout-in-place`: CHECKOUT, UNCHECKOUT (left out: D-3253-5)
- `version-history` (left out: D-3253-14)
- `label`: LABEL (left out: D-3253-6)
- [x] `update`: UPDATE
- `working-resource` (left out: D-3253-8)
- `workspace`: MKWORKSPACE (left out: D-3253-7)
- `merge`: MERGE (left out: D-3253-9)
- `baseline`: BASELINE-CONTROL (left out: D-3253-15)
- `activity`: MKACTIVITY (left out: D-3253-10)
- `version-controlled-collection` (left out: D-3253-16), and so the order of the members in it (RFC 3648 §9)

## RFC 5323: SEARCH

- [x] SEARCH, the `DASL` header and `DAV:supported-query-grammar-set`
- [x] `DAV:basicsearch` grammar: `select`, `from`, `where`, `orderby` and `limit`, with three-valued logic
- [x] Optional parts: several scopes, `include-versions`, `like`, `typed-literal`, `language-defined`,
      `language-matches` and `caseless`
- `contains`, which searches the contents of files, and `score` (left out: D-5323-1)
- [x] Query schema discovery

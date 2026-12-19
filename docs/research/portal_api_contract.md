# Maven Central "Central Portal Publisher API" contract and content requirements

State as read on 2026-12-16. Evidence labels used below:

- **[DOC]** Sonatype documentation or the OpenAPI document.
- **[SRC]** source code of Sonatype's own open-source Maven plugin, which calls the same API.
- **[OBS]** something directly observed on public pages (repo1.maven.org listings, keyserver lookups, Portal UI JavaScript).
- **[SEC]** secondary evidence: third-party issues, forum posts, third-party client source.

No Sonatype API was called. No login, upload or POST was made to Sonatype. No command was blocked by sandboxing. Two sources could not be read: the Red Hat Jira pages (they return only the word "Jira") and, late in the research, the GitHub REST API (anonymous rate limit); affected issues were read as web pages instead.

## 1. What are the endpoints, parameters, bodies, status codes and error shapes?

### Takeaway
There is an official OpenAPI 3.0.0 document ("Central Publisher API" 1.0) with 9 operations. It is not offered as a separate file; it is embedded in the HTML of https://central.sonatype.com/api-doc. It includes "is this version published", "list deployments" and "browse files", which the prose guide does not mention.

### Cited Findings

Base URL `https://central.sonatype.com`. All rows are [DOC] from the [OpenAPI document](https://central.sonatype.com/api-doc).

| # | Method and path | Parameters | Success | Documented errors |
|---|---|---|---|---|
| 1 | `POST /api/v1/publisher/upload` | query `name` (optional, defaults to file name), query `publishingType` (optional: `USER_MANAGED`, `AUTOMATIC`); body `multipart/form-data`, one part `bundle` (binary) | 201 `text/plain`, body is the deployment id (UUID) | 400, 401, 403, 413 (`text/plain`), 500 |
| 2 | `POST /api/v1/publisher/status` | query `id` (required) | 200 JSON status object | 400, 401, 403, 404, 500 |
| 3 | `POST /api/v1/publisher/deployment/{deploymentId}` (publish; only from `VALIDATED`) | path id | 204, no body | 400, 401, 403, 404, 500 |
| 4 | `DELETE /api/v1/publisher/deployment/{deploymentId}` (drop; only from `FAILED` or `VALIDATED`) | path id | 204, no body | 401, 403, 404, 500 |
| 5 | `GET /api/v1/publisher/published` | query `namespace`, `name`, `version` (all required) | 200 JSON, `{"published": true}` | 400, 401, 403, 500 |
| 6 | `GET /api/v1/publisher/deployments` | query, all optional: `namespace` (exact), `deploymentName` (case-insensitive substring), `deploymentState`, `page` (default 0), `size` (default 20), `sortField` (`deploymentName`, `createTimestamp`), `sortDirection` (`asc`, `desc`; default `desc`) | 200 JSON page | 400, 401, 404 ("Namespace not found or caller not authorized for the requested namespace"), 500 |
| 7 | `POST /api/v1/publisher/deployments/files` (browse contents) | JSON body: `sortField` (required, e.g. `createdTimestamp`), optional `page`, `size`, `sortDirection`, `deploymentIds[]`, `pathStarting` | 200 JSON page with files | 400, 401, 403, 500 |
| 8 | `GET /api/v1/publisher/deployment/{deploymentId}/download/{relativePath}` | path | 200 `application/octet-stream` | 400, 401, 403, 500 |
| 9 | `GET /api/v1/publisher/deployments/download/{relativePath}` (any validated deployment holding that file) | path | 200 `application/octet-stream` | 400, 401, 403, 500 |

- Paths 3, 4 and 8 use singular `deployment`; 6, 7 and 9 use plural `deployments`. — [OpenAPI](https://central.sonatype.com/api-doc)
- The upload part must be `application/octet-stream`, named `bundle`, "and a defined filename". `publishingType` defaults to `USER_MANAGED`. — [Portal API guide](https://central.sonatype.org/publish/publish-portal-api/)
- Error body (`ErrorResponse`): required `httpStatus` (int), `errorCode` (int), `message` (string); nullable `explanation` (string), `data` (object). Example: `{"httpStatus":403,"errorCode":10403,"message":"User does not have permission to create deployments","explanation":null,"data":null}`. In every example `errorCode` is 10000 plus the HTTP status. — [OpenAPI](https://central.sonatype.com/api-doc)
- Wrong credentials may come back as 400 ("Invalid authorization credentials"), not only 401. Both are documented on upload and status. — [OpenAPI](https://central.sonatype.com/api-doc)
- Status 200 body, from the guide: `deploymentId`, `deploymentName`, `deploymentState`, `purls[]`, and `errors` when failed. — [Portal API guide](https://central.sonatype.org/publish/publish-portal-api/). The OpenAPI schema for it is only `"type": "object"` plus an example. — [OpenAPI](https://central.sonatype.com/api-doc)
- [SRC] Sonatype's own client types the status body as `errors: Map<String, List<String>>` plus `warnings: List<String>`, and ignores unknown fields. `warnings` is not in the prose guide or OpenAPI for this endpoint. — [plugin source, client/model](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin). Usage-limit warnings were added to the plugin in 0.11.0. — [Maven plugin release notes](https://central.sonatype.org/publish/publish-portal-maven/)
- [SRC] For `/published`, the same client parses a flat JSON map and reads the key `published`. (The OpenAPI example is oddly nested.) — [plugin source, ComponentPublishedEndpoint](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin)
- List item fields: `deploymentId`, `deploymentName`, `namespace`, `deploymentState`, `createTimestamp` and `updateTimestamp` (ISO-8601), `deploymentComponents[]` of `{purl, name, path, errors[], warnings[]}`. Page fields: `page`, `pageSize`, `pageCount`, `totalResultCount`. — [OpenAPI](https://central.sonatype.com/api-doc)
- Browse item fields: `deploymentId`, `deploymentName`, `deploymentState`, `deploymentType` (`BUNDLE`, `SINGLE`), `createTimestamp` (epoch milliseconds, unlike the list endpoint), `purls[]`, `deployedComponentVersions[]` of `{name, path, errors[], warnings[]}`, and in the example `deploymentFiles[]` of `{relativePath, fileName, fileSize, fileTimestamp}`. — [OpenAPI](https://central.sonatype.com/api-doc)
- Webhooks exist (set up in the UI): JSON `POST` with `deploymentId`, `deploymentName`, `timestamp`, `status` (`VALIDATED`, `PUBLISHING`, `PUBLISHED`, `FAILED`), `packageUrls[]`, `centralPaths[]`. Known issue: the `PUBLISHED` call can be duplicated or missing. — [Portal guide](https://central.sonatype.org/publish/publish-portal-guide/)

### Inferences
- Parse leniently: the state enums in the OpenAPI are inconsistent (the list enum omits `PENDING`; the browse enum omits `VALIDATED`).
- Read error bodies as text first, then try JSON: 413 is plain text and gateway errors (502, 503) may not be JSON.

### Gaps
- No endpoint is documented for: listing namespaces, reading the current user, managing tokens, or reading usage limits. The Portal UI calls undocumented paths (`/api/v1/user`, `/api/v2/usertokens`, `/api/internal/...`) [OBS, [Portal UI scripts](https://central.sonatype.com/usertoken)]; whether they accept a user token is unknown, and they are not a public contract.
- Maximum `size` for paging is not documented.
- Whether `/published` returns 403 for a namespace you do not own is not documented.

## 2. How does authentication work, and can a token and namespace permission be tested without uploading?

### Takeaway
Header is `Authorization: Bearer base64(tokenUsername:tokenPassword)`. No dedicated "test my token" or "can I publish to this namespace" call is documented. The best read-only approximation is `GET /api/v1/publisher/deployments?namespace=<ns>&size=1`, because the OpenAPI says 401 for bad authentication and 404 for a namespace that is missing or not authorized.

### Cited Findings
- Token is a generated username and password pair; join with `:`, base64 encode, send as `Bearer`. The non-standard scheme `UserToken` with the same value also works but may be dropped later. — [Portal API guide](https://central.sonatype.org/publish/publish-portal-api/)
- [SRC] Sonatype's own plugin still sends the `UserToken` scheme. — [plugin source, PublisherConstants and UserTokenAuthProvider](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin)
- The OpenAPI also lists HTTP Basic as a scheme. — [OpenAPI](https://central.sonatype.com/api-doc). However, plugin 0.5.0 removed account username/password support "as the API has removed support". — [Maven plugin release notes](https://central.sonatype.org/publish/publish-portal-maven/)
- Tokens are created at `https://central.sonatype.com/usertoken` with a display name and an expiration. They cannot be shown again after the dialog closes. — [Generate a Portal token](https://central.sonatype.org/publish/generate-portal-token/)
- [OBS] The UI offers: does not expire, one month, three months, six months, custom. It shows the states Active, Expiring Soon, Expired, Does Not Expire, Revoked. — [Portal UI scripts](https://central.sonatype.com/usertoken)
- Being authorized on namespace `com.example` covers every groupId that starts with it; authorization on `com.example.child` does not cover `com.example`. — [Namespaces vs groupIds](https://central.sonatype.org/faq/namespaces-vs-groupids/)
- Old OSSRH tokens give 401. — [OSSRH Staging API page](https://central.sonatype.org/publish/publish-portal-ossrh-staging-api/)
- [SEC] A missing namespace permission shows up as a validation error after upload: `Namespace 'org.sonatype.nexus' is not allowed`. This string is in the official example response. — [OpenAPI](https://central.sonatype.com/api-doc)
- [SEC] Plugin authors asked for a credential and namespace check; the Gradle plugin nmcp closed the request with only a local "credentials are present" check. — [nmcp #103](https://github.com/GradleUp/nmcp/issues/103)
- [SEC] An AWS project's proposed preflight checks the token with a read-only `GET /manual/search/repositories?state=open&ip=any` on the OSSRH Staging API, expecting 200. — [aws-otel-java-instrumentation PR 1494](https://github.com/aws-observability/aws-otel-java-instrumentation/pull/1494)
- [SEC] 401 has been seen at random during status polling with valid credentials. — [JReleaser #1757](https://github.com/jreleaser/jreleaser/issues/1757), [JReleaser #1850](https://github.com/jreleaser/jreleaser/issues/1850)

### Inferences
Read-only approximations, best first. None is documented as a credential test, and none was tried here:

| Call | What a good answer would suggest | Limit |
|---|---|---|
| `GET /deployments?namespace=X&size=1` | 200: token valid and caller is authorized for X in some way. 401: bad token. 404: X missing or not authorized | Exact-match filter: use the registered namespace, not a sub-groupId. Does not prove publish permission as opposed to view permission |
| `GET /deployments?size=1` | 200: token valid | Says nothing about a namespace |
| `GET /published?namespace=&name=&version=` | 200: token valid, and tells whether the version exists | Namespace permission unclear |

- A full proof of permission needs a real `USER_MANAGED` upload followed by `DELETE`. That is an upload, so it falls outside "without uploading", but it does not publish.
- One 401 in the middle of polling should be retried, not treated as fatal.

### Gaps
- No documented way to query or revoke a token through the API, or to read its expiry date.
- Whether the 404 on `/deployments` also appears for a child groupId of an owned namespace is undocumented.

## 3. What is the deployment state machine, and how long does it take? Which limits apply?

### Takeaway
States are `PENDING`, `VALIDATING`, `VALIDATED`, `PUBLISHING`, `PUBLISHED`, `FAILED`. Validation normally takes "a few minutes"; publishing has no documented maximum and has taken many hours during incidents. Poll no faster than every 5 seconds. The bundle limit is 1 GB. Monthly organization limits and a commercial-use rule took effect on October 1, 2026.

### Cited Findings

```
upload (201) -> PENDING -> VALIDATING -> VALIDATED --POST deployment/{id}--> PUBLISHING -> PUBLISHED
                               |             |        (or automatic)             |
                               v             +--DELETE--> dropped                v
                             FAILED --DELETE--> dropped                       FAILED
```

- State meanings. — [Portal API guide](https://central.sonatype.org/publish/publish-portal-api/)
- `AUTOMATIC`: goes straight to publishing if validation passes. `USER_MANAGED` (default): stops at `VALIDATED` until it is published by UI or by `POST /deployment/{id}`. — [Portal API guide](https://central.sonatype.org/publish/publish-portal-api/)
- `FAILED` can mean "Validation or publishing failed". — [Portal guide, webhook table](https://central.sonatype.org/publish/publish-portal-guide/)
- **Error shape.** `errors` is an object. Each key is a component purl, or `common` for bundle-wide problems; each value is a list of plain strings. There are no error codes. Real example:

```json
{
  "deploymentState": "FAILED",
  "errors": {
    "common": ["Bundle has content that does NOT have a .pom file: xyz/migoo/springboot/migoo-framework-dependencies"],
    "pkg:maven/com.devonfw.tools.IDEasy/ide-doc@2026.11.001?type=pom": ["Invalid signature for file: ide-doc-2026.11.001.pom.asc - Could not find a public key by the key fingerprint. Please ensure it is uploaded to one of the PGP servers we support."]
  }
}
```

  This JSON is assembled from plugin console output in [plugin issue #1](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin/issues/1) and [IDEasy #2868](https://github.com/devonfw/IDEasy/issues/2868) [SEC]; the map type is from the [plugin source](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin) [SRC].
- Message strings seen (not a documented list):

| Message | Source |
|---|---|
| `Component with package url: '<purl>' already exists` | [OpenAPI example](https://central.sonatype.com/api-doc) |
| `Component with coordinate '<g:a:v>' is currently being published in another deployment (<id>)` | [IDEasy #2386](https://github.com/devonfw/IDEasy/issues/2386) |
| `Namespace '<ns>' is not allowed` | [OpenAPI example](https://central.sonatype.com/api-doc) |
| `Deployment contains files for multiple namespaces: a, b` | [kimney PR 31](https://github.com/surefold/kimney/pull/31) |
| `Sources must be provided but not found in entries` / `Javadocs must be provided but not found in entries` | [OpenAPI example](https://central.sonatype.com/api-doc) |
| `Project name is missing` | [plugin issue #17](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin/issues/17) |
| `Missing signature for file: <file>` | [plugin issue #17](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin/issues/17) |
| `Invalid signature for file: <file>.asc - <reason>` | [IDEasy #2868](https://github.com/devonfw/IDEasy/issues/2868), [libxmtp #3925](https://github.com/xmtp/libxmtp/issues/3925) |
| `Invalid sha1 checksum for file: <file>` / `Invalid md5 checksum for file: <file>` | [gradle-nexus #391](https://github.com/gradle-nexus/publish-plugin/issues/391) |
| `File path '<dir>' is not valid for file '<file>'` | [pulumi #1416](https://github.com/pulumi/pulumi-pulumiservice/issues/1416) |
| `Dependency version information is missing for dependency: <g:a>` | [SKaiNET PR 532](https://github.com/SKaiNET-developers/SKaiNET-transformers/pull/532) |
| `Dependencies to SNAPSHOT versions not allowed for dependency: <g:a>` | [Sonatype community, Oct 2025](https://community.sonatype.com/t/deployment-error-dependencies-to-snapshot-versions-not-allowed/15647) |
| `Bundle has content that does NOT have a .pom file: <dirs>` | [plugin issue #1](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin/issues/1) |

- **Durations.** "Validation should not take more than a few minutes." — [Portal guide](https://central.sonatype.org/publish/publish-portal-guide/). No publishing time is documented.
- Sonatype's plugin: poll every 5 seconds (the minimum allowed), maximum wait 1800 seconds by default, and the maximum wait cannot be set lower than 1800. — [Maven plugin page](https://central.sonatype.org/publish/publish-portal-maven/)
- Publishing delays of hours: [Nov 6, 2025](https://status.maven.org/incidents/vszppss7pjmb), [Feb 9, 2026](https://status.maven.org/incidents/yl91bbtmmgld), [Apr 30, 2026](https://status.maven.org/incidents/k5x689wxkpgk). In the Nov 2025 case files were already on repo1 while the deployment stayed in `PUBLISHING`.
- [SEC] Waiting for `PUBLISHED` timed out after about an hour in August 2026, and the same deployment later published. — [IDEasy #2386](https://github.com/devonfw/IDEasy/issues/2386)
- [SEC] A single 502 on the first status poll failed a client's build while Central published the version anyway; every retry then failed with "already exists". — [51Degrees #233](https://github.com/51Degrees/common-ci/issues/233)
- Deployments are removed from the list after 90 days. — [What happened to my deployments](https://central.sonatype.org/faq/what-happened-to-my-deployments/)
- **Rate limits.** None documented for the Publisher API; 429 is not in the OpenAPI for any operation. — [OpenAPI](https://central.sonatype.com/api-doc). "Aggressive retry logic" can trigger abuse detection and removal of publishing access. — [Publish access removed](https://central.sonatype.org/faq/publish-access-removed/). The documented 429 rules are about downloads from Central. — [429 FAQ](https://central.sonatype.org/faq/429-error/)
- **Size.** One archive per upload, up to 1 GB. — [Upload page](https://central.sonatype.org/publish/publish-portal-upload/). Too large gives 413. — [OpenAPI](https://central.sonatype.com/api-doc)
- **Monthly limits (new in 2026).** File count, release size and release count per organization per calendar month. The thresholds sit at about the 90th percentile of publishers, published as 1,167 files, 78 MB and 7 releases per month; the Usage Center (login needed) is the source of truth. Going over starts a 30-day grace period; after that, new releases that stay over the limit are refused. Open source projects can ask for higher limits. — [Publishing limits](https://central.sonatype.org/publish/maven-central-publishing-limits/)
- Enforcement was moved to October 1, 2026. — [July 16, 2026 news](https://central.sonatype.org/news/20260716_publisher_pro_update/)
- **Commercial use.** From October 1, 2026 a paid "Maven Central Publisher Pro" plan is required for any artifact "of a commercial nature", whatever the volume. Build tooling and SDKs tied to a commercial offering are named. Being maintained by a company does not by itself make a project commercial. — [September 8, 2026 news](https://central.sonatype.org/news/20260908_publisher_tiers_commercial_use/), [Publishing limits](https://central.sonatype.org/publish/maven-central-publishing-limits/)

### Inferences
- Sensible client defaults: poll every 5 to 10 seconds with back-off; retry 5xx, 429, timeouts and a lone 401; allow at least 30 minutes; on timeout print the deployment id and exit with "still publishing", not "failed".
- Never upload again after a lost status response. First look up the deployment id, then `/published`.
- A plain jar component needs 16 files (4 files, each with `.asc`, `.md5`, `.sha1`). Adding `.sha256` and `.sha512` makes 24. Sonatype's advice on reducing file count treats checksum files as counted ([Reducing usage](https://central.sonatype.org/publish/reducing-publishing-usage/)), so this matters for the monthly file limit.

### Gaps
- What the API returns when a monthly limit blocks a release (status code and body) is undocumented.
- No per-bundle file-count limit is documented.
- No documented maximum for validation or publishing time.
- Whether a definition of "release count" treats a multi-component bundle as one event is not fully clear: "a distinct publish operation" ([Usage Center](https://central.sonatype.org/publish/publish-portal-usage-center/)).

## 4. Is a deployment atomic? What about existing versions, immutability and retries?

### Takeaway
Validation is all-or-nothing for the bundle: one bad component, including one that already exists, fails the whole deployment. Published versions can never change. A `FAILED` deployment publishes nothing, may be dropped, and the same version can be uploaded again. Atomicity during the `PUBLISHING` step is not documented, and there are signs that components appear one at a time.

### Cited Findings
- "If your components do not meet all the requirements your Deployment will fail"; after fixing, "start a new Deployment" with the updated zip. — [Portal guide](https://central.sonatype.org/publish/publish-portal-guide/)
- Including an already published component "normally would cause publishing to fail"; the plugin's `ignorePublishedComponents` option leaves those components out of the bundle. — [Maven plugin page](https://central.sonatype.org/publish/publish-portal-maven/). [SRC] It does so by calling `/published` per component. — [plugin source](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin)
- [SEC] After one component had an invalid POM, the whole version was never published. — [SKaiNET PR 532](https://github.com/SKaiNET-developers/SKaiNET-transformers/pull/532)
- [SEC] Uploading 32 already published modules again was rejected for all 32. — [pelican PR 463](https://github.com/surefold/pelican/pull/463)
- Published components are never changed or removed by publishers; a bug needs a new version. — [Immutability](https://central.sonatype.org/publish/requirements/immutability/), [Can I change a component](https://central.sonatype.org/faq/can-i-change-a-component/). Sonatype itself may remove content for legal or abuse reasons. — [Producer terms](https://central.sonatype.org/publish/producer-terms/)
- Dropping is allowed only in `VALIDATED` or `FAILED`. Sonatype asks publishers not to drop a failed deployment they want support for. — [Portal API guide](https://central.sonatype.org/publish/publish-portal-api/)
- [SEC] While one deployment was still `PUBLISHING`, a rerun got "currently being published in another deployment" for one component and "already exists" for another of the same release. — [IDEasy #2386](https://github.com/devonfw/IDEasy/issues/2386)
- [SEC] Splitting a release into one bundle per module leads to partly published releases. — [JReleaser #1869](https://github.com/jreleaser/jreleaser/issues/1869)

### Inferences
- Safest flow for several components: one bundle, `USER_MANAGED`, wait for `VALIDATED`, then `POST` to publish. For several namespaces (several bundles, see section 5): get every bundle to `VALIDATED` before publishing any.
- [IDEasy #2386](https://github.com/devonfw/IDEasy/issues/2386) suggests components within one bundle become visible at different times. After `PUBLISHING` starts there is no documented way to cancel.
- Dropping the failed deployment does not appear to be required before uploading the same version again; the guide simply says to start a new one. One user assumed a failed version number was "burned" ([IDEasy #2868](https://github.com/devonfw/IDEasy/issues/2868)); nothing in Sonatype's documentation supports that.

### Gaps
- No Sonatype statement on atomicity of the publishing step, or on cleanup if publishing itself fails.
- Whether two unpublished `VALIDATED` deployments may hold the same version is undocumented.

## 5. What is the bundle layout? Can a bundle hold several components and namespaces?

### Takeaway
A zip (or tar.gz) whose root is the Maven repository layout, e.g. `com/example/lib/1.0.0/lib-1.0.0.jar`. Several components are fine. Files from more than one namespace are rejected; this rule is enforced but not documented.

### Cited Findings
- The archive must follow the Maven Repository Layout from its root; "common archive extensions, e.g. zip, tar.gz"; may contain more than one component. — [Upload page](https://central.sonatype.org/publish/publish-portal-upload/)
- [SEC] One namespace per deployment: `Deployment contains files for multiple namespaces: dev.surefold, io.github.matthewjones372` (Nov 2026). — [kimney PR 31](https://github.com/surefold/kimney/pull/31). Same error in [compress4j PR 270](https://github.com/hominux/compress4j/pull/270) (Oct 2026), [rudder-sdk-kotlin PR 308](https://github.com/rudderlabs/rudder-sdk-kotlin/pull/308) (Apr 2026) and [xtext #3398](https://github.com/eclipse-xtext/xtext/issues/3398) (Apr 2025).
- [SEC] The rudder case listed `com.rudderstack`, `com.rudderstack.integration.kotlin` and `com.rudderstack.sdk.kotlin` as different namespaces, so a parent and its children can count as separate. — [rudder-sdk-kotlin PR 308](https://github.com/rudderlabs/rudder-sdk-kotlin/pull/308)
- The list endpoint has a single `namespace` field per deployment. — [OpenAPI](https://central.sonatype.com/api-doc)
- [SEC] The directory must match the groupId exactly; a groupId with a trailing dot failed. — [pulumi #1416](https://github.com/pulumi/pulumi-pulumiservice/issues/1416)
- Zip entries must use `/`: Sonatype's plugin tracks and fixed back-slash entries on Windows as a bug. — [plugin issues list](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin/issues)

### Inferences
- Most likely the check groups files by *registered* namespace: different groupIds under one registered namespace share a bundle, and a child that is registered separately needs its own bundle. The sources do not confirm this.
- A bundle builder should group components by namespace and make one deployment for each.

### Gaps
- Multi-namespace behaviour appears nowhere in Sonatype's documentation.
- Whether directory entries in the zip matter is undocumented.

## 6. Which files are needed per component, and which are allowed or rejected?

### Takeaway
Per jar component: POM, jar, `-sources.jar`, `-javadoc.jar`; each needs `.asc`, `.md5` and `.sha1`. `.sha256` and `.sha512` are optional. `.asc` files need no checksums. `packaging=pom` needs only the signed POM. Extra classifier jars do not need their own sources or javadoc. Any extra file is accepted inside a version directory if signed and checksummed; metadata files outside a version directory are rejected.

### Cited Findings

| File | Required? | Needs `.asc` | Needs `.md5` + `.sha1` | Evidence |
|---|---|---|---|---|
| `a-v.pom` | yes | yes | yes | [Requirements](https://central.sonatype.org/publish/requirements/) |
| `a-v.jar` | if packaging is not `pom` | yes | yes | [Requirements](https://central.sonatype.org/publish/requirements/) |
| `a-v-sources.jar`, `a-v-javadoc.jar` | if packaging is not `pom`; placeholder jars allowed | yes | yes | [Requirements](https://central.sonatype.org/publish/requirements/) |
| `*.asc` | yes, one per file above | no | no | [Requirements](https://central.sonatype.org/publish/requirements/) |
| `*.sha256`, `*.sha512` | no, supported | no | no | [Requirements](https://central.sonatype.org/publish/requirements/) |
| `a-v-tests.jar` or other classifier jar | no | yes | yes | see below |
| `*.sigstore.json` | no | no (seen without) | seen with | [Sigstore news](https://central.sonatype.org/news/20250128_sigstore_signature_validation_via_portal/), [byte-buddy listing](https://repo1.maven.org/maven2/net/bytebuddy/byte-buddy/1.18.17-jdk5/) |
| `maven-metadata*.xml` | no | - | - | leave out, see below |

- Checksum files contain the hex value. — [Requirements](https://central.sonatype.org/publish/requirements/)
- Checksums of `.asc` files are "generally not required" and raise the file count. — [Reducing usage](https://central.sonatype.org/publish/reducing-publishing-usage/)
- The sources and javadoc rule is written for "every `<artifactId>-<version>.jar`", i.e. the main jar. — [Requirements](https://central.sonatype.org/publish/requirements/)
- [OBS] Classifier proof: `ide-cli` 2026.11.002 is on Central with `-tests.jar` and no `-tests-sources` or `-tests-javadoc`. It also has signed `.tar.gz`, `.msi` and `.pkg` files. — [repo1 listing](https://repo1.maven.org/maven2/com/devonfw/tools/IDEasy/ide-cli/2026.11.002/). The failed Portal deployment one version earlier contained the same file set, which shows the Portal was the route. — [IDEasy #2868](https://github.com/devonfw/IDEasy/issues/2868)
- [OBS] `packaging=pom` proof: `ide-doc` 2026.11.002 has only a POM and an attached PDF, no sources or javadoc. — [repo1 listing](https://repo1.maven.org/maven2/com/devonfw/tools/IDEasy/ide-doc/2026.11.002/)
- [SEC] A Red Hat ticket says its validation logic requires sources and javadoc for every jar, including classifier jars. That is Red Hat's own pre-check, known here only from a search summary. — [NEXUS-960](https://issues.redhat.com/browse/NEXUS-960). It does not fit the observed `ide-cli` release.
- [OBS] Unusual extra files on Central in 2026: Gradle `.module`, `-kotlin-tooling-metadata.json`, `-cyclonedx.json`, each with `.asc`, `.md5`, `.sha1`. — [okhttp 5.5.1](https://repo1.maven.org/maven2/com/squareup/okhttp3/okhttp/5.5.1/), [byte-buddy](https://repo1.maven.org/maven2/net/bytebuddy/byte-buddy/1.18.17-jdk5/)
- Metadata rejected: `maven-metadata-local.xml` at artifact level gave `Bundle has content that does NOT have a .pom file`; Sonatype's plugin deletes such files before bundling. — [Maven plugin release notes, 0.12.0](https://central.sonatype.org/publish/publish-portal-maven/), [plugin issue #1](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin/issues/1)

**POM rules**

- Required: coordinates, `packaging` if not `jar`, `name`, `description`, `url`, `licenses`, `developers`, `scm` (with `connection`, `developerConnection`, `url`). The SCM URL need not be public. The version must not end in `-SNAPSHOT`. — [Requirements](https://central.sonatype.org/publish/requirements/)
- `<repositories>` and `<pluginRepositories>` are discouraged, not forbidden. — [Requirements](https://central.sonatype.org/publish/requirements/)
- Every dependency needs version information, or the bundle is rejected. — [SKaiNET PR 532](https://github.com/SKaiNET-developers/SKaiNET-transformers/pull/532) [SEC, Nov 2026]
- SNAPSHOT dependencies are rejected since about October 2025; the poster says support confirmed it as a recent change. — [Sonatype community](https://community.sonatype.com/t/deployment-error-dependencies-to-snapshot-versions-not-allowed/15647) [SEC]
- Version ranges: Maven range syntax such as `[16,17)` was declared acceptable; Ivy syntax such as `16.+` or `latest...` is rejected. — [2014 rule](https://central.sonatype.org/news/20141028_dependency-versions-rule/). This is from October 2014 and the old OSSRH service; not confirmed for the Portal.

### Inferences
- A custom file such as `lib-1.0.0.amd` would most likely be accepted if it is named `<artifactId>-<version>...`, sits in the version directory and has `.asc`, `.md5` and `.sha1`. A file without a signature would most likely fail with `Missing signature for file`. No example with `.amd` was found.
- Put every required POM value and every dependency version directly in each POM, so that nothing depends on a parent.

### Gaps
- No documented requirement that dependencies exist on Central, and no report of such a check was found. This is absence of evidence only.
- Which `developer` sub-elements are mandatory is not stated. An nmcp maintainer says `email` is not required. — [nmcp #82](https://github.com/GradleUp/nmcp/issues/82) [SEC]
- Whether dependencies without a version but managed by an imported BOM pass is undocumented.

## 7. What are the GPG and Sigstore rules?

### Takeaway
Detached ASCII-armored signatures; the public key must be on `keyserver.ubuntu.com`, `keys.openpgp.org` or `pgp.mit.edu`. No list of accepted algorithms is published, but RSA, Ed25519 and ECDSA signatures are all on recent releases. The documentation says to sign with the primary key; recent releases signed with subkeys show that this rule is out of date or not enforced. Sigstore is optional.

### Cited Findings
- Keyservers "supported by Central Servers": `keyserver.ubuntu.com`, `keys.openpgp.org`, `pgp.mit.edu`. — [GPG page](https://central.sonatype.org/publish/requirements/gpg/)
- Signature format: `gpg -ab file` (armored, detached). — [GPG page](https://central.sonatype.org/publish/requirements/gpg/)
- Documentation: "you must use the primary key to sign"; signing subkeys should be deleted or revoked. — [GPG page](https://central.sonatype.org/publish/requirements/gpg/). The page refers to Nexus Repository Manager and uses 2021 examples.
- [OBS] Contradicting that page: signatures on these releases name a fingerprint that is not the primary key returned by keyserver.ubuntu.com: [kotlin-stdlib 2.5.0](https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.5.0/) (Dec 2026), [ktor-io 3.6.2](https://repo1.maven.org/maven2/io/ktor/ktor-io/3.6.2/) (Nov 2026), [byte-buddy 1.18.17-jdk5](https://repo1.maven.org/maven2/net/bytebuddy/byte-buddy/1.18.17-jdk5/) (Nov 2026).
- [OBS] Algorithms read from `.pom.asc` files: RSA 2048 to 4096 (most); Ed25519 on [okhttp 5.5.1](https://repo1.maven.org/maven2/com/squareup/okhttp3/okhttp/5.5.1/) (Oct 2026) and [jetty-server 12.1.16](https://repo1.maven.org/maven2/org/eclipse/jetty/jetty-server/12.1.16/) (Dec 2026); ECDSA on [slf4j-api 2.1.0-alpha1](https://repo1.maven.org/maven2/org/slf4j/slf4j-api/2.1.0-alpha1/) (Sep 2026). All were version 4 signatures.
- [SEC] A key missing from the keyservers fails validation; sending it to `keys.openpgp.org` fixed the next release. — [IDEasy #2868](https://github.com/devonfw/IDEasy/issues/2868)
- [SEC] Some signature failures read "Failed to verify the PGP signature. Please contact support for assistance", with no confirmed cause. — [libxmtp #3925](https://github.com/xmtp/libxmtp/issues/3925)
- Sigstore: `<file>.sigstore.json` files are validated when present; an invalid one gives a warning, and Sonatype plans to turn that into an error; leaving them out does not fail a deployment. — [January 28, 2025 news](https://central.sonatype.org/news/20250128_sigstore_signature_validation_via_portal/)

### Inferences
- Signing with the primary key is the safest choice because it follows the documentation; subkey signing evidently works when the full key is on a keyserver.
- A client can check for the key before uploading by looking up the fingerprint on `keyserver.ubuntu.com` and `keys.openpgp.org`.

### Gaps
- No official list of accepted algorithms, key sizes or hashes.
- Version 6 OpenPGP keys (RFC 9580) and post-quantum keys: nothing found.
- No documented rule on keys that have expired since signing, or on `keys.openpgp.org` keys without a verified email address.
- The observed releases are assumed to have come through the Portal, since OSSRH closed in June 2025; the route of each one was not verified.
- No later news than January 2025 was found on Sigstore becoming mandatory.

## 8. How are snapshots handled?

### Takeaway
Snapshots are supported but do not use the Publisher API. They are uploaded file by file with HTTP PUT to a Maven repository URL, are not validated, can be overwritten, and are deleted after 90 days.

### Cited Findings

| | Releases | Snapshots |
|---|---|---|
| Upload | one bundle, `POST /api/v1/publisher/upload` | `mvn deploy`-style upload to `https://central.sonatype.com/repository/maven-snapshots/` |
| Validation | full | none |
| Changeable | never | yes |
| Kept | permanently | currently 90 days |
| Setup | verified namespace | also "Enable SNAPSHOTs" on the namespace in the UI |
| Read from | Maven Central | the same snapshots URL |

Source for the snapshot column: [Snapshot publishing](https://central.sonatype.org/publish/publish-portal-snapshots/).

- Sending a `-SNAPSHOT` version through the Publisher API gives a "version cannot be a SNAPSHOT" validation error. — [Snapshot FAQ](https://central.sonatype.org/faq/snapshot-releases/)
- To test a release before publishing, use the download endpoints (section 1, rows 8 and 9) as a Maven repository with the same `Authorization: Bearer` header. — [Portal API guide](https://central.sonatype.org/publish/publish-portal-api/)

### Inferences
- A snapshot client must create and upload `maven-metadata.xml` itself, as any Maven deploy client does; the release path must not.

### Gaps
- The snapshots page does not describe status codes, size limits or the error returned when snapshots are not enabled for a namespace.

## 9. What is legacy?

### Takeaway
OSSRH (`oss.sonatype.org`, `s01.oss.sonatype.org`) was shut down on June 30, 2025. The OSSRH Staging API at `https://ossrh-staging-api.central.sonatype.com` is only a compatibility service for old plugins. New clients should use the Publisher API.

### Cited Findings
- OSSRH reached end of life and was shut down on June 30, 2025; all namespaces were moved to the Portal. — [OSSRH sunset](https://central.sonatype.org/pages/ossrh-eol/)
- The Staging API is "a partial reimplementation" of the Nexus 2 staging APIs, meant for a smooth migration; Sonatype hopes plugins "will adopt the Portal API rather than rely on this service". — [OSSRH Staging API page](https://central.sonatype.org/publish/publish-portal-ossrh-staging-api/)
- Sonatype has no official Gradle plugin; its Maven plugin became open source (Apache-2.0) on October 13, 2026. — [Gradle page](https://central.sonatype.org/publish/publish-portal-gradle/), [Maven plugin release notes](https://central.sonatype.org/publish/publish-portal-maven/)

### Inferences
- Older blog posts and parts of Sonatype's own site (the "Coordinates" page still mentions OSSRH tickets, the GPG page still mentions Nexus Repository Manager) describe the old process and should not be used as a contract.

### Gaps
- No end date for the Staging API service was found.

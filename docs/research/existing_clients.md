# Existing Maven Central (Central Portal) clients: implementation lessons

Versions read on 2026-12-16. Each was the newest release on GitHub or Maven Central that day, except where noted.

| Tool | Version read | Released | How it was read |
|---|---|---|---|
| Sonatype central-publishing-maven-plugin ("Sonatype plugin") | 0.12.0 | 2026-10-13 | Sources jar from Maven Central. Class paths below are inside that jar, under `org/sonatype/central/publisher/` |
| JReleaser | 1.27.0 | 2026-10-31 | GitHub tag |
| nmcp | 1.6.2 | 2026-08-31 | GitHub tag |
| vanniktech gradle-maven-publish-plugin ("vanniktech") | 0.37.0 | 2026-06-21 | GitHub tag |
| sbt (built-in "sona" client) | 2.1.3 | 2026-12-14 | GitHub tag |
| Mill | 1.4.1 (2.0.0-M2 exists, not read) | 2026-12-02 | GitHub tag |
| lumidion sonatype-central-client (used by Mill) | 0.6.0 | 2025-06-30 | GitHub tag |
| maven-gpg-plugin | 3.2.8 | 2025-10-31 | GitHub tag |
| sbt-pgp | 2.3.2 | version used by the sbt 2.1.3 build; not checked as latest | GitHub tag |

All claims about code come from reading it. Nothing was built or run, so statements about run-time behaviour are from code reading, not from tests.

## Collection: how do tools bridge per-file publishing to one bundle, who triggers the upload, and how is stale staging handled?

### Takeaway
Nearly every tool uses a local directory in Maven repository layout, then zips it once at the end. Stale files in that directory and stray repository metadata files are the two recurring causes of bad bundles, so wipe the directory at the start and filter what goes into the zip.

### Cited Findings

| Tool | Bridge | Final upload trigger | Stale staging |
|---|---|---|---|
| Sonatype plugin | Installs artifacts into `target/central-staging`, zips to `target/central-publishing/central-bundle.zip` | The last module in the build that runs the goal | First module deletes the working directories |
| JReleaser | Reads staging directories the build tool already filled; copies them to a temp directory; zips | Separate `deploy` command | Not cleaned by the deployer |
| nmcp | Gradle publishes to `build/nmcp/m2`; a zip task merges all projects | A dedicated task that depends on the zip task | A cleanup task runs before each publish |
| vanniktech | Gradle publishes to `build/publishing/mavenCentral`; a shared build service zips all projects | Build service `close()` at the end of the build | Prepare task deletes the directory |
| sbt | `publishSigned` writes to `target/sona-staging`; zipped to `target/sona-bundle/bundle.zip` | Separate commands `sonaUpload` and `sonaRelease` | Bundle file deleted; staging directory not cleared by upload |
| Mill | No staging directory: an in-memory map of path to bytes, written to a zip in `out/publish-central` | The publish command itself | Same-name zip overwritten |

- Sonatype plugin: first-module cleaning is in `getWorkDirectory`, last-module upload is in `doExecute` of `plugin/PublishMojo.java` — [PublishMojo.java in 0.12.0 sources jar](https://repo1.maven.org/maven2/org/sonatype/central/central-publishing-maven-plugin/0.12.0/central-publishing-maven-plugin-0.12.0-sources.jar)
- JReleaser: `createDeploymentBundle` copies staging repositories to a temp directory, skipping hidden files and anything containing `maven-metadata.xml` — [MavenCentralMavenDeployer.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-mavencentral-java-sdk/src/main/java/org/jreleaser/sdk/mavencentral/MavenCentralMavenDeployer.java)
- nmcp: adds a Maven repository named `nmcp` at `build/nmcp/m2`, runs a cleanup task first, and forces the publish tasks to never be "up to date" — [DefaultNmcpExtension.kt](https://github.com/GradleUp/nmcp/blob/v1.6.2/nmcp/src/main/kotlin/nmcp/internal/DefaultNmcpExtension.kt). The forcing was added after the zip task silently produced nothing when subprojects were up to date — [nmcp#216](https://github.com/GradleUp/nmcp/issues/216)
- nmcp: fails if there are no files to publish, and builds a deployment name from common group, artifact and version parts — [nmcpCheckFiles.kt](https://github.com/GradleUp/nmcp/blob/v1.6.2/nmcp-tasks/src/main/kotlin/nmcp/internal/task/nmcpCheckFiles.kt)
- vanniktech: registers each project in a shared service; upload happens in `close()` only if no task failed — [MavenCentralBuildService.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/central/MavenCentralBuildService.kt); the prepare task deletes the local repository from earlier attempts — [PrepareMavenCentralPublishingTask.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/central/PrepareMavenCentralPublishingTask.kt)
- sbt: staging and bundle locations — [Defaults.scala](https://github.com/sbt/sbt/blob/v2.1.3/main/src/main/scala/sbt/Defaults.scala#L287); the bundle zip is deleted and rebuilt with fixed timestamps — [Publishing.scala](https://github.com/sbt/sbt/blob/v2.1.3/main/src/main/scala/sbt/internal/librarymanagement/Publishing.scala)
- sbt: on sbt 2.0.0, `clean` did not delete the staging directories, so a release re-uploaded versions that were already published. Fixed in July 2026 — [sbt#9389](https://github.com/sbt/sbt/issues/9389)
- Mill: builds all contents, signatures and checksums in memory, then writes one zip — [SonatypeHelpers.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/src/mill/javalib/publish/SonatypeHelpers.scala). Earlier (0.12.14) it could upload an empty bundle with no error — [mill#5357](https://github.com/com-lihaoyi/mill/issues/5357)
- Files that must not be in the bundle:
  - `maven-metadata*`: nmcp excludes it because otherwise the bundle is not recognised — [utils.kt](https://github.com/GradleUp/nmcp/blob/v1.6.2/nmcp/src/main/kotlin/nmcp/internal/utils.kt); vanniktech excludes it too — [DeploymentFiles.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/central/DeploymentFiles.kt)
  - `maven-metadata-local.xml`, `_remote.repositories` and `.locks`: the Sonatype plugin 0.12.0 deletes these, with the comment that Central rejects a bundle holding them (`plugin/utils/ProjectUtilsImpl.java`) — [ProjectUtilsImpl.java in 0.12.0 sources jar](https://repo1.maven.org/maven2/org/sonatype/central/central-publishing-maven-plugin/0.12.0/central-publishing-maven-plugin-0.12.0-sources.jar)
- The portal wants Maven repository layout, accepts zip or tar.gz, and allows up to 1 GB — [publish-portal-upload](https://central.sonatype.org/publish/publish-portal-upload/)

### Inferences
- A repository abstraction that publishes one file at a time fits a "staging directory" publisher well: each call copies into `<staging>/<group path>/<artifact>/<version>/`. One explicit "finish" step after the last file does checks, checksums, zip and upload.
- Do not hide the upload in a shutdown or close hook. vanniktech does this and users see "Failed to stop service 'maven-central-build-service'" for what is really a missing credential or a timeout ([gradle-maven-publish-plugin#1116](https://github.com/vanniktech/gradle-maven-publish-plugin/issues/1116), [gradle-maven-publish-plugin#1341](https://github.com/vanniktech/gradle-maven-publish-plugin/issues/1341)).
- Build the zip from a list of allowed files, not by excluding known bad names. Deny lists broke when Maven 3.10 changed a file name (see the bugs section).
- Fail on an empty bundle.

### Gaps
- JReleaser's temp directory copy has no visible deletion in the deployer method. I did not check whether it is removed elsewhere.

## Upload and polling: publishingType, interval, timeouts, retries, error display, and which state they wait for

### Takeaway
Polling every 5 seconds is the common choice, and waiting for `VALIDATED` (or `PUBLISHING`) is now the common default because `PUBLISHED` can take a long time. Automatic retry of the upload POST is common but can create duplicate deployments; only status polling is clearly safe to retry.

### Cited Findings

| Tool | publishingType default | Waits for by default | Poll interval | Overall limit |
|---|---|---|---|---|
| Sonatype plugin | `USER_MANAGED` (`autoPublish=false`) | `VALIDATED` | 5 s (also the minimum) | 1800 s (also the minimum) |
| JReleaser | Not sent, so the API default `USER_MANAGED` applies; it then calls publish itself | `VALIDATED`, then `PUBLISHED` | 20 s | 100 retries, about 33 min per phase |
| nmcp | `AUTOMATIC` | `VALIDATED`, `PUBLISHING` or `PUBLISHED` | 5 s | 10 min validation; 0 (no wait) for publishing |
| vanniktech | `USER_MANAGED` (`mavenCentralAutomaticPublishing=false`) | Nothing unless automatic publishing is on; then `VALIDATED` | 5 s | 15 min |
| sbt | By command: `sonaUpload` = `USER_MANAGED`, `sonaRelease` = `AUTOMATIC` | `VALIDATED` or `PUBLISHED` to match | 5, 10, 15, then 30 s | None |
| Mill | `AUTOMATIC` | Nothing: upload only | n/a | n/a |

Sources for the table:
- Sonatype plugin: `plugin/Constants.java`, `plugin/PublishMojo.java` and `plugin/watcher/DeploymentPublishedWatcherImpl.java` — [0.12.0 sources jar](https://repo1.maven.org/maven2/org/sonatype/central/central-publishing-maven-plugin/0.12.0/central-publishing-maven-plugin-0.12.0-sources.jar)
- JReleaser: delay 20 and retries 100 — [MavenCentralMavenDeployerValidator.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/core/jreleaser-model-impl/src/main/java/org/jreleaser/model/internal/validation/deploy/maven/MavenCentralMavenDeployerValidator.java); `upload` request has no publishingType — [MavenCentralAPI.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-mavencentral-java-sdk/src/main/java/org/jreleaser/sdk/mavencentral/api/MavenCentralAPI.java); wait states — [MavenCentral.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-mavencentral-java-sdk/src/main/java/org/jreleaser/sdk/mavencentral/MavenCentral.java). The documented API default is `USER_MANAGED` — [publish-portal-api](https://central.sonatype.org/publish/publish-portal-api/)
- nmcp — [nmcpPublishWithPublisherApi.kt](https://github.com/GradleUp/nmcp/blob/v1.6.2/nmcp-tasks/src/main/kotlin/nmcp/internal/task/nmcpPublishWithPublisherApi.kt), [portal.kt](https://github.com/GradleUp/nmcp/blob/v1.6.2/nmcp-tasks/src/main/kotlin/nmcp/internal/task/portal.kt), [CentralPortalOptions.kt](https://github.com/GradleUp/nmcp/blob/v1.6.2/nmcp/src/main/kotlin/nmcp/CentralPortalOptions.kt)
- vanniktech defaults — [Properties.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/Properties.kt); end-of-build logic — [MavenCentralBuildService.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/central/MavenCentralBuildService.kt)
- sbt — [Sona.scala](https://github.com/sbt/sbt/blob/v2.1.3/main-actions/src/main/scala/sbt/internal/sona/Sona.scala), [Publishing.scala](https://github.com/sbt/sbt/blob/v2.1.3/main/src/main/scala/sbt/internal/librarymanagement/Publishing.scala)
- Mill: `publishBundle` uploads and then logs "Successfully published" with no status call — [SonatypeHelpers.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/src/mill/javalib/publish/SonatypeHelpers.scala); default `shouldRelease = true` — [SonatypeCentralPublishModule.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/src/mill/javalib/SonatypeCentralPublishModule.scala)

HTTP timeouts:

| Tool | Connect | Read / request |
|---|---|---|
| Sonatype plugin | None set in its code | None set in its code ([PublisherHttpClient.java in sources jar](https://repo1.maven.org/maven2/org/sonatype/central/central-publishing-maven-plugin/0.12.0/central-publishing-maven-plugin-0.12.0-sources.jar)) |
| JReleaser | 20 s | 60 s ([Validator.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/core/jreleaser-model-impl/src/main/java/org/jreleaser/model/internal/validation/common/Validator.java#L207)) |
| nmcp | 30 s | 60 s read, 30 s write ([okhttp.kt](https://github.com/GradleUp/nmcp/blob/v1.6.2/nmcp-tasks/src/main/kotlin/nmcp/transport/okhttp.kt)) |
| vanniktech | 60 s | 60 s read and write ([Properties.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/Properties.kt)) |
| sbt | Not set separately | 2 min; 10 min for upload ([Sona.scala](https://github.com/sbt/sbt/blob/v2.1.3/main-actions/src/main/scala/sbt/internal/sona/Sona.scala), [Defaults.scala](https://github.com/sbt/sbt/blob/v2.1.3/main/src/main/scala/sbt/Defaults.scala#L287)) |
| Mill | 5 s | 60 s ([SonatypeCentralPublishModule.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/src/mill/javalib/SonatypeCentralPublishModule.scala)) |

Retry policy:

| Tool | Upload | Status |
|---|---|---|
| Sonatype plugin | None | None: one failed status call ends the build |
| vanniktech | None | None: any non-2xx throws |
| nmcp | 3 tries, any error except 404, waits 1 s then 2 s | Same |
| JReleaser | HTTP client retries 5xx, 429 and I/O errors, up to 5 tries | Same, plus the poll loop retries everything except 401 |
| sbt | Any error, 3 tries in total, 5 s apart | Any error, 6 tries in total, 5 s apart |
| Mill | Library retries 5xx; Mill retries "Read end dead" up to 5 times | n/a |

- Sonatype plugin: `client/PublisherClientImpl.java`, `client/httpclient/*` — [0.12.0 sources jar](https://repo1.maven.org/maven2/org/sonatype/central/central-publishing-maven-plugin/0.12.0/central-publishing-maven-plugin-0.12.0-sources.jar); vanniktech — [SonatypeCentralPortal.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/central-portal/src/main/kotlin/com/vanniktech/maven/publish/portal/SonatypeCentralPortal.kt)
- nmcp retries 401 on purpose because Central sometimes returns it for valid tokens — [transport.kt](https://github.com/GradleUp/nmcp/blob/v1.6.2/nmcp-tasks/src/main/kotlin/nmcp/transport/transport.kt#L182)
- JReleaser: 5xx and 429 are turned into a retryable error, 401 is not retried by the poll loop — [MavenCentral.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-mavencentral-java-sdk/src/main/java/org/jreleaser/sdk/mavencentral/MavenCentral.java). The client builder sets no retryer — [ClientUtils.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-java-sdk-commons/src/main/java/org/jreleaser/sdk/commons/ClientUtils.java#L101); it uses Feign 13.17 — [gradle.properties](https://github.com/jreleaser/jreleaser/blob/v1.27.0/gradle.properties#L65), whose default retryer is active ([BaseBuilder.java](https://github.com/OpenFeign/feign/blob/13.17/core/src/main/java/feign/BaseBuilder.java#L54)) with 5 attempts ([DefaultRetryer.java](https://github.com/OpenFeign/feign/blob/13.17/core/src/main/java/feign/DefaultRetryer.java#L29)) and I/O errors marked retryable ([FeignException.java](https://github.com/OpenFeign/feign/blob/13.17/core/src/main/java/feign/FeignException.java#L302))
- sbt: `retryF(maxAttempt = 2)` runs the request three times as written, while the total wait allows for only two upload timeouts — [Sona.scala](https://github.com/sbt/sbt/blob/v2.1.3/main-actions/src/main/scala/sbt/internal/sona/Sona.scala)
- lumidion 0.6.0 has an argument-order mistake: the recursive `withRetry` call passes the doubled interval as `awaitTimeout` and never passes the running total. As read, a lasting 5xx is retried with no end, about every 100 ms — [SyncSonatypeClient.scala](https://github.com/lumidion/sonatype-central-client/blob/v0.6.0/modules/requests/src/main/scala/com/lumidion/sonatype/central/client/requests/SyncSonatypeClient.scala#L59). Mill 1.4.1 uses this version — [Deps.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/mill-build/src/millbuild/Deps.scala#L244)

Error display:
- The status response `errors` field is a JSON object: package URL (or `common`) to a list of messages. sbt documents an example and falls back to printing the raw JSON if the shape changes — [PackageDeploymentValidationError.scala](https://github.com/sbt/sbt/blob/v2.1.3/main-actions/src/main/scala/sbt/internal/sona/PackageDeploymentValidationError.scala)
- The Sonatype plugin prints each key with a bulleted list, and also prints a `warnings` list and repo1 links for published packages (`DeploymentPublishedWatcherImpl.java`) — [0.12.0 sources jar](https://repo1.maven.org/maven2/org/sonatype/central/central-publishing-maven-plugin/0.12.0/central-publishing-maven-plugin-0.12.0-sources.jar)
- vanniktech prints `Publication <key>:` with bullets — [SonatypeCentralPortal.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/central-portal/src/main/kotlin/com/vanniktech/maven/publish/portal/SonatypeCentralPortal.kt); nmcp prints the raw JSON — [portal.kt](https://github.com/GradleUp/nmcp/blob/v1.6.2/nmcp-tasks/src/main/kotlin/nmcp/internal/task/portal.kt); JReleaser prints `<key> <message>` lines — [MavenCentralMavenDeployer.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-mavencentral-java-sdk/src/main/java/org/jreleaser/sdk/mavencentral/MavenCentralMavenDeployer.java)

Auth header:
- Central recommends `Authorization: Bearer base64(user:token)` and says `UserToken` may be dropped — [publish-portal-api](https://central.sonatype.org/publish/publish-portal-api/). The Sonatype plugin itself still sends `UserToken` — [PublisherConstants.java in sources jar](https://repo1.maven.org/maven2/org/sonatype/central/central-publishing-maven-plugin/0.12.0/central-publishing-maven-plugin-0.12.0-sources.jar)

### Inferences
- Good defaults for a small client: upload as `USER_MANAGED`, poll to `VALIDATED`, then call publish yourself and treat `PUBLISHING` as success, with an option to wait for `PUBLISHED`. This is JReleaser's pattern. It keeps the one irreversible step separate and allows resuming by id.
- Only retry status calls (429, 5xx, I/O errors, and 401/404 a limited number of times). Do not blindly retry the upload: if the response was lost, the bundle may already be there. Tell the user to check the portal instead.
- Give the upload its own long timeout. 60 s is too short when Central is slow (see [gradle-maven-publish-plugin#1341](https://github.com/vanniktech/gradle-maven-publish-plugin/issues/1341)).
- Print the deployment id right after upload, before polling. vanniktech only added this in 0.37.0 ([CHANGELOG.md](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/CHANGELOG.md)).
- Word progress as "status check", not "attempt". JReleaser's "Attempt 27 of 101" made users think it was failing ([jreleaser#2125](https://github.com/jreleaser/jreleaser/issues/2125)).

### Gaps
- None of the code read looks at a `Retry-After` header explicitly, and I found no Sonatype statement on rate limits for the publisher API.

## Failure handling: polling timeout, failed validation, reruns, existing versions

### Takeaway
Only JReleaser (always) and the Sonatype plugin (optional) ask Central whether a version already exists. Most tools just fail and leave the deployment in the portal; resuming by deployment id exists only in JReleaser and nmcp.

### Cited Findings

| Case | Sonatype plugin | JReleaser | nmcp | vanniktech | sbt |
|---|---|---|---|---|---|
| Poll timeout | Fails with the deployment id | Validation: fails. Publishing: warns and continues | Fails; message has the id and advice | Fails; message has the last state | Never times out |
| Validation failed | Fails, prints errors | Same | Same | Same | Same |
| Drops failed deployment | No | No | No | Only through a manual task | No |
| Resume by id | No | `stage=PUBLISH` + `deploymentId` | `nmcpPublishDeployment` task | No | No |
| Checks existing version | Optional, skips them | Always, fails before upload | No | No | No |

- Sonatype plugin: `ignorePublishedComponents` calls `GET /api/v1/publisher/published?namespace=&name=&version=` per component and leaves published ones out — [PublishMojo.java and ComponentPublishedCheckerImpl.java](https://repo1.maven.org/maven2/org/sonatype/central/central-publishing-maven-plugin/0.12.0/central-publishing-maven-plugin-0.12.0-sources.jar)
  - Bug: with that option on, `skipPublishing` on submodules is ignored — [central-publishing-maven-plugin#17](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin/issues/17). The cause is visible in `processRelease`: it returns before checking the skip flag.
- JReleaser: checks every POM with the same endpoint before upload and fails if any is already published — [MavenCentralMavenDeployer.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-mavencentral-java-sdk/src/main/java/org/jreleaser/sdk/mavencentral/MavenCentralMavenDeployer.java). On publish timeout it warns that the remote operation may still succeed — [Messages.properties](https://github.com/jreleaser/jreleaser/blob/v1.27.0/api/jreleaser-resource-bundle/src/main/resources/org/jreleaser/bundle/Messages.properties#L888); added after a request for this — [jreleaser#1826](https://github.com/jreleaser/jreleaser/issues/1826)
- JReleaser: stages `UPLOAD`, `PUBLISH`, `FULL`; `PUBLISH` needs a deployment id and checks the state is `VALIDATED` — [MavenCentralMavenDeployer.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-mavencentral-java-sdk/src/main/java/org/jreleaser/sdk/mavencentral/MavenCentralMavenDeployer.java), [MavenCentralMavenDeployerValidator.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/core/jreleaser-model-impl/src/main/java/org/jreleaser/model/internal/validation/deploy/maven/MavenCentralMavenDeployerValidator.java)
- nmcp: `nmcpPublishDeployment` publishes an uploaded deployment by id (since 1.5.0) — [nmcpPublishDeployment.kt](https://github.com/GradleUp/nmcp/blob/v1.6.2/nmcp-tasks/src/main/kotlin/nmcp/internal/task/nmcpPublishDeployment.kt), [CHANGELOG.md](https://github.com/GradleUp/nmcp/blob/v1.6.2/CHANGELOG.md)
- vanniktech: has a drop task that takes `--deployment-id` — [DropMavenCentralDeploymentTask.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/central/DropMavenCentralDeploymentTask.kt). The automatic drop runs only when a build task failed, and uses an id that is set during upload at the end of the build — [MavenCentralBuildService.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/central/MavenCentralBuildService.kt)
- Central reports a duplicate as a validation error: "Component with package url: '…' already exists" — [PackageDeploymentValidationError.scala](https://github.com/sbt/sbt/blob/v2.1.3/main-actions/src/main/scala/sbt/internal/sona/PackageDeploymentValidationError.scala)
- Users want "already published" to be a separate, machine-readable failure so CI can be rerun safely — [gradle-maven-publish-plugin#1466](https://github.com/vanniktech/gradle-maven-publish-plugin/issues/1466)
- `DELETE /api/v1/publisher/deployment/<id>` can drop a `VALIDATED` or `FAILED` deployment. Sonatype advises keeping failed ones if you need support — [publish-portal-api](https://central.sonatype.org/publish/publish-portal-api/)
- sbt puts 8 random characters in the deployment name, so reruns can be told apart in the portal — [Defaults.scala](https://github.com/sbt/sbt/blob/v2.1.3/main/src/main/scala/sbt/Defaults.scala#L287)

### Inferences
- vanniktech's automatic drop looks like it does nothing for uploads in the same build: if a task failed, no upload happened and the id is null; if validation fails in `close()`, the drop step is never reached.
- Recommended flow: (1) check `/published` for the version before building anything; (2) upload; (3) save the deployment id to a file in the build output; (4) on timeout, exit with a distinct message that names the id and how to resume or drop it.
- `/published` only covers published versions. It does not show a pending or validated deployment of the same version, so a rerun after a timeout needs the saved id.

### Gaps
- I did not find what Central does if two deployments with the same version are both `VALIDATED` and one is then published.

## Credentials: where tokens and keys are read from, and whether they are checked before the release

### Takeaway
Environment variables plus a user-level config file is the norm. Tools check early that credentials exist; none of them has a step whose purpose is to test that the token works.

### Cited Findings

| Tool | Token source | Early check |
|---|---|---|
| Sonatype plugin | `settings.xml` server, id `central` by default, decrypted by Maven | Reads it during the deploy goal |
| JReleaser | Config, then `jreleaser.*` system properties, then `JRELEASER_*` environment variables | Config validation before any work |
| nmcp | Build script properties | When the task graph is ready, before compiling |
| vanniktech | Gradle properties `mavenCentralUsername` / `mavenCentralPassword` (or `ORG_GRADLE_PROJECT_*`) | In the prepare task, before files are published |
| sbt | sbt credentials for host `central.sonatype.com`, or `SONATYPE_USERNAME` / `SONATYPE_PASSWORD` | After the bundle is built |
| Mill | `MILL_SONATYPE_USERNAME` / `MILL_SONATYPE_PASSWORD`, or command arguments | Task fails if not set |

- Sources: [PublishMojo.java](https://repo1.maven.org/maven2/org/sonatype/central/central-publishing-maven-plugin/0.12.0/central-publishing-maven-plugin-0.12.0-sources.jar), [MavenDeployersValidator.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/core/jreleaser-model-impl/src/main/java/org/jreleaser/model/internal/validation/deploy/maven/MavenDeployersValidator.java), [utils.kt](https://github.com/GradleUp/nmcp/blob/v1.6.2/nmcp/src/main/kotlin/nmcp/internal/utils.kt), [PrepareMavenCentralPublishingTask.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/central/PrepareMavenCentralPublishingTask.kt), [MavenPublishBaseExtension.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/MavenPublishBaseExtension.kt), [SysProp.scala](https://github.com/sbt/sbt/blob/v2.1.3/main/src/main/scala/sbt/internal/SysProp.scala#L264), [Publishing.scala](https://github.com/sbt/sbt/blob/v2.1.3/main/src/main/scala/sbt/internal/librarymanagement/Publishing.scala), [SonatypeHelpers.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/src/mill/javalib/publish/SonatypeHelpers.scala), [SonatypeCentralPublishModule.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/src/mill/javalib/SonatypeCentralPublishModule.scala)
- nmcp's early check came from a request to validate credentials, and also whether the namespace is allowed. Only the presence check was done — [nmcp#103](https://github.com/GradleUp/nmcp/issues/103)
- vanniktech's old error for missing credentials was "Cannot query the value of this property because it has no value available", which confused many users — [gradle-maven-publish-plugin#1116](https://github.com/vanniktech/gradle-maven-publish-plugin/issues/1116). Improved in 0.36.0 — [CHANGELOG.md](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/CHANGELOG.md)

Signing key sources:

| Tool | Key | Passphrase |
|---|---|---|
| Mill | `MILL_PGP_SECRET_BASE64` | `MILL_PGP_PASSPHRASE` ([PublishModule.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/src/mill/javalib/internal/PublishModule.scala)) |
| vanniktech | `signingInMemoryKey`, `signingInMemoryKeyId`, or an old `secring.gpg` | `signingInMemoryKeyPassword` ([MavenPublishBaseExtension.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/MavenPublishBaseExtension.kt)) |
| maven-gpg-plugin | gpg keyring; or with the Bouncy Castle signer `MAVEN_GPG_KEY` and `MAVEN_GPG_KEY_FINGERPRINT` | `MAVEN_GPG_PASSPHRASE` ([AbstractGpgMojo.java](https://github.com/apache/maven-gpg-plugin/blob/maven-gpg-plugin-3.2.8/src/main/java/org/apache/maven/plugins/gpg/AbstractGpgMojo.java)) |
| sbt-pgp | gpg keyring or its own keyring | `PGP_PASSPHRASE` ([PgpSettings.scala](https://github.com/sbt/sbt-pgp/blob/v2.3.2/sbt-pgp/src/main/scala/com/jsuereth/sbtpgp/PgpSettings.scala)) |
| JReleaser | Memory, file, or gpg command mode | `GPG_PASSPHRASE` key, through the same lookup as above ([PgpSigner.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/core/jreleaser-engine/src/main/java/org/jreleaser/engine/sign/PgpSigner.java)) |

### Inferences
- JReleaser's `/published` check runs before upload with the same auth header, so it also catches a bad token in practice. A new tool can do this on purpose at the start: one `GET /published` call tests both the token and whether the version exists.
- This would not prove that the token may publish to the namespace.

### Gaps
- I did not test whether `/published` rejects a bad token. The clients send auth with it and JReleaser handles 401 from it, but I made no API calls.

## Signing: gpg, Bouncy Castle or Sigstore; exact gpg arguments; up-front check

### Takeaway
For a tool that avoids dependencies, calling `gpg` is the right fit, and maven-gpg-plugin has the most careful argument set to copy. Sigstore is optional on Central and does not replace PGP.

### Cited Findings

Who uses what:

| Tool | Method |
|---|---|
| Sonatype plugin | Does not sign; relies on maven-gpg-plugin |
| nmcp, vanniktech | Gradle signing plugin: built-in Java signer, in-memory key, or `useGpgCmd()` ([Gradle 9.9.4 docs](https://docs.gradle.org/current/userguide/signing_plugin.html)) |
| JReleaser | gpg command or Bouncy Castle ([PgpSigner.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/core/jreleaser-engine/src/main/java/org/jreleaser/engine/sign/PgpSigner.java)) |
| sbt | sbt-pgp: gpg command (two variants) or Bouncy Castle ([PgpSigner.scala](https://github.com/sbt/sbt-pgp/blob/v2.3.2/sbt-pgp/src/main/scala/com/jsuereth/sbtpgp/PgpSigner.scala)) |
| Mill | Bouncy Castle by default, gpg with `--useGpgCli` ([SonatypeCentralPublishModule.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/src/mill/javalib/SonatypeCentralPublishModule.scala)) |

Exact gpg arguments for a detached signature:

| Tool | Arguments |
|---|---|
| maven-gpg-plugin 3.2.8, passphrase given | `--batch --pinentry-mode loopback --passphrase-fd 0 [--local-user KEY] --armor --detach-sign [--batch --no-tty] --output X.asc X` |
| maven-gpg-plugin 3.2.8, no passphrase, non-interactive | `[--local-user KEY] --armor --detach-sign --batch --no-tty --pinentry-mode error --output X.asc X` |
| maven-gpg-plugin 3.2.8, interactive with agent | `[--local-user KEY] --armor --detach-sign --output X.asc X` |
| JReleaser 1.27.0 | `[--homedir D] [--local-user KEY] --armor --detach-sign --batch --no-tty [--pinentry-mode loopback --passphrase-fd 0] --output X.asc X` |
| Mill 1.4.1 (gpg mode) | `--local-user KEY [--passphrase P] --no-tty --pinentry-mode loopback --batch --yes --armor --detach-sign --output X.asc X` |
| sbt-pgp 2.3.2 | `[--batch --yes --pinentry-mode loopback --passphrase P] --detach-sign --armor [--use-agent] [--default-key KEY] --output X.asc X` |

- Sources: [GpgSigner.java](https://github.com/apache/maven-gpg-plugin/blob/maven-gpg-plugin-3.2.8/src/main/java/org/apache/maven/plugins/gpg/GpgSigner.java), [GpgCommandSigner.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-signing-java-sdk/src/main/java/org/jreleaser/sdk/signing/GpgCommandSigner.java), [PublishModule.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/src/mill/javalib/internal/PublishModule.scala), [PgpSigner.scala](https://github.com/sbt/sbt-pgp/blob/v2.3.2/sbt-pgp/src/main/scala/com/jsuereth/sbtpgp/PgpSigner.scala)
- maven-gpg-plugin runs a gpg version check first and only adds `--pinentry-mode` for 2.1 or later — [GpgSigner.java](https://github.com/apache/maven-gpg-plugin/blob/maven-gpg-plugin-3.2.8/src/main/java/org/apache/maven/plugins/gpg/GpgSigner.java)
- maven-gpg-plugin and JReleaser send the passphrase on standard input. Mill and sbt-pgp put it on the command line. GnuPG calls `--passphrase` on a multi-user system "of very questionable security" — [GPG-Esoteric-Options.html](https://www.gnupg.org/documentation/manuals/gnupg/GPG-Esoteric-Options.html)
- `--passphrase-fd` reads only the first line, needs `--batch` since 2.0, and needs `--pinentry-mode loopback` since 2.1 — [GPG-Esoteric-Options.html](https://www.gnupg.org/documentation/manuals/gnupg/GPG-Esoteric-Options.html)
- `--pinentry-mode error` makes gpg fail with "No Pinentry" instead of prompting — [GPG-Esoteric-Options.html](https://www.gnupg.org/documentation/manuals/gnupg/GPG-Esoteric-Options.html)
- `--batch` never asks; gpg may still read standard input, so connect it to an empty source. `--no-tty` stops all terminal output — [GPG-Configuration-Options.html](https://www.gnupg.org/documentation/manuals/gnupg/GPG-Configuration-Options.html)
- Key choice: `--local-user` overrides `--default-key`. If `--default-key` names a key that does not exist, gpg carries on silently — [GPG-Configuration-Options.html](https://www.gnupg.org/documentation/manuals/gnupg/GPG-Configuration-Options.html)
- sbt-pgp runs one signature at a time under a lock, to work around an issue with parallel signing — [PgpSigner.scala](https://github.com/sbt/sbt-pgp/blob/v2.3.2/sbt-pgp/src/main/scala/com/jsuereth/sbtpgp/PgpSigner.scala)

Up-front checks in existing tools:
- JReleaser (Bouncy Castle mode only) checks the key's expiry date and looks for the public key on keys.openpgp.org, keyserver.ubuntu.com and pgp.mit.edu. It skips these checks in gpg command mode — [AbstractMavenDeployer.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-java-sdk-commons/src/main/java/org/jreleaser/sdk/commons/AbstractMavenDeployer.java)
- JReleaser verifies signatures after creating them when `verify` is on — [PgpSigner.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/core/jreleaser-engine/src/main/java/org/jreleaser/engine/sign/PgpSigner.java)
- The Bouncy Castle signer in maven-gpg-plugin checks for a missing key, an expired key, and an encrypted key with no passphrase — [BcSigner.java](https://github.com/apache/maven-gpg-plugin/blob/maven-gpg-plugin-3.2.8/src/main/java/org/apache/maven/plugins/gpg/BcSigner.java)
- Mill reads the key id before building the bundle ("If this fails do not publish anything") — [SonatypeCentralPublishModule.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/src/mill/javalib/SonatypeCentralPublishModule.scala). It also checks that the key has private material — [PgpSignerWorker.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/pgp-worker/src/mill/javalib/pgp/worker/PgpSignerWorker.scala)
- An expired key shows up in gpg only as "signing failed: No secret key" — [mill#5188](https://github.com/com-lihaoyi/mill/issues/5188)
- `gpg --list-secret-keys` marks unusable keys with `#` and smartcard keys with `>` — [Operational-GPG-Commands.html](https://www.gnupg.org/documentation/manuals/gnupg/Operational-GPG-Commands.html). GnuPG's `--dry-run` is "not completely implemented" — [GPG-Esoteric-Options.html](https://www.gnupg.org/documentation/manuals/gnupg/GPG-Esoteric-Options.html)

Sigstore:
- Central validates Sigstore signatures if present but does not require them — [20250128_sigstore_signature_validation_via_portal](https://central.sonatype.org/news/20250128_sigstore_signature_validation_via_portal/). Every deployed file still needs a PGP `.asc` — [requirements](https://central.sonatype.org/publish/requirements/)

### Inferences
Suggested arguments for Latte (gpg 2.1 or later), taken from maven-gpg-plugin:

| Mode | Arguments |
|---|---|
| CI, passphrase in an environment variable | `gpg --batch --yes --no-tty --pinentry-mode loopback --passphrase-fd 0 --local-user KEY --armor --detach-sign --output X.asc X`, passphrase on standard input |
| CI, no passphrase | `gpg --batch --yes --no-tty --pinentry-mode error --local-user KEY --armor --detach-sign --output X.asc X` |
| Interactive, agent | `gpg --yes --local-user KEY --armor --detach-sign --output X.asc X` |

- Up-front check: sign a small temp file with the exact arguments the release will use, then run `gpg --verify temp.asc temp`. This finds a missing gpg program, missing key, expired key and wrong passphrase in one step. It also fills the agent's passphrase cache for interactive users. No tool I read does this in gpg mode.
- Always pass `--local-user`, never `--default-key`, so a wrong key id fails.

Trade-offs:

| Option | For | Against |
|---|---|---|
| gpg command | No Java dependency; agent, pinentry and smartcards work; key never enters the Java process | gpg must be installed; CI must import the key; errors are unclear; one process per file |
| Bouncy Castle | Key from an environment variable; no gpg install; precise errors | A large dependency to keep updated; the tool handles the private key; smartcards and agent need extra work |
| Sigstore | No long-lived key | Does not satisfy Central's PGP rule; adds dependencies |

### Gaps
- No gpg command was run, so the suggested argument sets are untested. Test on Windows too.

## Checksums, and how javadoc and sources jars are produced

### Takeaway
Publish `.md5` and `.sha1` for each real file and nothing for `.asc` files. Extra checksums now have a cost, because Central counts files per month. Placeholder javadoc and sources jars are officially allowed.

### Cited Findings

| Tool | Checksums by default | For `.asc` files |
|---|---|---|
| Sonatype plugin | md5, sha1, sha256, sha512 (`all`; or `required`, `none`) | None |
| JReleaser | md5, sha1, sha256, sha512 | None, and removes existing ones |
| nmcp | md5, sha1, sha512 (removes sha256) | None |
| vanniktech | md5, sha1 | None |
| sbt | md5, sha1 listed in its publisher; I did not trace every setting | None |
| Mill | md5, sha1 | None |

- Sources: [ProjectUtilsImpl.java](https://repo1.maven.org/maven2/org/sonatype/central/central-publishing-maven-plugin/0.12.0/central-publishing-maven-plugin-0.12.0-sources.jar), [AbstractMavenDeployer.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-java-sdk-commons/src/main/java/org/jreleaser/sdk/commons/AbstractMavenDeployer.java), [utils.kt](https://github.com/GradleUp/nmcp/blob/v1.6.2/nmcp/src/main/kotlin/nmcp/internal/utils.kt), [Properties.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/Properties.kt), [DeploymentFiles.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/central/DeploymentFiles.kt), [GenericPublisher.scala](https://github.com/sbt/sbt/blob/v2.1.3/main/src/main/scala/sbt/internal/librarymanagement/GenericPublisher.scala), [SonatypeHelpers.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/src/mill/javalib/publish/SonatypeHelpers.scala)
- nmcp dropped sha512 in 1.6.0 and restored it in 1.6.1 because Gradle uses it to validate cache contents — [CHANGELOG.md](https://github.com/GradleUp/nmcp/blob/v1.6.2/CHANGELOG.md). vanniktech says the opposite, that sha256 and sha512 are never read by Gradle or Central — [CHANGELOG.md](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/CHANGELOG.md). These two claims conflict and I did not settle them
- Central requires md5 and sha1, makes sha256 and sha512 optional, and needs no checksums for `.asc` — [requirements](https://central.sonatype.org/publish/requirements/)
- Central now has monthly limits per organization on file count, release size and release count. After a 30-day grace period, new releases over the limit are refused. Exact numbers are only in the Usage Center; the page gives 90th-percentile values of 1,167 files, 78 MB and 7 releases per month as reference points — [maven-central-publishing-limits](https://central.sonatype.org/publish/maven-central-publishing-limits/)
- Sonatype names `.asc` checksum files as a cause of high file counts — [reducing-publishing-usage](https://central.sonatype.org/publish/reducing-publishing-usage/)

Javadoc and sources jars:
- Rule: `-sources.jar` and `-javadoc.jar` are required for every packaging except `pom`. Content is not checked; placeholder jars pass, and Central suggests putting a README in them — [requirements](https://central.sonatype.org/publish/requirements/)
- vanniktech: options None, Empty, Javadoc and Dokka. "Empty" is a jar with no content — [JavadocJar.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/tasks/JavadocJar.kt). An empty javadoc jar became the default for manual configuration in 0.36.0 — [CHANGELOG.md](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/CHANGELOG.md)
- JReleaser: does not create them. It checks before upload that jar, sources and javadoc files exist, and only requires sources and javadoc when the jar has at least one `.class` file — [AbstractMavenDeployer.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-java-sdk-commons/src/main/java/org/jreleaser/sdk/commons/AbstractMavenDeployer.java)
- JReleaser also runs an external POM checker against Central's rules before signing — [AbstractMavenDeployer.java](https://github.com/jreleaser/jreleaser/blob/v1.27.0/sdks/jreleaser-java-sdk-commons/src/main/java/org/jreleaser/sdk/commons/AbstractMavenDeployer.java)
- Mill: can leave out sources or docs jars with flags, and does not create placeholders in the code I read — [SonatypeCentralPublishModule.scala](https://github.com/com-lihaoyi/mill/blob/1.4.1/libs/javalib/src/mill/javalib/SonatypeCentralPublishModule.scala)

### Inferences
- With md5 and sha1 only, one Java module is 16 files: pom, jar, sources and javadoc, each with `.asc`, `.md5` and `.sha1`. With all four checksums it is 24.
- `MessageDigest` covers all of these, so no dependency is needed.
- Check the POM's required fields locally before upload. Central only reports them after upload.

### Gaps
- I did not find the exact numeric publishing limits. Second-hand figures exist online but were not confirmed.

## Known bugs and user complaints

### Takeaway
The most repeated problems are timeouts while the upload really succeeded, random 401s during polling, stray metadata files rejected with a misleading message, and green builds whose deployment later failed.

### Cited Findings

| Problem | Evidence |
|---|---|
| Timeout though the upload worked. March 2026: 60 s client timeout, deployment visible in the portal as `VALIDATED` | [gradle-maven-publish-plugin#1341](https://github.com/vanniktech/gradle-maven-publish-plugin/issues/1341) |
| Stuck in `PUBLISHING`: "timed out after 900s. Last known state: PUBLISHING" | [gradle-maven-publish-plugin#1116](https://github.com/vanniktech/gradle-maven-publish-plugin/issues/1116) |
| Backlog on Central's side: on 2026-02-09 many deployments stuck in publishing behind one large job | [status.maven.org](https://status.maven.org/incidents/yl91bbtmmgld) |
| 15 min wait for `PUBLISHED` too short and blocked later CI jobs; default changed to `VALIDATED` | [gradle-maven-publish-plugin#1206](https://github.com/vanniktech/gradle-maven-publish-plugin/issues/1206) |
| Publishing took about 30 min; Sonatype says `PUBLISHING` equals "released" in the old system | [jreleaser#2011](https://github.com/jreleaser/jreleaser/issues/2011) |
| Large project takes over 10 min just to validate | [nmcp#115](https://github.com/GradleUp/nmcp/issues/115) |
| Random 401 during polling with a valid token (nmcp, about 5 min in) | [nmcp#86](https://github.com/GradleUp/nmcp/issues/86) |
| Same random 401 in JReleaser | [jreleaser#1757](https://github.com/jreleaser/jreleaser/issues/1757) |
| 404 right after upload, while the deployment was `VALIDATED` in the portal; still open | [jreleaser#1907](https://github.com/jreleaser/jreleaser/issues/1907) |
| "Bundle has content that does NOT have a .pom file", caused by `maven-metadata-local.xml` from Maven 3.10 | [central-publishing-maven-plugin#1](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin/issues/1) |
| Same message caused by `maven-metadata.xml` | [opensearch-build-libraries#944](https://github.com/opensearch-project/opensearch-build-libraries/issues/944) |
| Same message, cause not confirmed in the issue | [sendmock#219](https://github.com/shibbirweb/sendmock/issues/219) |
| Build green, but the version was missing from Central; validation had failed later. Fix: make CI wait until Central serves the jars | [async-test-lib#949](https://github.com/PIsberg/async-test-lib/issues/949) |
| Validation errors not shown in the build (before 0.35.0) | [gradle-maven-publish-plugin#1094](https://github.com/vanniktech/gradle-maven-publish-plugin/issues/1094) |
| Windows: zip entry names use `\`. Central accepts them, but bundles differ by platform; still open | [central-publishing-maven-plugin#13](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin/issues/13) |
| Upload over the size limit: "File size exceeds the limit of 2147483648 bytes" (documented limit is 1 GB) | [gradle-maven-publish-plugin#1143](https://github.com/vanniktech/gradle-maven-publish-plugin/issues/1143) |
| Expired key renewed on the key server but not in the CI secret | [jreleaser#1991](https://github.com/jreleaser/jreleaser/issues/1991) |
| No proxy support in the Sonatype plugin | [central-publishing-maven-plugin#9](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin/issues/9) |
| No upload progress shown | [nmcp#249](https://github.com/GradleUp/nmcp/issues/249) |
| Simple 5 s polling could overload Central during an outage; back off on errors | [nmcp#93](https://github.com/GradleUp/nmcp/issues/93) |

- The Windows bug comes from `new ZipEntry(fileRelativePath.toString())` in `client/httpclient/utils/PublisherBundle.java` — [0.12.0 sources jar](https://repo1.maven.org/maven2/org/sonatype/central/central-publishing-maven-plugin/0.12.0/central-publishing-maven-plugin-0.12.0-sources.jar). vanniktech ([MavenCentralBuildService.kt](https://github.com/vanniktech/gradle-maven-publish-plugin/blob/0.37.0/plugin/src/main/kotlin/com/vanniktech/maven/publish/central/MavenCentralBuildService.kt)) also builds names from a relative file path, so may be affected.

### Inferences
Checklist for a new client:
1. Use `/` in zip entry names on every platform.
2. Allow only known file types in the bundle, each inside a version directory that holds a `.pom`.
3. Map "does NOT have a .pom file" to a hint about stray files.
4. Tolerate a few 401 and 404 answers during polling, but fail at once on 401 from the first call.
5. Back off when status calls fail.
6. Never report "published" after only an upload.

### Gaps
- I found no confirmed report of HTTP 429 from the publisher API. JReleaser and nmcp handle it in code, but that is not evidence that it happens.
- No issue search was completed for sbt's and Mill's newest versions beyond the issues cited, because GitHub's anonymous API limit was reached.
- A Kotlin Slack thread about publishing problems could not be read (the site returned HTTP 429).
- Commands blocked by sandboxing: none. Other failed requests: `github.com/sonatype/central-publishing-maven-plugin` does not exist (the public repository is `sonatype-nexus-community/central-publishing-maven-plugin`), and GitHub's anonymous API rate limit was hit near the end.

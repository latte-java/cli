# Latte publishing to Maven Central

`release-git` publishes to Maven the same way it publishes to Latte: tag, then publish. If publishing fails, the user deletes the tag and releases again.

```groovy
publishWorkflow {
  latte()
  mavenCentral()
  maven(url: "https://nexus.example.com/releases", username: ENV["NEXUS_USER"], password: ENV["NEXUS_PASSWORD"])
}
```

```mermaid
flowchart LR
  A["verifyPublishReadiness (exists)"] --> B["Tag (exists)"]
  B --> C["Publish each file to every process (exists)"]
  C --> D["Main JAR arrives: the Maven process publishes everything (new)"]
```

`release-git` doesn't change.

## Changes

### 1. `MavenProcess`, and a new `MavenCentralProcess` that extends it

| Method | `maven(url: ...)` | `mavenCentral()` |
|---|---|---|
| `verifyPublishReadiness` | Checks below | Same, plus the Central checks |
| `publish`, when the main JAR arrives | `PUT` each file with its `.md5` and `.sha1`, then the updated `maven-metadata.xml` | Steps below |
| `publish`, for any other file | Nothing | Nothing |

**Files**

- Publish the main JAR, source JAR, JavaDoc JAR and POM. They all exist before the main JAR arrives.
- Rename `-src.jar` to `-sources.jar`.
- For `maven(...)`, the source and JavaDoc JARs are optional.

**Readiness checks, before the tag**

1. If there is no root `pom.xml`, print that Maven is skipped. `publish` then does nothing.
2. The POM's group, artifact ID and version match the project.
3. The only publications are the main JAR and the standard test JAR. One POM describes one artifact ID.
4. The username and password are set.
5. Central only:
   - The POM has a [name, description, URL, license, developer and SCM](https://central.sonatype.org/publish/requirements/).
   - The source and JavaDoc JARs exist.
   - `GET /published` says the version is new.
   - A test signature works.

`publish` throws if readiness has not run. Without this, a `maven(...)` inside `workflow { publish { } }` would upload every downloaded dependency.

**Central's `publish`**

1. Copy the four files to `build/maven-central/`.
2. Write `.asc`, `.md5` and `.sha1` for all four files.
3. Zip them in Maven's folder layout.
4. `POST /upload?publishingType=AUTOMATIC` and print the deployment ID. Never retry this call, because it could create a second deployment.
5. `POST /status?id=...` every 5 seconds, for up to 30 minutes. Keep polling after a network error, 401, 404, 429 or 5xx.
   - `PUBLISHING` or `PUBLISHED`: success.
   - `FAILED`: print Central's errors and fail.
   - Timeout: print the deployment ID and fail.

The base URL is `https://central.sonatype.com/api/v1/publisher` ([API guide](https://central.sonatype.org/publish/publish-portal-api/), [endpoint list](https://central.sonatype.com/api-doc)).

### 2. Central credentials and signing

| Value | Environment variable | `~/.config/latte/config.properties` |
|---|---|---|
| Portal token username | `LATTE_MAVEN_CENTRAL_USERNAME` | `latte.mavenCentral.username` |
| Portal token password | `LATTE_MAVEN_CENTRAL_PASSWORD` | `latte.mavenCentral.password` |
| GPG passphrase, optional | `LATTE_GPG_PASSPHRASE` | Not supported |

Signing runs `gpg` with the user's default key:

```bash
gpg --yes --armor --detach-sign --output FILE.asc FILE
```

If the passphrase is set, add `--batch --pinentry-mode loopback --passphrase-fd 0` and send it on standard input.

### 3. `pom` plugin fixes

| Problem | Fix |
|---|---|
| [`update()`](../plugins/pom/src/main/groovy/org/lattejava/plugin/dep/maven/POMPlugin.groovy#L44) fails if `pom.xml` doesn't exist | Create it |
| `modelVersion` is never written | Write `4.0.0` |
| Unknown dependency groups become invalid Maven scopes, such as `compile-processors` in `web` | Map `compile-processors` to `provided` and `test-compile-processors` to `test`. Fail on others |
| `groovy.xml.DOMBuilder` is not in the CLI's libraries | Add `groovy-xml` as a dependency. Confirm the failure with a real run first |

The user runs `pom.update()` and commits `pom.xml` before releasing.

### 4. `java` plugin fixes

| Problem | Fix |
|---|---|
| Nothing builds a JavaDoc JAR | Add a method that writes `build/jars/{name}-{version}-javadoc.jar` |
| [`document()`](../plugins/java/src/main/groovy/org/lattejava/plugin/java/JavaPlugin.groovy#L182) passes a package named `null` when there is a `module-info.java` | Skip files with no package |

## Failures after the tag

| Failure | Result | Fix |
|---|---|---|
| Another repository, before Central has the release | Central was never contacted | Delete the tag, release again |
| Another repository, after Central has the release | The version is permanent on Central | Release a new version |
| Central returns `FAILED` | Nothing is on Central | Delete the tag, release again |
| Central upload loses its connection, or polling times out | Central may still publish it | Check the [Portal](https://central.sonatype.com). If it was published, the release is done. If it failed, delete the tag and release again |

Some Maven repositories don't allow a file to be replaced. There, the user must remove the version before releasing again.

## Order of work

1. Fix and release the `pom` and `java` plugins.
2. Add both Maven processes to the CLI. Test them against a local HTTP server, then release the CLI.
3. Release one library to Central as the real test. It must have no dependencies that exist only in the Latte repository, because Maven users could not download them.

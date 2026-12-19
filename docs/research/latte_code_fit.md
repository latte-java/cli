# How Latte's publish code works today, and how the Central Portal API could fit

Conventions used here:
- Read on 2026-12-16 at commit `6a5408e` of `/Users/bpontarelli/dev/latte-java/cli`. Paths are relative to that directory unless they start with `../` (sibling project).
- Short names: `DDS` = `src/main/java/org/lattejava/dep/DefaultDependencyService.java`; `PW` = `src/main/java/org/lattejava/dep/workflow/PublishWorkflow.java`; `process/` = `src/main/java/org/lattejava/dep/workflow/process/`; `parser/` = `src/main/java/org/lattejava/cli/parser/groovy/`; `RGP` = `plugins/release-git/src/main/groovy/org/lattejava/plugin/release/ReleaseGitPlugin.groovy`; `POMPlugin` = `plugins/pom/src/main/groovy/org/lattejava/plugin/dep/maven/POMPlugin.groovy`; `JavaPlugin` = `plugins/java/src/main/groovy/org/lattejava/plugin/java/JavaPlugin.groovy`.
- "Cited Findings" = read in code or seen in an experiment. "Inferences" = reasoning, not run.
- Facts about Central itself come from the assignment brief or are marked "not verified here". No web research was done.
- Experiments E1-E5 are listed at the end, with real output. No command was blocked by the sandbox.

## What happens in release.release(), end to end?

### Takeaway
Every file goes to every process, one file at a time, always tagged `ItemSource.LATTE`, and the tag is already pushed. A process never sees a POM, a javadoc jar, a signature, or an "end" signal. `publishNegative` has a bug: it writes a marker for the main file, not the source file, and it uploads that marker to remote repositories.

### Cited Findings
**Sequence** — `RGP:33-46`

| # | Step | Lines | Effect |
|---|---|---|---|
| 1 | `publishWorkflow` must exist | RGP:34-36 | fails |
| 2 | `git pull`, not "ahead", working copy clean | RGP:118-148 | fails on any dirty file (144-147) |
| 3 | `git fetch -t`, tag must not exist | RGP:105-116 | fails if the tag exists |
| 4 | no integration dependencies / plugins | RGP:77-103 | fails |
| 5 | `verifyPublishReadiness(project)` per process, stops at first not-ready | RGP:66-75 | fails |
| 6 | `git tag -a` then `git push --tags` | RGP:56-64, `Git.groovy:77-87` | **remote change** (pushes all local tags) |
| 7 | for each publication: `project.dependencyService.publish(publication, project.publishWorkflow)` | RGP:48-54 | **remote change** |

**Items per publication, in order** — `DDS:73-102` and `DDS:341-353`; confirmed by E1

| Order | Item name (publication `lib`, 1.0.0, jar) | Source |
|---|---|---|
| 1 | `lib-1.0.0.jar.amd.sha256` | LATTE |
| 2 | `lib-1.0.0.jar.amd` | LATTE |
| 3 | `lib-1.0.0.jar.sha256` | LATTE |
| 4 | `lib-1.0.0.jar` | LATTE |
| 5 | `lib-1.0.0-src.jar.sha256` | LATTE |
| 6 | `lib-1.0.0-src.jar` | LATTE |
| 5' | if there is no source file: `lib-1.0.0.jar.neg` (0 bytes) instead of 5 and 6 | LATTE |

- Loop nesting is publication -> item -> process. `PW:48-58` sends one item to all processes before the next item. So two processes always advance together.
- Publication order comes from a `HashMap` (`src/main/java/org/lattejava/cli/domain/Publications.java:21,44-48`). For `standard()` the order was `[test, main]` in E1: the test jar is published before the main jar.
- Only file readability is checked first, per publication, not for the whole project (`DDS:74-80`). A missing file in publication 2 is found after publication 1 is uploaded.

**What each process does with an item**

| Process | `publish` | `verifyPublishReadiness` | Uses `ItemSource`? |
|---|---|---|---|
| `LatteProcess` | presigned URL + PUT per file, returns null (`process/LatteProcess.java:75-101`) | token and group permission (`:109-122`) | no |
| `S3Process` | signed PUT per file (`process/S3Process.java:96-110`) | default READY (`process/Process.java:59-61`) - credentials are not checked | no |
| `CacheProcess` | copies, replaces existing (`process/CacheProcess.java:96-152`) | default READY | yes: integration version first, then LATTE -> latteDir, MAVEN -> mavenDir (`:99-107`) |
| `URLProcess` | always throws (`process/URLProcess.java:139-141`) | default READY | no |
| `MavenProcess` | inherits the throw; only overrides checksums and `toString` (`process/MavenProcess.java:21-35`) | default READY | no |

- So today `publishWorkflow { latte(); maven() }` passes readiness, pushes the tag, uploads the first checksum file to Latte, then throws `ProcessFailureException: The [url] process doesn't allow publishing.` (E1 shows the first process received one file before the throw).

**publishNegative**
- At `DDS:97`, `item` was last assigned at `DDS:90`, the main file. The source item is only created inside the `if` at `DDS:94`. So the marker is `<main file>.neg`. E1: `lib-1.0.0.tar.gz.neg`, expected something like `lib-1.0.0-src.tar.gz.neg`.
- The fetch side builds it correctly with the source file name (`src/main/java/org/lattejava/dep/workflow/Workflow.java:184-188`).
- `PW:79-86` sends the marker to all processes, including remote ones, and swallows only `ProcessFailureException`.
- The Latte server only checks group prefix and path segments, not file type (`../app/src/main/java/org/lattejava/app/service/validation/PublishValidator.java:21-43`), so a `.neg` upload would be accepted.

### Inferences
- A Maven process that uploads whatever it is given would put `.amd`, `.sha256`, `.neg` and `-src.jar` files into a Maven repository.
- The negative marker on the main file is harmless in the cache, because the main file is checked before its marker (`process/CacheProcess.java:164-174`). The missing source is not remembered, so it is looked up again.

### Gaps
- Whether the live Latte bucket blocks overwrites by bucket policy was not checked. The presign code adds no "only if absent" condition (`../app/src/main/java/org/lattejava/app/s3/S3HttpClient.java:121-124`).

## Can a Process know the publication, its type, or the last file?

### Takeaway
No. It receives strings and a path. A portal upload needs project directory, publications, the POM, the javadoc jar, and a clear start, finish and failure signal. None reaches `publish()`.

### Cited Findings
- `Process.publish` gets only a `FetchResult(Path file, ItemSource source, ResolvableItem item)` (`process/Process.java:48`, `process/FetchResult.java:11`).
- `ResolvableItem` has group, project, name, version, item, alternativeItems. It has no type and no publication reference (`src/main/java/org/lattejava/dep/domain/ResolvableItem.java:16-26`).
- `Publication` has artifact, file, metaData, sourceFile (`src/main/java/org/lattejava/dep/domain/Publication.java:18-24`). It has no javadoc file, no POM, and not the group name (`main`/`test`). `allPublications()` drops the group name (`Publications.java:44-48`).
- `verifyPublishReadiness(Project)` is the only call that gives a process the `Project`, and so `directory`, `publications`, `dependencies`, `plugins` (`process/Process.java:59`; `src/main/java/org/lattejava/cli/domain/Project.java:33-66`).
- The DSL delegate that builds processes has only `output` and the list; no project (`parser/WorkflowDelegate.java:109-117`). `ProjectDelegate` does have the project when it creates that delegate (`parser/ProjectDelegate.java:114-120`).
- `PublishReadiness` has two states, ready and not ready (`process/PublishReadiness.java:16-30`). There is no "ready but will skip".

### Inferences

| Needed | Derivable today? | Problem |
|---|---|---|
| File kind (main / source / metadata / checksum) | by suffix only | `lib-1.0.0-src.jar` is ambiguous if a publication name or type contains the same text; version and name both can contain `-` |
| Publication type | strip `name-version.` from `item` | works for the main file, guesswork for others |
| Last file | no | source is optional, number of publications unknown |
| Failure elsewhere, so drop the upload | no | nothing calls the process again |
| POM location | no | needs `project.directory` |

- A process could store the `Project` during `verifyPublishReadiness`. That turns a check into a hidden setup step, and `dependency.integrate()` never calls it.

### Gaps
- None.

## Who else uses PublishWorkflow and MavenProcess, and what breaks if MavenProcess.publish stops throwing?

### Takeaway
There are two separate lists: `workflow { publish {} }` (fetch caching and integration builds) and `publishWorkflow {}` (release). They share the same `maven(...)` DSL method and class. If `publish()` simply stops throwing, a `maven(...)` placed in `workflow { publish {} }` would re-upload every downloaded dependency and every integration build.

### Cited Findings

| Caller | Which list | Items |
|---|---|---|
| `release.release()` | `project.publishWorkflow` (RGP:52) | LATTE, release version |
| `dependency.integrate()` | `project.workflow.publishWorkflow` (`plugins/dependency/src/main/groovy/org/lattejava/plugin/dep/DependencyPlugin.groovy:181-194`) | LATTE, version `x.y.z-{integration}` |
| every successful download | `workflow.publishWorkflow` (`process/URLProcess.java:113-115`, `process/S3Process.java:161-170`) | LATTE or MAVEN, third-party files |
| missing source | same (`Workflow.java:187`) | `.neg` |
| plugin loading | same, through `project.workflow`; the list must not be empty (`src/main/java/org/lattejava/cli/plugin/DefaultPluginLoader.java:59-60,76-78`) | LATTE |

- `fetch`, `publish` and `publishWorkflow` all use the same `ProcessDelegate`, so `maven()` means the same in all three (`parser/WorkflowDelegate.java:41-56`, `parser/ProjectDelegate.java:114-120`).
- `maven()` with no URL means `https://repo1.maven.org/maven2` (`parser/WorkflowDelegate.java:153-160`), a download address.
- `workflow.standard()` puts `MavenProcess` in fetch only; its publish list has only `CacheProcess` (`parser/WorkflowDelegate.java:95-101`). So normal projects are not affected.
- E1: with a recording process in the fetch workflow's publish list, downloading `org.dep:thing:2.0.0` sent `thing-2.0.0.jar.sha1` and `thing-2.0.0.jar` to it, tagged MAVEN. With the real `MavenProcess` there, the download itself fails today.
- E1: an integration publish sends names such as `lib-1.0.0-{integration}.jar`.
- No `project.latte` found under `/Users/bpontarelli/dev/latte-java` uses `maven(...)`, `s3(...)` or a custom `workflow { publish {} }`, apart from parser test files (`src/test/java/org/lattejava/cli/parser/groovy/*.latte`, where the publish blocks use cache/s3, not `maven(...)`).
- `CacheProcess` results are used as the local path; a null from all processes falls back to the temp file (`process/URLProcess.java:115-116`).

### Inferences
- `ItemSource.MAVEN` inside `publish()` today means "a file that came from a Maven repository", not "a file to send to a Maven repository". Reusing it for the second meaning mixes the two.
- Guards needed if the same class is kept: reject integration versions; refuse to publish unless started by a release.
- A separate DSL method and class for Central avoids the shared-name problem. `fetch()` would return null, as `LatteProcess` does (`process/LatteProcess.java:70-72`).

### Gaps
- None.

## How do publications map to Maven coordinates, and what collides?

### Takeaway
Only one publication maps cleanly: `name == project`, type `jar`. The test jar, custom names and other types need a rule, and the two possible rules both conflict with something. Today all real projects use only `standard()`, so a strict first version is possible.

### Cited Findings
**Latte side**
- Path is `{group}/{project}/{version}/{name}-{version}.{type}` (`process/LatteProcess.java:65-67`; `src/main/java/org/lattejava/dep/domain/Artifact.java:171-173,331-333`). Source is `-src.{type}`, Maven style is `-sources.{type}` (`Artifact.java:156-158,261-263`).
- `standard()` adds `project`/`project` in group `main` and `project`/`project-test` in group `test`, both type `jar`, both with the same metadata (`parser/PublicationsDelegate.java:59-70`).
- `publication(...)` needs name, type, file; source is optional; the name can be anything (`parser/PublicationsDelegate.java:97-115`). `noDependencies` gives that publication an empty `Dependencies` (`:108-111`).
- `Publications.add` does not reject duplicates (`Publications.java:30-39`).
- The documentation shows `tar.gz` publications with the same name as the jar (`../website/content/cli/docs/publications.md:22-31`).

**Fetch side (Maven -> Latte)**
- artifactId -> project; name = artifactId, or `artifactId-classifier` (`src/main/java/org/lattejava/dep/maven/MavenDependency.java:66-68`; `src/main/java/org/lattejava/dep/maven/MavenTools.java:188`).
- The POM is always looked up by project, never by name (`Workflow.java:225-239`; `Artifact.java:246-248`).
- Classifier files are not actually found by that mapping. Maven's name is `id-version-classifier.ext` (`MavenDependency.java:70-72`), but the lookup uses `project-version.ext` first (classifier dropped, `Artifact.java:216-218,327-329`) and then `name-version.ext`. E5: for `tc` classifier `linux-x86_64`, tried `tc-2.0.0.Final.jar`, then `tc-linux-x86_64-2.0.0.jar`; the real name is `tc-2.0.0.Final-linux-x86_64.jar`.

**Actual usage**
- Every sibling project with publications uses only `standard()`; none uses `publication(...)` or `noDependencies` (searched all `project.latte` files to depth 4, for example `../http/project.latte:64-66`, `../web/project.latte:36-38`, `../jwt/project.latte:32-34`).
- The only root `pom.xml` in the workspace is `../java-http/pom.xml`, a Savant project, not Latte. No Latte project loads the pom plugin.
- `release-git`'s own test uses project `release-git-test` with publication `release-git-main` (`plugins/release-git/src/test/groovy/org/lattejava/plugin/release/ReleaseGitPluginTest.groovy:276-291`), so a name that does not start with the project name is an accepted case.

### Inferences
**Two possible reverse mappings**

| Rule | `lib` jar | `lib-test` jar | Problem |
|---|---|---|---|
| A. name -> classifier of artifactId = project | `lib/1.0.0/lib-1.0.0.jar` | `lib/1.0.0/lib-1.0.0-test.jar` | matches the fetch naming (`artifactId-classifier`), one POM is enough; but the fetch lookup above cannot find it again, and a name without the `project-` prefix has no classifier |
| B. name -> its own artifactId | same | `lib-test/1.0.0/lib-test-1.0.0.jar` | needs a second POM with another artifactId; the owner's rule is one root POM; Latte would look for it under project `lib-test`, not `lib` |
| C. skip everything but the main jar | same | not published | no information lost for Central users, but Latte and Central then differ |

**Collisions and gaps**

| Case | What goes wrong |
|---|---|
| `lib-sources` or `lib-javadoc` publication, rule A | becomes the reserved source or javadoc file name |
| same name, two types (`jar`, `tar.gz`) | fine as one component with two files; both `-src.jar` and `-src.tar.gz` need renaming; which one is "main"? |
| only a `tar.gz`, no jar | packaging in the POM must not be `jar` |
| same name and type in `main` and `test` groups | second silently overwrites the first on Latte; a duplicate entry in a zip |
| project publishes only `foo`, project name is `bar` | no file matches the POM's artifactId, so there is no main jar |
| `noDependencies: true` | the `.amd` has none, but the one root POM lists all project dependencies |
| the test jar | its `.amd` has the main project's exported dependencies only (`ArtifactTools.java:198-202`), so it is already incomplete on the Latte side; a POM cannot express it under rule A |
| version `1.0.0+build` or pre-release | Latte allows semantic version text; Central rules for `+` not verified here |

- Safest first version: publish exactly one component, the publication where `name == project` and `type == jar`. Fail in readiness if there is none. For others, print that they are skipped, or fail, instead of guessing.

### Gaps
- Whether Central would reject a file such as `lib-test-1.0.0.jar` in the `lib/1.0.0` directory was not verified here.

## What does the pom plugin do, and what would Central reject?

### Takeaway
`update()` cannot create a missing `pom.xml`, although its code and its documentation say it does. With the CLI's own libraries it cannot update one either: it fails with `NoClassDefFoundError: groovy/xml/DOMBuilder`. When `groovy-xml` is added, it works, keeps hand-written elements, and the second run is byte-identical.

### Cited Findings

| Question | Answer | Evidence |
|---|---|---|
| Creates a missing file? | **No.** `!Files.isReadable` is true for a missing file, so it fails before the create branch | `POMPlugin:46-48`, unreachable branch `:55-59`; E2: `Maven pom.xml is not readable, writable, or is a directory`, file absent after. Docs claim otherwise: `../website/content/cli/docs/plugin-pom.md:52` |
| Works with the CLI runtime libraries? | **No**, in E2-A | `groovy.xml.*` import at `POMPlugin:23-24`; installed CLI has only `groovy-5.0.5.jar`; the plugin's dependencies are `provided` (`plugins/pom/project.latte:14-17`) and the loader resolves only compile and runtime (`DefaultPluginLoader.java:36-38`) |
| Why do its tests pass? | Not proven. Likely the Groovy home used by tests has `groovy-xml` | `~/.local/share/groovy/5.0.5/lib/groovy-xml-5.0.5.jar` exists |
| Second run identical? | Yes, also the third, for an existing POM and for a bare skeleton | E2-B: `run1==run2 true; run2==run3 true; sizes 779 1687 1687 1687` |
| Keeps hand-written elements? | Yes: name, description (CDATA), url, packaging, developers, scm, properties, build, comments outside the two lists | E2-B |
| What is lost? | everything inside `<licenses>` (including `<comments>`) and every `<dependency>`; the XML declaration; the line break after a comment above the root; the final newline | `POMPlugin:69-77,90`; E2-B |

**Output problems for Central or for Maven users**

| Problem | Evidence |
|---|---|
| Adds no `modelVersion`, `name`, `description`, `url`, `developers`, `scm`, `packaging`. A bare skeleton stays without them | `POMPlugin:102-163`; E2-B skeleton output |
| A dependency group not in the map becomes the Maven scope as-is, for example `<scope>build-tools</scope>`. `web` has an exported `compile-processors` group, so this is a real case | `POMPlugin:110-113`; E2-B; `../web/project.latte:15` |
| `artifactId` uses the Latte *name*, not project, and no `classifier` is written. A classifier dependency becomes a non-existing artifactId (`netty-tcnative-linux-x86_64`) | `POMPlugin:116-117`; E2-B |
| Groups with `export: false` are written (as `test` scope for `test-compile`) | `POMPlugin:108-125` does not look at `group.export`; E2-B |
| Skipped compatibility and semantic version mappings are not expressible; the non-semantic version is written, which is right for Maven | `POMPlugin:119-121` |
| License URL is missing if the license has no `seeAlso` (for example custom licenses) | `POMPlugin:153` |
| Version is the project version, so the POM must be updated and committed before each release | `POMPlugin:160-162`, RGP:144-147 |

### Inferences
- Running `pom.update()` in the `release` target makes the working copy dirty if the POM was stale, and the release then stops at RGP:144-147. This is a good stop, but the message only says "dirty directory". A readiness check that compares group, artifactId, version and dependencies in `pom.xml` with the project gives a better message.
- Dependencies on other Latte projects must also be on Central, or Maven users cannot resolve them. `web` depends on `org.lattejava:http:0.3.0` and `org.lattejava:jwt:0.2.0` (`../web/project.latte:21-22`). So projects must be published to Central from the bottom up.
- "POM exists" is a weak switch. The owner wants the POM in every project for Dependabot, so its presence does not say "publish to Central". And if `maven()` is configured but the POM is missing, a silent skip ends in a Latte release and a pushed tag without Central. If `maven()` is in the DSL, a missing POM should be an error; leaving `maven()` out is the skip.

### Gaps
- Central's exact validation of test-scope dependencies and unknown scopes was not verified here.
- E2 used the plugin class directly with the CLI's library set, not the real plugin loader. The same failure through `latte pom` is inferred from the loader code.

## Which jars exist after a build, and where would a javadoc jar come from?

### Takeaway
A build makes four jars and no javadoc jar. `java.document()` only writes HTML to `build/doc`, and its command fails for any project with a `module-info.java`, which is nearly all sibling projects.

### Cited Findings

| File in `build/jars` | Made by |
|---|---|
| `{name}-{v}.jar` | `JavaPlugin:224` |
| `{name}-{v}-src.jar` | `JavaPlugin:225` |
| `{name}-test-{v}.jar` | `JavaPlugin:226` |
| `{name}-test-{v}-src.jar` | `JavaPlugin:227` |

- `document()` writes to `layout.docDirectory` = `build/doc` (`JavaPlugin:182-208`, `JavaLayout.groovy:22`). Nothing jars it.
- Only `cli` and `jwt` have a `doc` target (`project.latte:54-56`, `../jwt/project.latte:74-76`), and their `release` does not depend on it (`project.latte:109`, `../jwt/project.latte:82`).
- `document()` computes a package per source file with `info.relative.getParent().toString()` (`JavaPlugin:189-192`). For `module-info.java` the parent is null and Groovy turns it into the text `null`. E4, using `version`'s sources and the command shape of `document()`: `error: No source files for package null`, exit 2. Without that argument: exit 0.
- Modules are detected from `module-info.java` (`JavaPlugin:71-74`). It exists in `http`, `jwt`, `json`, `web`, `version`, `database`, `format`, `fusionauth`, `app`.
- The Groovy plugin has its own `document()` for GroovyDoc (`plugins/groovy/src/main/groovy/org/lattejava/plugin/groovy/GroovyPlugin.groovy:203-214`).

### Inferences

| Place for a javadoc jar | Problem |
|---|---|
| `java.jar()` also builds it | slows every build; breaks builds on javadoc errors |
| new `java.docJar()` called in a target | needs a new java plugin version; user must add it to `release` |
| process zips `build/doc` itself | stale or missing docs are not noticed; process depends on plugin layout |
| `Publication.docFile`, default `build/jars/{name}-{v}-javadoc.jar` | explicit; `Publication` needs a new constructor; a Latte release must not fail when the file is absent |

- The main jar is built from compiled classes before the release; the tag is created from HEAD. The clean working copy check and `dependsOn: ["clean", ...]` keep them the same.

### Gaps
- `document()` was not run through Latte. E4 ran `javadoc` by hand with the same arguments, without the module path (the project has no main dependencies).

## What is the failure state today, can a release be rerun, and what order is safest?

### Takeaway
After the tag step, any failure leaves a pushed tag and the release cannot be rerun until the tag is deleted by hand, locally and remotely. Central must be uploaded and validated before the tag. That is not possible with the current loop, because one loop feeds all processes at the same time.

### Cited Findings
- A rerun stops at `checkIfTagIsAvailable` (RGP:113-115). `git fetch -t` (RGP:108) brings the tag back if only the local one was deleted.
- If the push fails, the local tag stays (`Git.groovy:77-86`) and the rerun also stops.
- Nothing is rolled back: there is no catch around `publish()` (RGP:45-54).
- The readiness check was added for this reason: to find a failure before the tag (`docs/superpowers/specs/2026-06-01-publish-readiness-precheck-design.md`, "Problem").
- `cli`'s `release` target does more after `release.release()` (tarball and GitHub release, `project.latte:109-127`), so a late failure also skips those.

### Inferences
**State if Central fails with a simple "add it at the end" design**

| Failure point | Tag | Latte | Central | Rerun same version? |
|---|---|---|---|---|
| upload or validation fails, Central after Latte | pushed | complete | nothing public | blocked by the tag; after deleting it, Latte files are uploaded again (server code shows no block), so checksums may change for people who already downloaded |
| same, Central listed first in the block | pushed | partial or none | nothing public | blocked by the tag |
| Latte fails after Central was published | pushed | partial | permanent | Central will refuse the same version; a new version is needed, or a resume mode |
| process stops while polling | pushed | unknown | unknown; deployment id lost | needs a saved deployment id |
| HTTP PUT repository fails midway | pushed | depends on order | partial and visible | depends on whether the repository allows replacing files |

**Safest order**

```
1  readiness: git, login, Central token, gpg can sign, POM present and matching, files exist
2  build the bundle locally and check it
3  upload as USER_MANAGED, poll until VALIDATED      <- can be dropped
4  create and push the tag                            <- can be deleted
5  publish to Latte, S3, other Maven repositories     <- can be repeated (Latte, S3)
6  POST publish to Central                            <- cannot be undone
failure in 3, 4 or 5: DELETE (drop) the deployment
failure in 6: keep the deployment, print its id, allow a retry of step 6 only
```

- Reason for Central last: it is the only step that can never be repeated. Cost: if step 6 fails, the tag and Latte exist and Central is late, but a retry is one request with no new build.
- Ordinary Maven PUT repositories cannot join step 3. They have only step 5. They should come after Latte if they forbid replacing files.
- Validation success does not guarantee publish success; status must still be checked after step 6. Waiting for PUBLISHED may take long, so the wait needs a time limit that ends with a message, not with a failed release.

### Gaps
- How long a validated deployment is kept, and whether validation checks that the version already exists, must come from the Portal research.

## Where can credentials live, and what does the DSL support?

### Takeaway
There are three existing patterns. The closest match is the `latte login` one: the process reads `config.properties` itself. Putting secrets in the DSL through `global.x` breaks every build on machines that do not have them.

### Cited Findings

| Pattern | Where | Note |
|---|---|---|
| Process reads the global file | `~/.config/latte/config.properties` through `CredentialStore`, keys `latte.auth.accessToken`, `latte.auth.refreshToken` (`src/main/java/org/lattejava/cli/auth/CredentialStore.java:22-23`; `process/LatteProcess.java:55`) | written with `rw-------` (`:86-90,105`), other keys are kept (`:63-71`) |
| DSL `global.name` | same file (`parser/GlobalConfiguration.java:29-48`) | **throws** if missing (`:42-46`) |
| DSL `ENV["X"]`, `SYS["x"]` | `parser/ProjectBuildFile.java:45-47` | null if missing |
| Plugin file | `~/.config/latte/plugins/{group}.{name}.properties` (`src/main/java/org/lattejava/cli/plugin/groovy/BaseGroovyPlugin.java:70-83`; `Project.java:54`) | only for plugins; release-git has none today |

- Processes available in `publishWorkflow`: `cache`, `latte`, `maven`, `mavenCache`, `s3`, `url` (`parser/WorkflowDelegate.java:125-212`). `maven` and `url` accept `url`, `username`, `password` (HTTP Basic) and need both or neither (`process/URLProcess.java:56-59`).
- The website shows `global.repoAccessKey` for S3 (`../website/content/cli/docs/workflows.md`, `s3` section).
- `NetTools` has only GET (`src/main/java/org/lattejava/net/NetTools.java:87-128`). PUT code exists only in `S3Process:211-237` and `PublishAPIClient.java:109-130`. Checksums for MD5, SHA1 and SHA256 exist (`src/main/java/org/lattejava/security/Algorithm.java:8-10`, `Checksum.java:30-40`). There is no signing code or library (`project.latte:13-20`).

### Inferences
- The `project {}` block runs on every `latte` command. So `publishWorkflow { maven(password: global.x) }` fails `latte build` for every contributor without that key. `ENV["X"]` gives null, and with both null the process becomes anonymous and fails late, unless readiness checks it.
- Suggested: the process reads, in order, environment variables (CI), then `config.properties` keys, and only during readiness and publish, never while parsing.
- Signing: calling the `gpg` program uses the user's agent, but it can stop for a passphrase. It must be tested in readiness (sign a small temp file), so no prompt or failure comes after the tag.
- A new DSL name such as `mavenCentral()` is safer than `maven()`. An older CLI fails while parsing because the method is unknown, before anything happens. An older CLI with `maven()` in `publishWorkflow` passes readiness, pushes the tag and then throws (E1, RGP:43-45).

### Gaps
- None.

## Which design options are there, and how does each one break?

### Takeaway
The per-file `publish()` is fine for HTTP PUT repositories, but it cannot drive Central alone: it has no end, no failure signal, no POM, and runs after the tag. Option (d), a small lifecycle with default methods, is the only one that gives the safe order. It must not rely on the shared per-item loop. The single largest risk for all options is an older release-git plugin with a newer CLI.

### Cited Findings (facts all options depend on)
- Plugins run against whatever CLI is installed. The CLI is a `provided` dependency, not resolved at load (`plugins/pom/project.latte:14-17`; `DefaultPluginLoader.java:36-38`). Each project pins its own plugin version; `cli` itself still pins release-git 0.4.0 (`project.latte:38`), templates contain 0.3.0 (`src/main/templates/library/project.latte:27`; `latte init` raises it unless `--no-upgrade` is used, `src/main/java/org/lattejava/cli/runtime/Main.java:98-100`).
- Adding a default method to `Process` has been done before: `verifyPublishReadiness` (`process/Process.java:59`). Cached release-git 0.3.0 does not call it; 0.4.0 and 0.6.0 do (E3).
- New plugin on an old CLI: a call to a missing method is a `MissingMethodException` at the moment of the call, not at load (E1).
- `project.plugins` holds the loaded plugin artifacts with versions (`parser/ProjectBuildFile.java:101-104`), so a process can see the release-git version during `verifyPublishReadiness(project)`.
- `new PublishWorkflow(Process...)` is public (`PW:30-32`), so a one-process workflow can be used to run the existing per-file flow for one process only.
- `FetchResult` is a record; a new component changes its constructor for all callers (`process/FetchResult.java:11`). `DependencyService` has one abstract `publish` (`src/main/java/org/lattejava/dep/DependencyService.java:65`).

### Inferences
**(a) Stateful process: collect in `publish()`, upload in a new `complete()`**

| Aspect | Assessment |
|---|---|
| API | `default void complete(Project)` on `Process`; new call in release-git |
| Breaks: old release-git, new CLI | **worst case.** Files are collected, `complete()` is never called, the release reports success, Central got nothing |
| Breaks: order | runs after the tag and after Latte has its files, because all processes share one loop (`PW:48-58`) |
| Breaks: content | collects `.amd`, `.sha256`, `.neg`; must filter and rename by text; POM and javadoc never arrive |
| Breaks: failure | if Latte throws in the middle, `complete()` is not reached and nothing is told to clean up; nothing uploaded yet, so this one is harmless |
| Breaks: reuse | one instance used twice in a run (a build with two release targets) keeps old files |
| Tests | easy: record items, stub HTTP server as in `LatteProcessTest` |

**(b) Staging directory process plus separate uploader**

| Aspect | Assessment |
|---|---|
| API | little or none: a `CacheProcess`-like class writes `build/central/`; an uploader is called later |
| Breaks: who uploads | a plugin or a second DSL call is needed, against the owner's decision that it belongs in release-git and `publishWorkflow` |
| Breaks: forgotten step | same silent "success" as (a) if the user does not call the uploader |
| Breaks: stale files | old versions remain in the directory unless it is cleared; `clean` is only a convention |
| Breaks: content and order | same as (a) for names, POM, javadoc and the tag |
| Good | files can be looked at and uploaded by hand; a retry without a rebuild is simple; easy to test without a network |
| Use | good as an *internal* part of (d): stage in `build/`, then zip |

**(c) Whole-project publish method**

| Aspect | Assessment |
|---|---|
| API | `default void publishAll(Project, List<Publication>)` on `Process`, default = loop over the per-file method; release-git calls it per process |
| Breaks: order | a single call still mixes upload and final publish; cannot validate before the tag unless it is split, which is (d) |
| Breaks: old release-git | still calls the per-file method; a Central process must throw there, and that is after the tag |
| Breaks: duplicated logic | item creation (`.amd`, checksums) is in `DDS`, so the default method needs that service or the code must move |
| Changes behaviour | Latte finishes completely before S3 starts, instead of together. This is better for failures but is a change |
| Good | process has everything: files, types, POM location; no text parsing; no state |
| Conflict | against the owner's view that per-file is right, but only for Central |

**(d) Two-phase lifecycle: `prepare` -> tag -> per-file `publish` -> `commit`, with `abort`**

| Aspect | Assessment |
|---|---|
| API | three default no-op methods on `Process`, for example `prepare(Project)`, `commit()`, `abort()`; per-file `publish` unchanged for Latte, S3, cache, HTTP PUT |
| Central | `prepare` = read publications from the project, build bundle, sign, upload, wait for VALIDATED; `publish` = do nothing; `commit` = publish; `abort` = drop |
| Breaks: the shared loop | per-file delivery to Central would have to happen *before* the tag, and to Latte *after* it, but `PW:48-58` sends each item to both. So Central must take its files from `Project` in `prepare`, or be run alone first with `new PublishWorkflow(centralProcess)` |
| Breaks: no-op `publish` | an old release-git calls only `publish`, so a no-op gives a **silent success without Central**. `publish` must throw if `prepare` did not run. That is still after the tag. Better: in `verifyPublishReadiness(project)`, report not ready when the release-git version in `project.plugins` is too old. 0.4.0+ calls it before the tag; 0.3.0 does not call it, so there the throw is the only guard |
| Breaks: new release-git, old CLI | `MissingMethodException` at the first `prepare` call. Harmless if `prepare` comes before the tag; a check for the method gives a better message |
| Breaks: state across failures | `abort` can fail too; a killed process never calls it. Write the deployment id to `build/` and print it |
| Breaks: several processes | two `commit`s cannot be atomic; order must be fixed: Latte files first, Central last |
| Breaks: false promise | Latte, S3 and PUT have no real prepare; the name must not suggest that they do |
| Tests | most test cases, but each phase works alone with a stub server; release-git's test can assert call order with a recording process, as `releaseFailsWhenPublishNotReady` does today (`ReleaseGitPluginTest.groovy:146-167`) |

**(e) Explicit POM, javadoc and signature items through the per-file flow with `ItemSource` routing**

| Aspect | Assessment |
|---|---|
| API | new items in `DDS.publish`, tagged MAVEN; new optional file on `Publication`; processes filter by source |
| Breaks: existing processes | `LatteProcess` and `S3Process` ignore the source (`LatteProcess.java:75-101`, `S3Process.java:96-110`), so they would upload `.pom`, `.asc`, `.md5`, `-sources.jar` and the main jar a second time, unless changed |
| Breaks: integration builds | `dependency.integrate()` uses the same `DDS.publish`. With an integration version everything goes to the integration directory whatever the source (`CacheProcess.java:99-100`); signing would run on each local build unless made conditional |
| Breaks: third-party processes | any other `Process` gets unexpected items |
| Breaks: meaning | MAVEN already means "came from Maven" |
| Breaks: Central | still no last-file signal and no pre-tag validation; needs (a) or (d) too |
| Breaks: one POM, several publications | the POM would be sent once per publication |
| Good | old release-git works unchanged for an HTTP PUT Maven repository, because `DDS` is in the CLI |
| Use | reasonable only for plain Maven repositories. Simpler: the Maven process itself ignores `.amd`/`.sha256`/`.neg`, renames `-src` to `-sources`, and adds POM, signatures and checksums |

**Comparison**

| | Validates before tag | Silent success with old plugin | Changes to other processes | Per-file kept | Works for PUT repos |
|---|---|---|---|---|---|
| (a) | no | **yes** | none | yes | not needed |
| (b) | no | yes, if upload step is forgotten | none | yes | no |
| (c) | no | no, if per-file throws | item code moves | partly | yes |
| (d) | **yes** | no, if guarded as above | none | yes, for all but Central | yes |
| (e) | no | not for PUT; Central incomplete | Latte, S3 | yes | **yes** |

**Most defensible combination**
1. (d) for the lifecycle, with the order shown in the failure section.
2. Two processes: one for Central (Portal), one for ordinary Maven repositories (per-file PUT). They share code for names, POM checks, signing and checksums.
3. Put the orchestration (prepare, per-file, commit, abort) in the CLI next to `DDS`, and let release-git pass in the tag step. Then later fixes need only a new CLI. This also limits version mismatch to one method.
4. First version: only the `name == project`, `jar` publication.

Weak points of this combination:
- The owner's per-file model does not carry Central. Central's `publish()` would be an error guard only.
- The release waits for Central validation before the tag; a slow or unavailable Central blocks a Latte-only release. A switch to leave Central out would be needed.
- If `commit` fails, the version exists on Latte but not on Central, and `release()` cannot be rerun. A separate "finish" action or the Portal website is needed.

**Work needed first, for any option**

| Item | Reason |
|---|---|
| pom plugin: missing `groovy-xml`, cannot create the file, unknown scopes, classifier | POM cannot be maintained by Latte today (E2) |
| `java.document()` on modules; a javadoc jar | required jar cannot be built today (E4) |
| `publishNegative` in `DDS:97` | wrong marker, uploaded to remote repositories (E1) |
| fixed publication order | `HashMap` order puts test first (E1) |

### Gaps
- The lifecycle was not prototyped. Statements about (a)-(e) are reasoning from the code, except where an experiment is named.

## Which experiments were run?

### Takeaway
Five isolated experiments, all in `/private/tmp/claude-501/s/554425987543/scratchpad/latte-exp`, with copied sources and jars. `latte` was never run; no file in `~/.cache/latte`, `~/.config/latte` or `~/.m2` was written; no credential file was read.

### Cited Findings
- **E1** (`exp/Trace.java`, CLI compiled from a copy of `src/main/java`): recording processes through `DefaultDependencyService.publish`.
  ```
  group iteration order: [test, main]
  P1 LATTE org.example:lib:lib:1.0.0:lib-1.0.0.jar.amd.sha256 ... then .amd, .jar.sha256, .jar, -src.jar.sha256, -src.jar
  P1 LATTE org.example:lib:lib:1.0.0:lib-1.0.0.tar.gz.neg [0 bytes]
  I LATTE org.example:lib:lib:1.0.0-{integration}:lib-1.0.0-{integration}.jar
  first LATTE ...lib-1.0.0.jar.amd.sha256
  THROWN ...ProcessFailureException: The [url] process doesn't allow publishing.
  capable-maven MAVEN org.dep:thing:thing:2.0.0:thing-2.0.0.jar
  groovy.lang.MissingMethodException: No signature of method: complete for class: Trace$Rec ...
  ```
- **E2** (`exp/Pom.java`, `pom-0.6.0.jar` from `plugins/pom/build/jars`; the plugin source has not changed since it was built).
  - A, the CLI's libraries only: `1 missing pom.xml: RuntimeFailureException: Maven pom.xml is not readable, writable, or is a directory`; `2 first update: java.lang.NoClassDefFoundError: groovy/xml/DOMBuilder`.
  - B, with `groovy-xml-5.0.5.jar`: missing file gives the same failure; `run1==run2 true; run2==run3 true; sizes 779 1687 1687 1687`; `skeleton run1==run2 true`; output contains `<scope>build-tools</scope>` and `<artifactId>netty-tcnative-linux-x86_64</artifactId>`.
- **E3** (strings in cached jars, read only): `release-git 0.3.0 readiness: 0`, `0.4.0 readiness: 3`, `0.6.0 readiness: 3` (count of matches).
- **E4** (`exp/Nul.java` and `javadoc` on a copy of `../version/src/main/java`): package computed for `module-info.java` is `null`; `javadoc ... null org.lattejava.version` -> `error: No source files for package null`, exit 2; without `null` -> 26 warnings, exit 0.
- **E5** (`exp/Cls.java`): `io.netty:tc:tc-linux-x86_64:2.0.0:jar first file tried=tc-2.0.0.Final.jar fallback=tc-linux-x86_64-2.0.0.jar maven name=tc-2.0.0.Final-linux-x86_64.jar`.

### Inferences
- None.

### Gaps
- `ReleaseGitPlugin.release()` was not run, because the assignment forbids a release. The tag and rerun behaviour is read from the code.
- No sandbox failures. Two commands failed for other reasons: no Groovy command could start (its launcher found no Java), and one run of E2-B used a wrong class path because of shell text expansion. Both were replaced by Java programs or a corrected command.

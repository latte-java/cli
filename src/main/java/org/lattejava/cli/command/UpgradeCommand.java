/*
 * Copyright (c) 2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.cli.command;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.lattejava.cli.domain.Project;
import org.lattejava.cli.parser.groovy.GroovySourceTools;
import org.lattejava.cli.parser.groovy.ProjectFileTools;
import org.lattejava.cli.runtime.Main;
import org.lattejava.cli.runtime.RuntimeConfiguration;
import org.lattejava.cli.runtime.RuntimeFailureException;
import org.lattejava.dep.domain.ArtifactID;
import org.lattejava.io.FileTools;
import org.lattejava.io.tar.TarTools;
import org.lattejava.net.RepositoryTools;
import org.lattejava.output.Output;
import org.lattejava.version.Version;

/**
 * Upgrades the Latte runtime, plugins, or dependencies.
 *
 * @author Brian Pontarelli
 */
public class UpgradeCommand implements Command {
  private static final String RELEASES_URL = "https://github.com/latte-java/cli/releases";
  private static final String RELEASE_TAG_PATH = "/releases/tag/";
  private static final HttpClient httpClient = HttpClient.newBuilder()
                                                         .connectTimeout(Duration.ofSeconds(10))
                                                         .followRedirects(HttpClient.Redirect.NORMAL)
                                                         .build();

  /**
   * Copies a download to a file, printing each tenth of the size as it arrives so that a slow download doesn't look
   * like a hang. Nothing is printed when the size is unknown.
   *
   * @param in     The download.
   * @param out    The file.
   * @param size   The size of the download from its Content-Length header, or -1 if it is unknown.
   * @param output The output for the progress.
   * @throws IOException If the download or the write fails.
   */
  static void copyWithProgress(InputStream in, OutputStream out, long size, Output output) throws IOException {
    byte[] buffer = new byte[64 * 1024];
    long copied = 0;
    int printed = 0;
    int read;
    while ((read = in.read(buffer)) != -1) {
      out.write(buffer, 0, read);
      copied += read;
      if (size > 0) {
        int tenths = (int) Math.min(10, copied * 10 / size);
        for (; printed < tenths; printed++) {
          output.info(" " + (printed + 1) * 10 + "%");
        }
      }
    }
  }

  /**
   * Reads the release tag from the URI that the latest-release page redirects to, such as
   * {@code https://github.com/latte-java/cli/releases/tag/0.6.0}.
   *
   * @param uri The URI the request ended at.
   * @return The tag, or null if the URI is not a release tag page.
   */
  static String parseReleaseTag(URI uri) {
    String path = uri.getPath();
    if (path == null) {
      return null;
    }

    int index = path.indexOf(RELEASE_TAG_PATH);
    if (index == -1) {
      return null;
    }

    String tag = path.substring(index + RELEASE_TAG_PATH.length());
    return tag.isEmpty() || tag.contains("/") ? null : tag;
  }

  /**
   * Parses a version string, returning null when it cannot be parsed. Versions come from a hand-edited project.latte
   * and from the repository, so they are not guaranteed to be semantic versions.
   *
   * @param version The version string to parse.
   * @return The parsed Version, or null if the string is not a valid semantic version.
   */
  private static Version parseVersion(String version) {
    try {
      return new Version(version);
    } catch (Exception e) {
      return null;
    }
  }

  /**
   * Decides whether a version resolved from the repository should replace the version currently pinned in the project
   * file, logging the reason when it should not.
   * <p>
   * Only a strictly newer version is an upgrade. The repository never contains integration builds, so a locally built
   * {@code -{integration}} version is routinely newer than anything the repository reports; replacing on mere
   * inequality would silently downgrade it and strip the integration marker. Versions that cannot be parsed cannot be
   * ordered, so they are left alone.
   *
   * @param label          A human-readable noun for log messages (e.g. "Plugin" or "Dependency").
   * @param artifactId     The artifact ID, used for log messages.
   * @param currentVersion The version currently pinned in the project file.
   * @param latestVersion  The latest version reported by the repository.
   * @param output         The output for progress messages.
   * @return True if the latest version is strictly newer and should be written, false otherwise.
   */
  private static boolean shouldUpgrade(String label, String artifactId, String currentVersion, String latestVersion, Output output) {
    Version current = parseVersion(currentVersion);
    Version latest = parseVersion(latestVersion);
    if (current == null || latest == null) {
      output.infoln("%s [%s:%s] version cannot be compared to the repository's latest %s, skipping", label, artifactId, currentVersion, latestVersion);
      return false;
    }

    int comparison = latest.compareTo(current);
    if (comparison > 0) {
      return true;
    }

    if (comparison == 0) {
      output.infoln("%s [%s] already at latest version %s", label, artifactId, currentVersion);
    } else {
      output.infoln("%s [%s] at %s is newer than the repository's latest %s, leaving unchanged", label, artifactId, currentVersion, latestVersion);
    }

    return false;
  }

  /**
   * Upgrades the version segment of every {@code <methodName>(id: "group:project:version")} call in the source to the
   * latest version reported by the repository, editing only the version substring so surrounding text, comments, and
   * trailing closures are preserved. Calls are only rewritten when the repository's latest version is strictly newer,
   * as decided by {@link #shouldUpgrade}.
   *
   * @param content    The project.latte source.
   * @param methodName The call to upgrade (e.g. "loadPlugin" or "dependency").
   * @param label      A human-readable noun for log messages (e.g. "Plugin" or "Dependency").
   * @param noWarnings When true, suppresses the "not found, skipping" lines.
   * @param output     The output for progress messages.
   * @return The (possibly) modified source.
   */
  private static String upgradeArtifactCalls(String content, String methodName, String label, boolean noWarnings, Output output) {
    List<GroovySourceTools.StringLiteral> literals = GroovySourceTools.findMethodCallStringArguments(content, methodName);

    // Process in reverse order so character offsets remain valid after each replacement.
    for (int i = literals.size() - 1; i >= 0; i--) {
      GroovySourceTools.StringLiteral literal = literals.get(i);
      String value = literal.value();
      int lastColon = value.lastIndexOf(':');
      if (lastColon == -1) {
        continue;
      }

      String artifactId = value.substring(0, lastColon);
      String currentVersion = value.substring(lastColon + 1);
      String latestVersion = RepositoryTools.queryLatestVersion(artifactId);
      if (latestVersion == null) {
        if (!noWarnings) {
          output.infoln("%s [%s:%s] not found in repository, skipping", label, artifactId, currentVersion);
        }
        continue;
      }

      if (shouldUpgrade(label, artifactId, currentVersion, latestVersion, output)) {
        output.infoln("Upgrading %s [%s] from %s to %s", label, artifactId, currentVersion, latestVersion);
        String newValue = "\"" + artifactId + ":" + latestVersion + "\"";
        content = content.substring(0, literal.start()) + newValue + content.substring(literal.end());
      }
    }

    return content;
  }

  @Override
  public void run(RuntimeConfiguration configuration, Output output, Project project) {
    if (configuration.args.isEmpty()) {
      printHelp(output);
      return;
    }

    boolean noWarnings = configuration.switches.has("no-warnings");
    String subcommand = configuration.args.getFirst();
    switch (subcommand) {
      case "help" -> printHelp(output);
      case "runtime" -> upgradeRuntime(output);
      case "plugins" -> upgradePlugins(output, project, noWarnings);
      case "dependency" -> upgradeDependency(configuration, output, project);
      case "dependencies" -> upgradeDependencies(output, project, noWarnings);
      case "all" -> {
        upgradeRuntime(output);
        if (project != null) {
          upgradePlugins(output, project, noWarnings);
          upgradeDependencies(output, project, noWarnings);
        }
      }
      default ->
          throw new RuntimeFailureException("Unknown upgrade parameter [" + subcommand + "]. Run 'latte upgrade help' for usage.");
    }
  }

  private void printHelp(Output output) {
    output.infoln("Usage: latte upgrade <parameter>");
    output.infoln("");
    output.infoln("Parameters:");
    output.infoln("");
    output.infoln("   all              Upgrades the runtime, dependencies, and all plugins");
    output.infoln("   runtime          Upgrades only the Latte runtime");
    output.infoln("   plugins          Upgrades all plugins in the project file");
    output.infoln("   dependency       Upgrades a single dependency");
    output.infoln("                    Usage: latte upgrade dependency <artifact-id> [version]");
    output.infoln("   dependencies     Upgrades all project dependencies");
    output.infoln("   help             Displays this help message");
    output.infoln("");
    output.infoln("Switches:");
    output.infoln("");
    output.infoln("   --no-warnings    Suppresses 'not found, skipping' messages for artifacts not in the Latte repository");
    output.infoln("");
  }

  private void upgradeDependencies(Output output, Project project, boolean noWarnings) {
    if (project == null) {
      throw new RuntimeFailureException("The 'dependencies' upgrade requires a project.latte file.");
    }

    Path projectFile = project.directory.resolve("project.latte");
    String content = ProjectFileTools.readProjectFile(projectFile);
    String updated = upgradeArtifactCalls(content, "dependency", "Dependency", noWarnings, output);
    if (!updated.equals(content)) {
      ProjectFileTools.writeProjectFile(projectFile, updated);
    }
  }

  private void upgradeDependency(RuntimeConfiguration configuration, Output output, Project project) {
    if (project == null) {
      throw new RuntimeFailureException("The 'dependency' upgrade requires a project.latte file.");
    }
    if (configuration.args.size() < 2) {
      throw new RuntimeFailureException("Usage: latte upgrade dependency <artifact-id> [version]");
    }

    ArtifactID id;
    try {
      id = new ArtifactID(configuration.args.get(1));
    } catch (Exception e) {
      throw new RuntimeFailureException("Invalid dependency [" + configuration.args.get(1) + "]. Expected format: group:name");
    }
    String artifactId = id.group + ":" + id.project;

    Path projectFile = project.directory.resolve("project.latte");
    String content = ProjectFileTools.readProjectFile(projectFile);

    List<GroovySourceTools.StringLiteral> literals = GroovySourceTools.findMethodCallStringArguments(content, "dependency");
    if (literals.isEmpty()) {
      throw new RuntimeFailureException("No dependencies found in project.latte.");
    }

    GroovySourceTools.StringLiteral match = null;
    String currentVersion = null;
    for (GroovySourceTools.StringLiteral literal : literals) {
      String value = literal.value();
      int lastColon = value.lastIndexOf(':');
      if (lastColon == -1) {
        continue;
      }
      if (value.substring(0, lastColon).equals(artifactId)) {
        match = literal;
        currentVersion = value.substring(lastColon + 1);
        break;
      }
    }

    if (match == null) {
      throw new RuntimeFailureException("Dependency [" + artifactId + "] not found in any dependency group.");
    }

    String version;
    if (configuration.args.size() > 2) {
      // An explicitly requested version is always written, even when it is older than what is pinned.
      version = configuration.args.get(2);
    } else {
      output.infoln("Resolving latest version for [%s]...", artifactId);
      version = RepositoryTools.queryLatestVersion(artifactId);
      if (version == null) {
        throw new RuntimeFailureException("Could not find artifact [" + artifactId + "] in the repository.");
      }
      output.infoln("Resolved to version [%s]", version);

      // Same rule as 'upgrade dependencies' — only ever roll forward when the version was resolved rather than asked
      // for, so an integration build is never silently downgraded to an older release.
      if (!shouldUpgrade("Dependency", artifactId, currentVersion, version, output)) {
        return;
      }
    }

    String newValue = "\"" + artifactId + ":" + version + "\"";
    String updated = content.substring(0, match.start()) + newValue + content.substring(match.end());
    output.infoln("Upgrading [%s] from %s to %s", artifactId, currentVersion, version);
    ProjectFileTools.writeProjectFile(projectFile, updated);
  }

  private void upgradePlugins(Output output, Project project, boolean noWarnings) {
    if (project == null) {
      throw new RuntimeFailureException("The 'plugins' upgrade requires a project.latte file.");
    }

    Path projectFile = project.directory.resolve("project.latte");
    String content = ProjectFileTools.readProjectFile(projectFile);
    String updated = upgradeArtifactCalls(content, "loadPlugin", "Plugin", noWarnings, output);
    if (!updated.equals(content)) {
      ProjectFileTools.writeProjectFile(projectFile, updated);
    }
  }

  private void upgradeRuntime(Output output) {
    String latteHome = System.getProperty("latte.home");
    if (latteHome == null || latteHome.isBlank()) {
      throw new RuntimeFailureException("The 'latte.home' system property is not set. Cannot determine install directory.");
    }

    String currentVersion = Main.class.getPackage().getImplementationVersion();
    output.infoln("Checking for the latest Latte release...");

    // The releases page redirects to the latest tag, so the tag is read from where the request ends up. The GitHub API
    // also has it, but it allows an unauthenticated caller only 60 requests an hour per IP address and answers 403 after
    // that, which fails upgrades from CI runners and other shared addresses.
    HttpRequest request = HttpRequest.newBuilder()
                                     .uri(URI.create(RELEASES_URL + "/latest"))
                                     .method("HEAD", HttpRequest.BodyPublishers.noBody())
                                     .build();

    try {
      HttpResponse<Void> response = httpClient.send(request, BodyHandlers.discarding());
      if (response.statusCode() != 200) {
        throw new RuntimeFailureException("Failed to query the latest Latte release. Status code [" + response.statusCode() + "].");
      }

      String latestVersion = parseReleaseTag(response.uri());
      if (latestVersion == null) {
        throw new RuntimeFailureException("Unable to determine the latest Latte release from [" + response.uri() + "].");
      }

      if (latestVersion.equals(currentVersion)) {
        output.infoln("Latte runtime is already up to date [" + currentVersion + "].");
        return;
      }

      String downloadUrl = RELEASES_URL + "/download/" + latestVersion + "/latte-" + latestVersion + ".tar.gz";

      output.infoln("Upgrading Latte runtime from [" + currentVersion + "] to [" + latestVersion + "]...");

      // Download the tarball
      HttpRequest downloadRequest = HttpRequest.newBuilder()
                                               .uri(URI.create(downloadUrl))
                                               .GET()
                                               .build();

      HttpResponse<InputStream> downloadResponse = httpClient.send(downloadRequest, BodyHandlers.ofInputStream());
      if (downloadResponse.statusCode() != 200) {
        throw new RuntimeFailureException("Failed to download release tarball. Status code [" + downloadResponse.statusCode() + "].");
      }

      Path tempTarball = Files.createTempFile("latte-upgrade-", ".tar.gz");
      Path tempDir = Files.createTempDirectory("latte-upgrade-");

      try {
        long size = downloadResponse.headers().firstValueAsLong("Content-Length").orElse(-1);
        String sizeText = size > 0 ? String.format(" (%.1f MB)", size / 1_000_000.0) : "";
        output.info("Downloading [" + downloadUrl + "]" + sizeText);
        try (InputStream in = downloadResponse.body(); OutputStream out = Files.newOutputStream(tempTarball)) {
          copyWithProgress(in, out, size, output);
        }
        output.infoln("");

        // Extract the tarball
        TarTools.untar(tempTarball, tempDir, false, false);

        // Replace contents of latte.home
        Path homeDir = Path.of(latteHome);
        Path binDir = homeDir.resolve("bin");
        Path libDir = homeDir.resolve("lib");
        Path templatesDir = homeDir.resolve("templates");

        if (Files.exists(binDir)) {
          FileTools.prune(binDir);
        }
        if (Files.exists(libDir)) {
          FileTools.prune(libDir);
        }
        if (Files.exists(templatesDir)) {
          FileTools.prune(templatesDir);
        }

        // Move new directories in — the tarball may contain a top-level directory
        Path extractedRoot = tempDir;
        try (var stream = Files.list(tempDir)) {
          var entries = stream.toList();
          if (entries.size() == 1 && Files.isDirectory(entries.getFirst())) {
            extractedRoot = entries.getFirst();
          }
        }

        Path newBin = extractedRoot.resolve("bin");
        Path newLib = extractedRoot.resolve("lib");
        Path newTemplates = extractedRoot.resolve("templates");

        if (Files.exists(newBin)) {
          Files.move(newBin, binDir);
        }
        if (Files.exists(newLib)) {
          Files.move(newLib, libDir);
        }
        if (Files.exists(newTemplates)) {
          Files.move(newTemplates, templatesDir);
        }

        output.infoln("Successfully upgraded Latte runtime to [" + latestVersion + "].");
      } finally {
        Files.deleteIfExists(tempTarball);
        if (Files.exists(tempDir)) {
          FileTools.prune(tempDir);
        }
      }
    } catch (RuntimeFailureException e) {
      throw e;
    } catch (Exception e) {
      throw new RuntimeFailureException("Failed to upgrade Latte runtime.", e);
    }
  }
}

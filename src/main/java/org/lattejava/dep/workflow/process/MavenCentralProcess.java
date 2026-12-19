/*
 * Copyright (c) 2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.dep.workflow.process;

import module java.base;
import module java.net.http;

import org.lattejava.cli.domain.*;
import org.lattejava.dep.domain.*;
import org.lattejava.dep.maven.*;
import org.lattejava.dep.workflow.*;
import org.lattejava.io.*;
import org.lattejava.io.zip.*;
import org.lattejava.output.*;
import org.lattejava.security.*;
import org.lattejava.util.*;
import org.w3c.dom.*;

/**
 * A publish-only workflow process that publishes releases to Maven Central. Central accepts a single ZIP file per
 * release, so this collects the files in {@code build/maven-central} and then signs, zips and uploads them.
 * <p>
 * The Portal token comes from the environment variables {@code LATTE_MAVEN_CENTRAL_USERNAME} and
 * {@code LATTE_MAVEN_CENTRAL_PASSWORD}, or from the properties {@code latte.mavenCentral.username} and
 * {@code latte.mavenCentral.password} in the global configuration file. Files are signed by {@code gpg} using its
 * default key. The environment variable {@code LATTE_GPG_PASSPHRASE} is only needed if {@code gpg} can't ask for the
 * passphrase.
 *
 * @author Brian Pontarelli
 */
public class MavenCentralProcess extends MavenProcess {
  public static final String DEFAULT_API_URL = "https://central.sonatype.com/api/v1/publisher";

  private static final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  private final MavenCentralAPIClient client;
  private final Path configFile;
  private final Map<String, String> environment;

  public MavenCentralProcess(Output output) {
    this(output, LattePaths.get().configDir().resolve("config.properties"), System.getenv(),
        new MavenCentralAPIClient(output, DEFAULT_API_URL, httpClient, Duration.ofSeconds(5), Duration.ofMinutes(30)));
  }

  MavenCentralProcess(Output output, Path configFile, Map<String, String> environment, MavenCentralAPIClient client) {
    super(output, DEFAULT_API_URL, null, null);
    this.client = client;
    this.configFile = configFile;
    this.environment = environment;
  }

  private static Path stagingDirectory(Project project) {
    return project.directory.resolve("build/maven-central");
  }

  @Override
  public FetchResult fetch(ResolvableItem item, PublishWorkflow publishWorkflow) throws ProcessFailureException {
    return null;
  }

  @Override
  public String toString() {
    return "MavenCentral";
  }

  @Override
  protected String findCredentialsProblem() {
    MavenCentralAPIClient.Credentials credentials = loadCredentials();
    if (isBlank(credentials.username()) || isBlank(credentials.password())) {
      return "The Maven Central Portal token is not set. Set the environment variables [LATTE_MAVEN_CENTRAL_USERNAME] and [LATTE_MAVEN_CENTRAL_PASSWORD], " +
          "or the properties [latte.mavenCentral.username] and [latte.mavenCentral.password] in the file [" + configFile + "].";
    }

    return null;
  }

  @Override
  protected String validatePOM(Project project, Element pom) {
    String problem = super.validatePOM(project, pom);
    if (problem != null) {
      return problem;
    }

    List<String> missing = findMissingPOMElements(pom);
    if (!missing.isEmpty()) {
      return "Maven Central requires elements that are missing from the [pom.xml] file. Add these elements and commit the file: " + missing;
    }

    Path sourceJAR = mainPublication(project).sourceFile;
    if (sourceJAR == null || !Files.isRegularFile(sourceJAR)) {
      return "Maven Central requires a source JAR, but the file [" + sourceJAR + "] doesn't exist.";
    }

    Path javaDocJAR = javaDocJAR(project);
    if (!Files.isRegularFile(javaDocJAR)) {
      return "Maven Central requires a JavaDoc JAR, but the file [" + javaDocJAR + "] doesn't exist. Call [java.documentJar()] before the release.";
    }

    String version = project.version.toString();
    if (client.isPublished(loadCredentials(), project.group, project.name, version)) {
      return "The version [" + version + "] of [" + project.group + ":" + project.name + "] is already on Maven Central.";
    }

    try {
      verifySigning();

      // Remove the files of any earlier release
      FileTools.prune(stagingDirectory(project));
    } catch (IOException | ProcessFailureException e) {
      return e.getMessage();
    }

    return null;
  }

  @Override
  protected void finish() {
    Path stagingDirectory = stagingDirectory(project);
    Path bundle = project.directory.resolve("build/" + project.name + "-" + project.version + "-maven-central.zip");
    try {
      List<Path> files;
      try (Stream<Path> stream = Files.walk(stagingDirectory)) {
        files = stream.filter(Files::isRegularFile).toList();
      }

      for (Path file : files) {
        sign(file);
        for (Algorithm algorithm : List.of(Algorithm.MD5, Algorithm.SHA1)) {
          Files.writeString(Path.of(file + algorithm.extension), Checksum.forPath(file, algorithm).sum);
        }
      }

      new ZipBuilder(bundle).fileSet(stagingDirectory).build();
    } catch (IOException e) {
      throw new ProcessFailureException("Unable to build the Maven Central bundle [" + bundle + "]. Message was [" + e.getMessage() + "]", e);
    }

    MavenCentralAPIClient.Credentials credentials = loadCredentials();
    output.infoln("Uploading [%s] to Maven Central", bundle);
    String deploymentId = client.upload(credentials, bundle);
    output.infoln("Maven Central deployment ID is [%s]. Waiting for it to be validated", deploymentId);
    client.waitUntilPublishing(credentials, deploymentId);
    output.infoln("Maven Central accepted the release [%s:%s:%s] and is publishing it", project.group, project.name, project.version);
  }

  @Override
  protected void store(String fileName, Path file) {
    Path target = stagingDirectory(project).resolve(project.group.replace('.', '/'))
                                           .resolve(project.name)
                                           .resolve(project.version.toString())
                                           .resolve(fileName);
    try {
      Files.createDirectories(target.getParent());
      Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException e) {
      throw new ProcessFailureException("Unable to copy the file [" + file + "] to [" + target + "]. Message was [" + e.getMessage() + "]", e);
    }
  }

  private List<String> findMissingPOMElements(Element pom) {
    List<String> missing = new ArrayList<>();
    for (String path : List.of("name", "description", "url", "licenses/license/name", "developers/developer", "scm/connection", "scm/developerConnection", "scm/url")) {
      Element element = pom;
      for (String name : path.split("/")) {
        element = element != null ? MavenTools.firstChild(element, name) : null;
      }

      if (element == null || element.getTextContent().isBlank()) {
        missing.add(path);
      }
    }

    return missing;
  }

  private MavenCentralAPIClient.Credentials loadCredentials() {
    Properties properties = new Properties();
    if (Files.isRegularFile(configFile)) {
      try (InputStream is = Files.newInputStream(configFile)) {
        properties.load(is);
      } catch (IOException e) {
        throw new ProcessFailureException("Unable to read the configuration file [" + configFile + "]. Message was [" + e.getMessage() + "]", e);
      }
    }

    String username = environment.get("LATTE_MAVEN_CENTRAL_USERNAME");
    String password = environment.get("LATTE_MAVEN_CENTRAL_PASSWORD");
    return new MavenCentralAPIClient.Credentials(
        isBlank(username) ? properties.getProperty("latte.mavenCentral.username") : username,
        isBlank(password) ? properties.getProperty("latte.mavenCentral.password") : password
    );
  }

  private void sign(Path file) {
    String passphrase = environment.get("LATTE_GPG_PASSPHRASE");
    List<String> command = new ArrayList<>(List.of("gpg", "--yes", "--armor", "--detach-sign"));
    if (passphrase != null) {
      command.addAll(List.of("--batch", "--pinentry-mode", "loopback", "--passphrase-fd", "0"));
    }
    command.addAll(List.of("--output", file + ".asc", file.toString()));

    ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
    builder.environment().putAll(environment);
    if (passphrase == null) {
      // Let gpg use the terminal to ask for a passphrase
      builder.redirectInput(ProcessBuilder.Redirect.INHERIT);
    }

    int exitCode;
    String result;
    try {
      java.lang.Process process = builder.start();
      if (passphrase != null) {
        try (OutputStream os = process.getOutputStream()) {
          os.write((passphrase + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
          // This happens if gpg exits early, and its output and exit code are handled below
        }
      }

      result = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
      exitCode = process.waitFor();
    } catch (IOException e) {
      throw new ProcessFailureException("Unable to run [gpg] to sign files for Maven Central. Message was [" + e.getMessage() + "]", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ProcessFailureException("Signing the file [" + file + "] was interrupted.", e);
    }

    if (exitCode != 0) {
      throw new ProcessFailureException("Unable to sign the file [" + file + "] using [gpg]. The exit code was [" + exitCode + "] and the output was [" + result + "]");
    }
  }

  private void verifySigning() throws IOException {
    Path file = Files.createTempFile("latte-signature", ".txt");
    try {
      sign(file);
    } finally {
      Files.deleteIfExists(file);
      Files.deleteIfExists(Path.of(file + ".asc"));
    }
  }
}

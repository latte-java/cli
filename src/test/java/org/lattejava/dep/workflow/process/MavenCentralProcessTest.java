/*
 * Copyright (c) 2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.dep.workflow.process;

import module java.base;
import module java.net.http;

import org.lattejava.dep.domain.Publication;
import org.lattejava.dep.domain.ResolvableItem;
import org.lattejava.dep.workflow.PublishWorkflow;
import org.lattejava.io.FileTools;
import org.lattejava.security.Algorithm;
import org.lattejava.security.Checksum;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

/**
 * Tests the MavenCentralProcess against a local stand-in for the Publisher API. Files are signed by the real gpg using
 * a temporary key that has a passphrase.
 *
 * @author Brian Pontarelli
 */
public class MavenCentralProcessTest extends BaseMavenProcessTest {
  private static final String DIRECTORY = "org/example/lib/1.0.0/";
  private static final String PASSPHRASE = "test-passphrase";

  private final Map<String, String> environment = new HashMap<>();
  private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
  private final Queue<Response> statuses = new ConcurrentLinkedQueue<>();
  private Path gpgHome;
  private Response published;
  private Response upload;
  private byte[] uploaded;
  private String uploadedType;

  @AfterClass
  public void afterClass() throws Exception {
    // The gpg agent exits on its own when this directory is gone
    FileTools.prune(gpgHome);
  }

  @BeforeClass
  public void beforeClass() throws Exception {
    // The gpg agent uses a socket in this directory, and socket paths have a short maximum length
    gpgHome = Files.createTempDirectory(Path.of("/tmp"), "latte-gpg", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));

    // The agent must not remember the passphrase, so that each signature depends on the one it is given
    Files.writeString(gpgHome.resolve("gpg-agent.conf"), """
        default-cache-ttl 0
        max-cache-ttl 0
        """);
    gpg("--batch", "--pinentry-mode", "loopback", "--passphrase", PASSPHRASE, "--quick-generate-key", "Test <test@example.org>", "ed25519", "sign", "never");
  }

  @BeforeMethod
  public void startCentral() {
    environment.clear();
    environment.putAll(Map.of("GNUPGHOME", gpgHome.toString(), "LATTE_GPG_PASSPHRASE", PASSPHRASE, "LATTE_MAVEN_CENTRAL_PASSWORD", "secret", "LATTE_MAVEN_CENTRAL_USERNAME", "user"));
    requests.clear();
    statuses.clear();
    published = new Response(200, """
        {"published": false}""");
    upload = new Response(201, "deployment-1");
    uploaded = null;

    mavenServer.createContext("/", exchange -> {
      String request = exchange.getRequestMethod() + " " + exchange.getRequestURI();
      requests.add(request);
      byte[] body = exchange.getRequestBody().readAllBytes();
      String expected = "Bearer " + Base64.getEncoder().encodeToString("user:secret".getBytes(StandardCharsets.UTF_8));
      Response response = new Response(500, "Unexpected request");
      if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
        response = new Response(401, "Bad token");
      } else if (request.startsWith("GET /published?")) {
        response = published;
      } else if (request.startsWith("POST /upload?")) {
        uploaded = body;
        uploadedType = exchange.getRequestHeaders().getFirst("Content-Type");
        response = upload;
      } else if (request.startsWith("POST /status?")) {
        // The last status repeats
        response = statuses.size() > 1 ? statuses.poll() : statuses.peek();
      }

      if (response.status == 0) {
        exchange.close(); // Drops the connection
      } else {
        respond(exchange, response.status, response.body);
      }
    });
  }

  @Test
  public void fetch() {
    // Use case: The process only publishes, so it never finds anything to download.
    assertNull(process().fetch(new ResolvableItem("org.example", "lib", "lib", "1.0.0", "lib-1.0.0.jar"), new PublishWorkflow()));
    assertTrue(requests.isEmpty());
  }

  @DataProvider
  public Object[][] missingPOMElements() {
    return new Object[][]{
        {"<name>Library</name>", "[name]"},
        {"<description>A library</description>", "[description]"},
        {"<url>https://example.org</url>", "[url]"},
        {"<name>MIT</name>", "[licenses/license/name]"},
        {"<developers><developer><name>Developer</name></developer></developers>", "[developers/developer]"},
        {"<connection>scm:git:https://example.org/lib.git</connection>", "[scm/connection]"},
        {"<developerConnection>scm:git:https://example.org/lib.git</developerConnection>", "[scm/developerConnection]"},
        {"<url>https://example.org/lib</url>", "[scm/url]"},
    };
  }

  @Test
  public void publish() throws Exception {
    // Use case: A release uploads one bundle that contains exactly the files Central requires, and waits through
    // temporary status errors until Central is publishing it.
    statuses.addAll(List.of(new Response(401, ""), new Response(404, ""), new Response(429, ""), new Response(502, "<html>"), new Response(0, ""),
        new Response(200, "not JSON"), state("PENDING"), state("VALIDATING"), state("VALIDATED"), state("PUBLISHING")));

    // Leave a file from an earlier release
    Path stale = project.directory.resolve("build/maven-central/org/example/lib/0.9.0/lib-0.9.0.jar");
    Files.createDirectories(stale.getParent());
    Files.writeString(stale, "stale");

    MavenCentralProcess process = process();
    PublishReadiness readiness = process.verifyPublishReadiness(project);
    assertTrue(readiness.ready(), readiness.message());
    release(process);

    // Verify the requests
    assertEquals(requests.get(0), "GET /published?namespace=org.example&name=lib&version=1.0.0");
    assertEquals(requests.get(1), "POST /upload?publishingType=AUTOMATIC");
    assertEquals(requests.size(), 12);
    assertEquals(Set.copyOf(requests.subList(2, 12)), Set.of("POST /status?id=deployment-1"));

    // Verify the bundle
    Map<String, byte[]> bundle = readBundle();
    Map<String, String> contents = Map.of(
        "lib-1.0.0.jar", "lib-1.0.0.jar",
        "lib-1.0.0-sources.jar", "lib-1.0.0-src.jar",
        "lib-1.0.0-javadoc.jar", "lib-1.0.0-javadoc.jar",
        "lib-1.0.0.pom", pom()
    );
    Set<String> expected = new TreeSet<>();
    for (String file : contents.keySet()) {
      expected.addAll(List.of(DIRECTORY + file, DIRECTORY + file + ".asc", DIRECTORY + file + ".md5", DIRECTORY + file + ".sha1"));
    }
    assertEquals(bundle.keySet(), expected);

    for (String file : contents.keySet()) {
      byte[] bytes = bundle.get(DIRECTORY + file);
      assertEquals(new String(bytes, StandardCharsets.UTF_8), contents.get(file));
      assertEquals(new String(bundle.get(DIRECTORY + file + ".md5"), StandardCharsets.UTF_8), Checksum.forBytes(bytes, Algorithm.MD5).sum);
      assertEquals(new String(bundle.get(DIRECTORY + file + ".sha1"), StandardCharsets.UTF_8), Checksum.forBytes(bytes, Algorithm.SHA1).sum);

      Path signed = Files.write(project.directory.resolve("signed"), bytes);
      Path signature = Files.write(project.directory.resolve("signed.asc"), bundle.get(DIRECTORY + file + ".asc"));
      gpg("--verify", signature.toString(), signed.toString());
    }
  }

  @Test
  public void publish_failed() {
    // Use case: A deployment that Central rejects fails the release and reports each of Central's errors.
    statuses.add(new Response(200, """
        {
          "deploymentState": "FAILED",
          "errors": {
            "pkg:maven/org.example/lib@1.0.0": ["Invalid signature", "Project name is missing"]
          }
        }"""));
    String message = releaseFails();
    assertTrue(message.contains("[deployment-1] and nothing was published."), message);
    assertTrue(message.contains("pkg:maven/org.example/lib@1.0.0\n    - Invalid signature\n    - Project name is missing"), message);
  }

  @Test
  public void publish_statusRejected() {
    // Use case: A status error that can't be temporary fails the release without waiting for the timeout.
    statuses.add(new Response(403, "Forbidden"));
    String message = releaseFails();
    assertTrue(message.contains("The response was HTTP status [403] and body [Forbidden]"), message);
    assertEquals(requests.size(), 3);
  }

  @Test
  public void publish_timeout() {
    // Use case: A deployment that never finishes fails with its ID, because Central might still publish it.
    statuses.add(state("VALIDATING"));
    String message = releaseFails();
    assertTrue(message.contains("didn't finish the deployment [deployment-1]"), message);
    assertTrue(message.contains("It might still be published."), message);
  }

  @DataProvider
  public Object[][] uploadFailures() {
    return new Object[][]{
        {new Response(400, "Bad bundle"), "rejected the upload and nothing was published. The response was HTTP status [400] and body [Bad bundle]"},
        {new Response(502, "Bad gateway"), "Maven Central might still publish the release."},
        {new Response(0, ""), "Maven Central might still publish the release."},
    };
  }

  @Test(dataProvider = "uploadFailures")
  public void publish_uploadFails(Response response, String expected) {
    // Use case: A failed upload is never sent again, and the error says if Central might still have received it.
    upload = response;
    String message = releaseFails();
    assertTrue(message.contains(expected), message);
    assertEquals(requests.stream().filter(request -> request.startsWith("POST /upload")).count(), 1);
    assertEquals(requests.size(), 2);
  }

  @Test
  public void readiness_credentials() throws Exception {
    // Use case: The token comes from the environment first and then from the configuration file, and is required.
    environment.remove("LATTE_MAVEN_CENTRAL_PASSWORD");
    assertNotReady("The Maven Central Portal token is not set.");

    // Add the missing value to the file, along with a username that the environment overrides
    Files.writeString(configFile(), """
        latte.mavenCentral.username=ignored
        latte.mavenCentral.password=secret
        """);
    assertTrue(process().verifyPublishReadiness(project).ready());

    // Use only the file
    environment.remove("LATTE_MAVEN_CENTRAL_USERNAME");
    Files.writeString(configFile(), """
        latte.mavenCentral.username=user
        latte.mavenCentral.password=secret
        """);
    assertTrue(process().verifyPublishReadiness(project).ready());
  }

  @Test
  public void readiness_files() throws Exception {
    // Use case: The JavaDoc and source JARs must exist before the release starts.
    Files.delete(jars.resolve("lib-1.0.0-javadoc.jar"));
    assertNotReady("Maven Central requires a JavaDoc JAR");

    Files.delete(jars.resolve("lib-1.0.0-src.jar"));
    assertNotReady("Maven Central requires a source JAR");

    Publication main = project.publications.group("main").getFirst();
    project.publications.group("main").set(0, new Publication(main.artifact, main.metaData, main.file, null));
    assertNotReady("Maven Central requires a source JAR");
  }

  @Test(dataProvider = "missingPOMElements")
  public void readiness_pom(String element, String missing) throws Exception {
    // Use case: Each POM element that Central requires is reported if it is missing.
    writePOM(pom().replace(element, ""));
    assertNotReady("Add these elements and commit the file: " + missing);
  }

  @Test
  public void readiness_published() {
    // Use case: A version that exists on Central can't be released again, and an unclear answer stops the release.
    published = new Response(200, """
        {"published": true}""");
    assertNotReady("The version [1.0.0] of [org.example:lib] is already on Maven Central.");

    for (Response response : List.of(new Response(401, "Bad token"), new Response(200, "{}"), new Response(200, "not JSON"), new Response(0, ""))) {
      published = response;
      ProcessFailureException e = expectThrows(ProcessFailureException.class, () -> process().verifyPublishReadiness(project));
      assertTrue(e.getMessage().startsWith("Unable to ask Maven Central if the version [1.0.0] exists."), e.getMessage());
    }
  }

  @Test
  public void readiness_signing() {
    // Use case: A signing problem is found before the release starts.
    environment.put("LATTE_GPG_PASSPHRASE", "wrong");
    assertNotReady("using [gpg]. The exit code was [2]");

    // There is no key to sign with
    environment.remove("LATTE_GPG_PASSPHRASE");
    environment.put("GNUPGHOME", gpgHome.resolve("missing").toString());
    assertNotReady("using [gpg]. The exit code was [2]");
  }

  private void assertNotReady(String message) {
    PublishReadiness readiness = process().verifyPublishReadiness(project);
    assertFalse(readiness.ready());
    assertTrue(readiness.message().contains(message), readiness.message());
  }

  private Path configFile() {
    return project.directory.resolve("config.properties");
  }

  private void gpg(String... arguments) throws Exception {
    List<String> command = new ArrayList<>(List.of("gpg", "--homedir", gpgHome.toString()));
    command.addAll(List.of(arguments));
    java.lang.Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    String result = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertEquals(process.waitFor(), 0, result);
  }

  private MavenCentralProcess process() {
    return new MavenCentralProcess(output, configFile(), environment,
        new MavenCentralAPIClient(output, url, HttpClient.newHttpClient(), Duration.ofMillis(5), Duration.ofMillis(500)));
  }

  private Map<String, byte[]> readBundle() throws IOException {
    // Verify the multipart body and remove everything around the bundle. ISO-8859-1 maps every byte to one character.
    String boundary = uploadedType.substring("multipart/form-data; boundary=".length());
    String body = new String(uploaded, StandardCharsets.ISO_8859_1);
    String start = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"bundle\"; filename=\"lib-1.0.0-maven-central.zip\"\r\nContent-Type: application/octet-stream\r\n\r\n";
    String end = "\r\n--" + boundary + "--\r\n";
    assertTrue(body.startsWith(start), body);
    assertTrue(body.endsWith(end), body);
    byte[] zip = body.substring(start.length(), body.length() - end.length()).getBytes(StandardCharsets.ISO_8859_1);

    Map<String, byte[]> entries = new TreeMap<>();
    try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zip))) {
      ZipEntry entry;
      while ((entry = zis.getNextEntry()) != null) {
        if (!entry.isDirectory()) {
          entries.put(entry.getName(), zis.readAllBytes());
        }
      }
    }
    return entries;
  }

  private String releaseFails() {
    MavenCentralProcess process = process();
    PublishReadiness readiness = process.verifyPublishReadiness(project);
    assertTrue(readiness.ready(), readiness.message());
    return expectThrows(ProcessFailureException.class, () -> release(process)).getMessage();
  }

  private Response state(String state) {
    return new Response(200, """
        {"deploymentState": "{{state}}"}""".replace("{{state}}", state));
  }

  /**
   * A response of the server. A status of 0 drops the connection instead.
   */
  public record Response(int status, String body) {
  }
}

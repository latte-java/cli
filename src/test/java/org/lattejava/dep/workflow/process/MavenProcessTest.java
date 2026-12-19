/*
 * Copyright (c) 2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.dep.workflow.process;

import module java.base;

import org.lattejava.dep.domain.Publication;
import org.lattejava.dep.domain.ResolvableItem;
import org.lattejava.security.Algorithm;
import org.lattejava.security.Checksum;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

/**
 * Tests publishing with the MavenProcess against a local Maven repository server.
 *
 * @author Brian Pontarelli
 */
public class MavenProcessTest extends BaseMavenProcessTest {
  private static final String DIRECTORY = "/releases/org/example/lib/";

  private final Map<String, String> repository = new LinkedHashMap<>();
  private String rejected;

  @BeforeMethod
  public void startRepository() {
    rejected = null;
    repository.clear();
    mavenServer.createContext("/releases", exchange -> {
      String path = exchange.getRequestURI().getPath();
      String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      String expected = "Basic " + Base64.getEncoder().encodeToString("user:secret".getBytes(StandardCharsets.UTF_8));
      if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
        respond(exchange, 401, "Unauthorized");
      } else if (exchange.getRequestMethod().equals("PUT") && path.equals(rejected)) {
        respond(exchange, 409, "Not allowed");
      } else if (exchange.getRequestMethod().equals("PUT")) {
        repository.put(path, body);
        respond(exchange, 201, "");
      } else {
        respond(exchange, repository.containsKey(path) ? 200 : 404, repository.getOrDefault(path, ""));
      }
    });
  }

  @DataProvider
  public Object[][] notReadyPOMs() {
    return new Object[][]{
        {"<groupId>org.example</groupId>", "<groupId>org.other</groupId>", "The [groupId] in the [pom.xml] file is [org.other] but the project uses [org.example]."},
        {"<artifactId>lib</artifactId>", "<artifactId>other</artifactId>", "The [artifactId] in the [pom.xml] file is [other] but the project uses [lib]."},
        {"<version>1.0.0</version>", "<version>0.9.0</version>", "The [version] in the [pom.xml] file is [0.9.0] but the project uses [1.0.0]."},
        {"<version>1.0.0</version>", "", "The [version] in the [pom.xml] file is [null] but the project uses [1.0.0]."},
        {"</project>", "", "Unable to read the [pom.xml] file."},
    };
  }

  @Test
  public void publish() throws Exception {
    // Use case: A release uploads the main, source and JavaDoc JARs and the POM with Maven names and checksums, and
    // creates the list of versions last. Files that only Latte uses are not uploaded.
    MavenProcess process = process("user", "secret");
    assertTrue(process.verifyPublishReadiness(project).ready());
    release(process);

    List<String> expected = new ArrayList<>();
    for (String file : List.of("1.0.0/lib-1.0.0.jar", "1.0.0/lib-1.0.0-sources.jar", "1.0.0/lib-1.0.0-javadoc.jar", "1.0.0/lib-1.0.0.pom", "maven-metadata.xml")) {
      expected.addAll(List.of(DIRECTORY + file, DIRECTORY + file + ".md5", DIRECTORY + file + ".sha1"));
    }
    assertEquals(List.copyOf(repository.keySet()), expected);

    // Verify the contents and checksums
    assertEquals(repository.get(DIRECTORY + "1.0.0/lib-1.0.0.jar"), "lib-1.0.0.jar");
    assertEquals(repository.get(DIRECTORY + "1.0.0/lib-1.0.0-sources.jar"), "lib-1.0.0-src.jar");
    assertEquals(repository.get(DIRECTORY + "1.0.0/lib-1.0.0-javadoc.jar"), "lib-1.0.0-javadoc.jar");
    assertEquals(repository.get(DIRECTORY + "1.0.0/lib-1.0.0.pom"), pom());
    for (int i = 0; i < expected.size(); i += 3) {
      byte[] bytes = repository.get(expected.get(i)).getBytes(StandardCharsets.UTF_8);
      assertEquals(repository.get(expected.get(i + 1)), Checksum.forBytes(bytes, Algorithm.MD5).sum);
      assertEquals(repository.get(expected.get(i + 2)), Checksum.forBytes(bytes, Algorithm.SHA1).sum);
    }

    String metaData = repository.get(DIRECTORY + "maven-metadata.xml");
    assertTrue(metaData.contains("<metadata><groupId>org.example</groupId><artifactId>lib</artifactId><versioning><latest>1.0.0</latest><release>1.0.0</release>" +
        "<versions><version>1.0.0</version></versions><lastUpdated>"), metaData);
  }

  @Test
  public void publish_existingMetaData() {
    // Use case: Publishing keeps the versions that the repository already lists, and publishing the same version twice
    // lists it once. The source and JavaDoc JARs are optional.
    repository.put(DIRECTORY + "maven-metadata.xml", """
        <?xml version="1.0" encoding="UTF-8"?>
        <metadata>
          <groupId>org.example</groupId>
          <artifactId>lib</artifactId>
          <versioning>
            <latest>0.9.0</latest>
            <release>0.9.0</release>
            <versions>
              <version>0.9.0</version>
            </versions>
            <lastUpdated>20200101000000</lastUpdated>
          </versioning>
        </metadata>
        """);
    assertTrue(jars.resolve("lib-1.0.0-javadoc.jar").toFile().delete());
    Publication main = project.publications.group("main").getFirst();
    project.publications.group("main").set(0, new Publication(main.artifact, main.metaData, main.file, null));

    MavenProcess process = process("user", "secret");
    assertTrue(process.verifyPublishReadiness(project).ready());
    release(process);
    release(process);

    String metaData = repository.get(DIRECTORY + "maven-metadata.xml").replaceAll("\\s", "");
    assertTrue(metaData.contains("<latest>1.0.0</latest><release>1.0.0</release><versions><version>0.9.0</version><version>1.0.0</version></versions>"), metaData);
    assertFalse(metaData.contains("20200101000000"), metaData);
    assertFalse(repository.containsKey(DIRECTORY + "1.0.0/lib-1.0.0-javadoc.jar"));
    assertFalse(repository.containsKey(DIRECTORY + "1.0.0/lib-1.0.0-sources.jar"));
  }

  @Test
  public void publish_rejected() {
    // Use case: A file that the repository rejects stops the release and reports the repository's response.
    rejected = DIRECTORY + "1.0.0/lib-1.0.0.pom";
    MavenProcess process = process("user", "secret");
    assertTrue(process.verifyPublishReadiness(project).ready());

    ProcessFailureException e = expectThrows(ProcessFailureException.class, () -> release(process));
    assertTrue(e.getMessage().contains("The server responded with HTTP status [409] and body [Not allowed]"), e.getMessage());
    assertFalse(repository.containsKey(DIRECTORY + "maven-metadata.xml"));
  }

  @Test
  public void publish_withoutReadiness() {
    // Use case: A process that isn't part of a release never uploads, so downloaded dependencies are not published.
    MavenProcess process = process("user", "secret");
    ResolvableItem item = new ResolvableItem("org.example", "lib", "lib", "1.0.0", "lib-1.0.0.jar");

    ProcessFailureException e = expectThrows(ProcessFailureException.class, () -> process.publish(new FetchResult(jars.resolve("lib-1.0.0.jar"), ItemSource.MAVEN, item)));
    assertTrue(e.getMessage().contains("can only publish a release"), e.getMessage());
    assertTrue(repository.isEmpty());
  }

  @Test
  public void readiness_credentials() {
    // Use case: The username and password are both required, and blank values count as missing.
    assertNotReady(process(null, null), "The username and password for [Maven(" + url + "/releases)] are not set.");
    assertNotReady(process("", "secret"), "The username and password for");
    assertNotReady(process("user", " "), "The username and password for");
  }

  @Test
  public void readiness_noPOM() throws Exception {
    // Use case: A project without a POM is released without publishing to Maven.
    Files.delete(project.directory.resolve("pom.xml"));

    MavenProcess process = process(null, null);
    assertTrue(process.verifyPublishReadiness(project).ready());
    release(process);
    assertTrue(repository.isEmpty());
  }

  @Test(dataProvider = "notReadyPOMs")
  public void readiness_pom(String from, String to, String message) throws Exception {
    // Use case: A POM that is invalid or doesn't describe the project stops the release.
    writePOM(pom().replace(from, to));
    assertNotReady(process("user", "secret"), message);
  }

  @Test
  public void readiness_publications() {
    // Use case: The main JAR is required, and nothing but the standard test JAR is allowed next to it.
    project.publications.add("main", publication("lib-extra"));
    assertNotReady(process("user", "secret"), "The publication [org.example:lib:lib-extra:1.0.0:jar] can't be published");

    project.publications.publicationGroups.remove("main");
    assertNotReady(process("user", "secret"), "The project doesn't publish the main JAR");
  }

  private void assertNotReady(MavenProcess process, String message) {
    PublishReadiness readiness = process.verifyPublishReadiness(project);
    assertFalse(readiness.ready());
    assertTrue(readiness.message().contains(message), readiness.message());
  }

  private MavenProcess process(String username, String password) {
    return new MavenProcess(output, url + "/releases", username, password);
  }
}

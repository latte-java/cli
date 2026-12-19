/*
 * Copyright (c) 2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.dep.workflow.process;

import module java.base;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.lattejava.BaseUnitTest;
import org.lattejava.cli.domain.Project;
import org.lattejava.dep.domain.ArtifactID;
import org.lattejava.dep.domain.ArtifactMetaData;
import org.lattejava.dep.domain.Dependencies;
import org.lattejava.dep.domain.License;
import org.lattejava.dep.domain.Publication;
import org.lattejava.dep.domain.ReifiedArtifact;
import org.lattejava.dep.workflow.PublishWorkflow;
import org.lattejava.io.FileTools;
import org.lattejava.version.Version;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;

/**
 * Provides a project that is ready to be released and an HTTP server for the tests of the Maven processes.
 *
 * @author Brian Pontarelli
 */
public abstract class BaseMavenProcessTest extends BaseUnitTest {
  protected Path jars;
  protected HttpServer mavenServer;
  protected Project project;
  protected String url;

  @AfterMethod
  public void afterMethod() throws IOException {
    mavenServer.stop(0);
    FileTools.prune(project.directory);
  }

  @BeforeMethod
  public void beforeMethod() throws IOException {
    project = new Project(Files.createTempDirectory("latte-maven-process"), output);
    project.group = "org.example";
    project.name = "lib";
    project.version = new Version("1.0.0");
    project.licenses.add(License.Licenses.get("MIT"));

    jars = Files.createDirectories(project.directory.resolve("build/jars"));
    for (String file : List.of("lib-1.0.0.jar", "lib-1.0.0-src.jar", "lib-1.0.0-javadoc.jar", "lib-test-1.0.0.jar", "lib-test-1.0.0-src.jar")) {
      Files.writeString(jars.resolve(file), file);
    }

    project.publications.add("main", publication("lib"));
    project.publications.add("test", publication("lib-test"));
    writePOM(pom());

    mavenServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    mavenServer.start();
    url = "http://localhost:" + mavenServer.getAddress().getPort();
  }

  protected static void respond(HttpExchange exchange, int status, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
    if (bytes.length > 0) {
      exchange.getResponseBody().write(bytes);
    }
    exchange.close();
  }

  protected String pom() {
    return """
        <project xmlns="http://maven.apache.org/POM/4.0.0">
          <modelVersion>4.0.0</modelVersion>
          <groupId>org.example</groupId>
          <artifactId>lib</artifactId>
          <version>1.0.0</version>
          <name>Library</name>
          <description>A library</description>
          <url>https://example.org</url>
          <licenses><license><name>MIT</name></license></licenses>
          <developers><developer><name>Developer</name></developer></developers>
          <scm>
            <connection>scm:git:https://example.org/lib.git</connection>
            <developerConnection>scm:git:https://example.org/lib.git</developerConnection>
            <url>https://example.org/lib</url>
          </scm>
        </project>
        """;
  }

  protected Publication publication(String name) {
    ReifiedArtifact artifact = new ReifiedArtifact(new ArtifactID(project.group, project.name, name, "jar"), project.version, project.licenses);
    return new Publication(artifact, new ArtifactMetaData(new Dependencies(), project.licenses), jars.resolve(artifact.getArtifactFile()), jars.resolve(artifact.getArtifactSourceFile()));
  }

  /**
   * Publishes the project the same way that the release-git plugin does.
   */
  protected void release(Process process) {
    PublishWorkflow workflow = new PublishWorkflow(process);
    project.publications.allPublications().forEach(publication -> project.dependencyService.publish(publication, workflow));
  }

  protected void writePOM(String pom) throws IOException {
    Files.writeString(project.directory.resolve("pom.xml"), pom);
  }
}

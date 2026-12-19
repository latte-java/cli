/*
 * Copyright (c) 2014-2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.cli.parser.groovy;

import java.nio.file.*;
import java.util.*;

import groovy.lang.*;
import org.lattejava.*;
import org.lattejava.cli.domain.*;
import org.lattejava.cli.parser.*;
import org.lattejava.cli.runtime.*;
import org.lattejava.dep.domain.*;
import org.lattejava.dep.workflow.process.*;
import org.lattejava.util.*;
import org.lattejava.version.*;
import org.testng.annotations.*;

import static java.util.Arrays.*;
import static org.testng.Assert.*;

/**
 * Tests the groovy project file parser.
 *
 * @author Brian Pontarelli
 */
public class GroovyProjectFileParserTest extends BaseUnitTest {
  @Test
  public void parse() {
    GroovyProjectFileParser parser = new GroovyProjectFileParser(output, new DefaultTargetGraphBuilder());
    Path buildFile = projectDir.resolve("src/test/java/org/lattejava/cli/parser/groovy/simple.latte");
    Project project = parser.parse(buildFile, new RuntimeConfiguration());
    assertEquals(project.group, "group");
    assertEquals(project.name, "name");
    assertEquals(project.version, new Version("1.1.0"));
    assertEquals(project.licenses.get(0).identifier, "Apache-2.0");
    assertEquals(project.licenses.get(1).identifier, "Apache-1.0");
    assertEquals(project.licenses.get(2).identifier, "BSD-2-Clause");
    assertEquals(project.licenses.get(2).text, "BSD license");
    assertEquals(project.licenses.get(3).identifier, "Commercial");
    assertEquals(project.licenses.get(3).text, "Commercial license file.");

    // Verify the targets
    assertEquals(project.targets.get("compile").name, "compile");
    assertEquals(project.targets.get("compile").description, "This target compiles everything");
    assertNotNull(project.targets.get("compile").invocation);
    assertNull(project.targets.get("compile").dependencies);

    assertEquals(project.targets.get("test").name, "test");
    assertEquals(project.targets.get("test").description, "This runs the tests");
    assertNotNull(project.targets.get("test").invocation);
    assertEquals(project.targets.get("test").dependencies, Collections.singletonList("compile"));

    // Verify the target graph
    Graph<Target, Object> expected = new HashGraph<>();
    expected.addEdge(project.targets.get("test"), project.targets.get("compile"), Project.GRAPH_EDGE);
    assertEquals(project.targetGraph, expected);

    // Verify the target executes correctly
    project.targets.get("compile").invocation.run();
    assertEquals(project.name, "changed");

    // Verify the workflow
    assertEquals(project.workflow.fetchWorkflow.processes.size(), 4);
    assertTrue(project.workflow.fetchWorkflow.processes.getFirst() instanceof CacheProcess);
    assertEquals(((CacheProcess) project.workflow.fetchWorkflow.processes.getFirst()).latteDir, LattePaths.get().cacheDir().toString());
    assertEquals(((CacheProcess) project.workflow.fetchWorkflow.processes.get(0)).integrationDir, LattePaths.get().cacheDir().toString());
    assertEquals(((CacheProcess) project.workflow.fetchWorkflow.processes.get(0)).mavenDir, System.getProperty("user.home") + "/.m2/repository");
    assertTrue(project.workflow.fetchWorkflow.processes.get(1) instanceof CacheProcess);
    assertEquals(((CacheProcess) project.workflow.fetchWorkflow.processes.get(1)).mavenDir, System.getProperty("user.home") + "/.m2/repository");
    assertEquals(((CacheProcess) project.workflow.fetchWorkflow.processes.get(1)).integrationDir, LattePaths.get().cacheDir().toString());
    assertEquals(((URLProcess) project.workflow.fetchWorkflow.processes.get(2)).url, "https://repository.lattejava.org");
    assertEquals(((URLProcess) project.workflow.fetchWorkflow.processes.get(2)).username, "username");
    assertEquals(((URLProcess) project.workflow.fetchWorkflow.processes.get(2)).password, "password");
    assertEquals(((MavenProcess) project.workflow.fetchWorkflow.processes.get(3)).url, "https://repo1.maven.org/maven2");
    assertEquals(((MavenProcess) project.workflow.fetchWorkflow.processes.get(3)).username, "username");
    assertEquals(((MavenProcess) project.workflow.fetchWorkflow.processes.get(3)).password, "password");
    assertEquals(project.workflow.publishWorkflow.processes.size(), 2);
    assertEquals(((CacheProcess) project.workflow.publishWorkflow.processes.getFirst()).latteDir, LattePaths.get().cacheDir().toString());
    assertEquals(((CacheProcess) project.workflow.publishWorkflow.processes.get(0)).integrationDir, LattePaths.get().cacheDir().toString());
    assertEquals(((CacheProcess) project.workflow.publishWorkflow.processes.get(0)).mavenDir, System.getProperty("user.home") + "/.m2/repository");
    assertEquals(((CacheProcess) project.workflow.publishWorkflow.processes.get(1)).mavenDir, System.getProperty("user.home") + "/.m2/repository");
    assertEquals(((CacheProcess) project.workflow.publishWorkflow.processes.get(1)).integrationDir, LattePaths.get().cacheDir().toString());

    // Version mappings
    Map<String, Version> expectedMappings = new HashMap<>();
    expectedMappings.put("org.example:non-semantic-version:1.0.0.Final", new Version("1.0.0"));
    expectedMappings.put("org.example:short-non-semantic-version:1.0", new Version("1.0.0"));
    assertEquals(project.workflow.mappings, expectedMappings);

    // Verify the PublishWorkflow (removed — no publishWorkflow block in simple.latte)
    assertNull(project.publishWorkflow);

    // Verify the dependencies
    final List<ArtifactID> exclusions = asList(
        new ArtifactID("org.example", "exclude", "exclude", "jar"),
        new ArtifactID("org.example", "exclude-2", "exclude-2", "zip"),
        new ArtifactID("org.example", "exclude-3", "exclude-4", "xml")
    );
    Dependencies expectedDependencies = new Dependencies(
        new DependencyGroup("compile", true,
            new Artifact("org.example:compile:1.0.0", null, false, exclusions),
            new Artifact(new ArtifactID("org.example:short-non-semantic-version"), new Version("1.0.0"), "1.0", Collections.emptyList())
        ),
        new DependencyGroup("test-compile", false, new Artifact("org.example:test:1.0.0"), new Artifact("org.example:test2:2.0.0")));
    assertEquals(project.dependencies, expectedDependencies);

    var nonSemanticVersionedArtifact = project.dependencies
        .groups
        .get("compile")
        .dependencies
        .stream()
        .filter(d -> Objects.equals(d.id, new ArtifactID("org.example:short-non-semantic-version")))
        .findFirst()
        .orElseThrow();
    assertEquals(nonSemanticVersionedArtifact.nonSemanticVersion, "1.0");

    // Verify the publications
    List<License> licenses = Arrays.asList(
        License.parse("Apache-2.0", null),
        License.parse("Apache-1.0", null),
        License.parse("BSD-2-Clause", "BSD license"),
        License.parse("Commercial", "Commercial license file.")
    );
    Publications expectedPublications = new Publications();
    expectedPublications.add("main",
        new Publication(new ReifiedArtifact(new ArtifactID("group", "name", "publication1", "jar"), new Version("1.1.0"), licenses),
            new ArtifactMetaData(expectedDependencies, licenses),
            buildFile.getParent().resolve("build/jars/name-1.1.0.jar").toAbsolutePath(),
            buildFile.getParent().resolve("build/jars/name-1.1.0-src.jar").toAbsolutePath())
    );
    expectedPublications.add("main",
        new Publication(new ReifiedArtifact(new ArtifactID("group", "name", "publication3", "jar"), new Version("1.1.0"), licenses),
            new ArtifactMetaData(new Dependencies(), licenses),
            buildFile.getParent().resolve("build/jars/name-1.1.0.jar").toAbsolutePath(),
            buildFile.getParent().resolve("build/jars/name-1.1.0-src.jar").toAbsolutePath())
    );
    expectedPublications.add("test",
        new Publication(new ReifiedArtifact(new ArtifactID("group", "name", "publication2", "jar"), new Version("1.1.0"), licenses),
            new ArtifactMetaData(expectedDependencies, licenses),
            buildFile.getParent().resolve("build/jars/name-test-1.1.0.jar").toAbsolutePath(),
            buildFile.getParent().resolve("build/jars/name-test-1.1.0-src.jar").toAbsolutePath())
    );
    assertEquals(project.publications, expectedPublications);
  }

  @Test
  public void parseMissingPlugin() {
    GroovyProjectFileParser parser = new GroovyProjectFileParser(output, new DefaultTargetGraphBuilder());
    Path buildFile = projectDir.resolve("src/test/java/org/lattejava/cli/parser/groovy/missing-plugin.latte");
    Project project = parser.parse(buildFile, new RuntimeConfiguration());

    try {
      project.targets.get("compile").invocation.run();
    } catch (MissingPropertyException e) {
      // Expected
      assertTrue(e.getMessage().contains("property [missingDependency]"));
    }
  }

  @Test
  public void parseNonSemanticVersion() {
    GroovyProjectFileParser parser = new GroovyProjectFileParser(output, new DefaultTargetGraphBuilder());
    Path buildFile = projectDir.resolve("src/test/java/org/lattejava/cli/parser/groovy/non-semantic-version.latte");
    try {
      parser.parse(buildFile, new RuntimeConfiguration());
    } catch (ParseException e) {
      // Expected
      assertTrue(e.getMessage().contains("1.0.0.Final"));
      assertTrue(e.getMessage().contains("semanticVersions"));
    }
  }

  @Test
  public void parseShortNonSemanticVersion() {
    GroovyProjectFileParser parser = new GroovyProjectFileParser(output, new DefaultTargetGraphBuilder());
    Path buildFile = projectDir.resolve("src/test/java/org/lattejava/cli/parser/groovy/short-non-semantic-version.latte");
    Project project = parser.parse(buildFile, new RuntimeConfiguration());

    // Verify the dependencies
    Dependencies expectedDependencies = new Dependencies(
        new DependencyGroup("compile", true,
            new Artifact("org.example:short-non-semantic-version:1.0.0", null, false, List.of())
        )
    );
    assertEquals(project.dependencies, expectedDependencies);

    var nonSemanticVersionedArtifact = project.dependencies
        .groups
        .get("compile")
        .dependencies
        .getFirst();
    assertEquals(nonSemanticVersionedArtifact.nonSemanticVersion, "1.0");
  }

  @Test
  public void parseS3Workflow() {
    GroovyProjectFileParser parser = new GroovyProjectFileParser(output, new DefaultTargetGraphBuilder());
    Path buildFile = projectDir.resolve("src/test/java/org/lattejava/cli/parser/groovy/s3-workflow.latte");
    Project project = parser.parse(buildFile, new RuntimeConfiguration());

    // Verify fetch workflow has cache + s3
    assertEquals(project.workflow.fetchWorkflow.processes.size(), 2);
    assertTrue(project.workflow.fetchWorkflow.processes.get(0) instanceof CacheProcess);
    assertTrue(project.workflow.fetchWorkflow.processes.get(1) instanceof S3Process);

    S3Process fetchS3 = (S3Process) project.workflow.fetchWorkflow.processes.get(1);
    assertEquals(fetchS3.endpoint, "https://abc123.r2.cloudflarestorage.com");
    assertEquals(fetchS3.bucket, "my-repo");

    // Verify publish workflow has s3 with explicit region
    assertEquals(project.workflow.publishWorkflow.processes.size(), 1);
    assertTrue(project.workflow.publishWorkflow.processes.getFirst() instanceof S3Process);

    S3Process publishS3 = (S3Process) project.workflow.publishWorkflow.processes.getFirst();
    assertEquals(publishS3.endpoint, "https://abc123.r2.cloudflarestorage.com");
    assertEquals(publishS3.bucket, "my-repo");
  }

  @Test
  public void parseLatteWorkflow() {
    GroovyProjectFileParser parser = new GroovyProjectFileParser(output, new DefaultTargetGraphBuilder());
    Path buildFile = projectDir.resolve("src/test/java/org/lattejava/cli/parser/groovy/latte-workflow.latte");
    Project project = parser.parse(buildFile, new RuntimeConfiguration());

    // Verify publish workflow has a default-URL latte process and an explicit-URL latte process
    assertEquals(project.workflow.publishWorkflow.processes.size(), 2);
    assertTrue(project.workflow.publishWorkflow.processes.get(0) instanceof LatteProcess);
    assertTrue(project.workflow.publishWorkflow.processes.get(1) instanceof LatteProcess);

    assertEquals(((LatteProcess) project.workflow.publishWorkflow.processes.get(0)).apiURL, LatteProcess.DEFAULT_API_URL);
    assertEquals(((LatteProcess) project.workflow.publishWorkflow.processes.get(1)).apiURL, "http://localhost:8080");
  }

  @Test
  public void parseMavenPublishWorkflow() {
    // Use case: A release can publish to Latte, Maven Central and another Maven repository.
    GroovyProjectFileParser parser = new GroovyProjectFileParser(output, new DefaultTargetGraphBuilder());
    Path buildFile = projectDir.resolve("src/test/java/org/lattejava/cli/parser/groovy/maven-publish-workflow.latte");
    Project project = parser.parse(buildFile, new RuntimeConfiguration());

    assertEquals(project.publishWorkflow.processes.size(), 3);
    assertTrue(project.publishWorkflow.processes.get(0) instanceof LatteProcess);
    assertTrue(project.publishWorkflow.processes.get(1) instanceof MavenCentralProcess);

    MavenProcess maven = (MavenProcess) project.publishWorkflow.processes.get(2);
    assertEquals(maven.url, "https://nexus.example.com/releases");
    assertEquals(maven.username, "user");
    assertEquals(maven.password, "secret");
  }

  @Test
  public void parseWithSwitches() {
    GroovyProjectFileParser parser = new GroovyProjectFileParser(output, new DefaultTargetGraphBuilder());
    Path buildFile = projectDir.resolve("src/test/java/org/lattejava/cli/parser/groovy/simple.latte");
    RuntimeConfiguration runtimeConfiguration = new RuntimeConfiguration();
    runtimeConfiguration.switches.add("skip");
    Project project = parser.parse(buildFile, runtimeConfiguration);

    // Verify the target executes correctly
    project.targets.get("compile").invocation.run();
    assertEquals(project.name, "name");
  }
}

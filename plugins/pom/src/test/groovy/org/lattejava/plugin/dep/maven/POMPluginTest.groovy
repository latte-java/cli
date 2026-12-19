/*
 * Copyright (c) 2022-2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.plugin.dep.maven

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

import org.lattejava.dep.domain.Artifact
import org.lattejava.dep.domain.ArtifactID
import org.lattejava.dep.domain.Dependencies
import org.lattejava.dep.domain.DependencyGroup
import org.lattejava.dep.domain.License
import org.lattejava.dep.workflow.FetchWorkflow
import org.lattejava.dep.workflow.PublishWorkflow
import org.lattejava.dep.workflow.Workflow
import org.lattejava.dep.workflow.process.CacheProcess
import org.lattejava.cli.domain.Project
import org.lattejava.version.Version
import org.lattejava.io.FileTools
import org.lattejava.output.Output
import org.lattejava.output.SystemOutOutput
import org.lattejava.cli.runtime.RuntimeConfiguration
import org.lattejava.cli.runtime.RuntimeFailureException
import org.testng.annotations.BeforeMethod
import org.testng.annotations.BeforeSuite
import org.testng.annotations.Test

import static org.testng.Assert.*

/**
 * Tests the POM plugin.
 *
 * @author Brian Pontarelli
 */
class POMPluginTest {
  public static Path projectDir

  Output output

  Project project

  POMPlugin plugin

  Path cacheDir

  Path integrationDir

  @BeforeSuite
  static void beforeSuite() {
    projectDir = Paths.get("../pom")
  }

  @BeforeMethod
  void beforeMethod() {
    FileTools.prune(projectDir.resolve("build/test"))

    output = new SystemOutOutput(true)
    output.enableDebug()

    def path = projectDir.resolve("build/test")
    Files.createDirectories(path)
    project = new Project(path, output)
    project.group = "org.lattejava.test"
    project.name = "pom-test"
    project.version = new Version("1.0.0")
    project.licenses.add(License.parse("ApacheV2_0", null))

    project.dependencies = new Dependencies(
        new DependencyGroup("compile", true,
            new Artifact(new ArtifactID("org.apache.commons", "org.apache.commons", "notSemver", "jar"), new Version("1.0.0"), "1.0.Final", false, null),
            new Artifact("org.lattejava.test:multiple-versions:1.0.0"),
            new Artifact("org.lattejava.test:multiple-versions-different-dependencies:2.0.0"),
            new Artifact("org.lattejava.test:exclusions:2.0.0", null, false, [
                new ArtifactID("org.lattejava.test:excluded1"),
                new ArtifactID("org.lattejava.test:excluded2")
            ])
        ),
        new DependencyGroup("runtime", true,
            new Artifact("org.lattejava.test:intermediate:3.0.0")
        ),
        new DependencyGroup("compile-optional", true,
            new Artifact("org.lattejava.test:optional:4.0.0")
        ),
        new DependencyGroup("provided", true,
            new Artifact("org.lattejava.test:provided:5.0.0")
        ),
        new DependencyGroup("test-compile", false,
            new Artifact("org.lattejava.test:test-compile:6.0.0")
        ),
        new DependencyGroup("test-runtime", false,
            new Artifact("org.lattejava.test:test-runtime:7.0.0")
        )
    )

    cacheDir = projectDir.resolve("../../test-deps/latte")
    integrationDir = projectDir.resolve("../../test-deps/integration")

    project.workflow = new Workflow(
        new FetchWorkflow(output,
            new CacheProcess(output, cacheDir.toString(), integrationDir.toString(), null)
        ),
        new PublishWorkflow(
            new CacheProcess(output, cacheDir.toString(), integrationDir.toString(), null)
        ),
        output
    )

    plugin = new POMPlugin(project, new RuntimeConfiguration(), output)
  }

  @Test
  void pom() throws Exception {
    def pomFile = projectDir.resolve("build/test/pom.xml")
    Files.copy(projectDir.resolve("src/test/resources/pom.xml"), pomFile)

    plugin.update()

    String actual = new String(Files.readAllBytes(pomFile)).trim();
    String expected = new String(Files.readAllBytes(projectDir.resolve("src/test/resources/pom-expected.xml"))).trim();
    assertEquals(actual, expected)
  }

  @Test
  void pomCreated() throws Exception {
    // Use case: A missing pom.xml is created with everything Latte knows, and updating it again changes nothing.
    project.dependencies = new Dependencies(
        new DependencyGroup("compile-processors", true, new Artifact("org.lattejava.test:processor:1.0.0")),
        new DependencyGroup("test-compile-processors", false, new Artifact("org.lattejava.test:test-processor:2.0.0"))
    )
    def pomFile = projectDir.resolve("build/test/pom.xml")

    // Create the file
    plugin.update()
    String created = Files.readString(pomFile)
    assertEquals(created.trim(), Files.readString(projectDir.resolve("src/test/resources/pom-created-expected.xml")).trim())

    // Update it
    plugin.update()
    assertEquals(Files.readString(pomFile), created)
  }

  @Test
  void pomModelVersionAdded() throws Exception {
    // Use case: An existing pom.xml that has no model version gets one, even when the project has no dependencies.
    project.dependencies = null
    def pomFile = projectDir.resolve("build/test/pom.xml")
    Files.writeString(pomFile, '<project xmlns="http://maven.apache.org/POM/4.0.0"><name>Kept</name></project>')

    plugin.update()

    String actual = Files.readString(pomFile)
    assertTrue(actual.contains("<modelVersion>4.0.0</modelVersion>"), actual)
    assertTrue(actual.contains("<name>Kept</name>"), actual)
  }

  @Test
  void pomUnknownGroup() throws Exception {
    // Use case: A dependency group without a Maven scope fails without writing the file, until the settings map it.
    project.dependencies = new Dependencies(
        new DependencyGroup("codegen", false, new Artifact("org.lattejava.test:codegen:1.0.0"))
    )
    def pomFile = projectDir.resolve("build/test/pom.xml")

    // The default settings don't know the group
    def e = expectThrows(RuntimeFailureException.class, { -> plugin.update() })
    assertTrue(e.message.startsWith("The dependency group [codegen] doesn't have a Maven scope."), e.message)
    assertFalse(Files.exists(pomFile))

    // Map the group
    plugin.settings.groupToScope["codegen"] = ["scope": "provided", "optional": true]
    plugin.update()
    String actual = Files.readString(pomFile)
    assertTrue(actual.contains("<scope>provided</scope>"), actual)
    assertTrue(actual.contains("<optional>true</optional>"), actual)
  }
}

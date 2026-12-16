/*
 * Copyright (c) 2013-2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.cli.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.lattejava.BaseUnitTest;
import org.lattejava.cli.command.LoginCommand;
import org.lattejava.cli.parser.DefaultTargetGraphBuilder;
import org.lattejava.cli.parser.groovy.GroovyProjectFileParser;
import org.lattejava.dep.PathTools;
import org.lattejava.io.FileTools;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

/**
 * Tests the runner.
 *
 * @author Brian Pontarelli
 */
public class DefaultRunnerTest extends BaseUnitTest {
  // Fails the run if the project file is parsed. A plugin that can't be loaded fails the parse the same way.
  private static final String UNPARSEABLE_PROJECT = """
      throw new IllegalStateException("The project file was parsed")

      project(group: "org.example", name: "test", version: "0.1.0", licenses: ["MIT"]) {
        dependencies {
          group(name: "compile") {
            dependency(id: "org.example:lib:1.0.0")
          }
        }
      }
      """;

  private Path testDir;

  @AfterMethod
  public void afterMethod() throws IOException {
    if (testDir != null) {
      FileTools.prune(testDir);
      testDir = null;
    }
  }

  @Test
  public void commandRunsWithoutParsingProject() throws Exception {
    // Use case: a command that doesn't read the parsed project runs in the project's directory without parsing it
    writeProject(UNPARSEABLE_PROJECT);
    RuntimeConfiguration configuration = command("upgrade", "dependency", "org.example:lib", "2.0.0");

    newRunner().run(testDir, configuration);

    String content = Files.readString(testDir.resolve("project.latte"));
    assertTrue(content.contains("dependency(id: \"org.example:lib:2.0.0\")"), content);
  }

  @Test
  public void commandThatReadsProjectParsesIt() throws Exception {
    // Use case: a command that reads the parsed project still parses the project file
    writeProject(UNPARSEABLE_PROJECT);
    RuntimeConfiguration configuration = command("install", "org.example:other", "1.0.0");

    IllegalStateException e = expectThrows(IllegalStateException.class, () -> newRunner().run(testDir, configuration));
    assertEquals(e.getMessage(), "The project file was parsed");
  }

  @Test
  public void helpWithCommandParsesProject() throws Exception {
    // Use case: help lists the project's targets, so it parses the project file even when a command is given
    writeProject(UNPARSEABLE_PROJECT);
    RuntimeConfiguration configuration = command("upgrade");
    configuration.help = true;

    IllegalStateException e = expectThrows(IllegalStateException.class, () -> newRunner().run(testDir, configuration));
    assertEquals(e.getMessage(), "The project file was parsed");
  }

  @Test
  public void listTargetsWithCommandParsesProject() throws Exception {
    // Use case: listing targets parses the project file even when a command is given
    writeProject(UNPARSEABLE_PROJECT);
    RuntimeConfiguration configuration = command("upgrade");
    configuration.listTargets = true;

    IllegalStateException e = expectThrows(IllegalStateException.class, () -> newRunner().run(testDir, configuration));
    assertEquals(e.getMessage(), "The project file was parsed");
  }

  @Test
  public void targetNamedAfterCommandRunsInsteadOfCommand() throws Exception {
    // Use case: a project target with a command's name runs in place of the command
    writeProject("""
        project(group: "org.example", name: "test", version: "0.1.0", licenses: ["MIT"]) {
        }

        target(name: "upgrade", description: "Replaces the upgrade command") {
          project.directory.resolve("target-ran.txt").toFile() << "The target ran"
        }
        """);

    newRunner().run(testDir, command("upgrade"));

    assertEquals(Files.readString(testDir.resolve("target-ran.txt")), "The target ran");
  }

  @Test
  public void loginCommandIsRegistered() {
    assertTrue(DefaultRunner.COMMANDS.get("login") instanceof LoginCommand);
  }

  @Test
  public void javaProject() throws Exception {
    PathTools.prune(projectDir.resolve("test-project/build"));
    Files.createDirectories(projectDir.resolve("test-project/build"));

    Runner runner = new DefaultRunner(output, new GroovyProjectFileParser(output, new DefaultTargetGraphBuilder()), new DefaultProjectRunner(output));
    runner.run(projectDir.resolve("test-project"), new RuntimeConfiguration(false, "write"));
    assertEquals(Files.readString(projectDir.resolve("test-project/build/test-file.txt")), "File contents");

    runner.run(projectDir.resolve("test-project"), new RuntimeConfiguration(true, "delete"));
    assertFalse(Files.isDirectory(projectDir.resolve("test-project/build")));
  }

  @Test
  public void javaProjectWithLicenses() throws Exception {
    PathTools.prune(projectDir.resolve("test-project-licenses/build"));
    Files.createDirectories(projectDir.resolve("test-project-licenses/build"));

    Runner runner = new DefaultRunner(output, new GroovyProjectFileParser(output, new DefaultTargetGraphBuilder()), new DefaultProjectRunner(output));
    runner.run(projectDir.resolve("test-project-licenses"), new RuntimeConfiguration(false, "write"));
    assertEquals(Files.readString(projectDir.resolve("test-project-licenses/build/test-file.txt")), "File contents");

    runner.run(projectDir.resolve("test-project-licenses"), new RuntimeConfiguration(true, "delete"));
    assertFalse(Files.isDirectory(projectDir.resolve("test-project-licenses/build")));
  }

  private static RuntimeConfiguration command(String command, String... args) {
    RuntimeConfiguration configuration = new RuntimeConfiguration(false, args);
    configuration.command = command;
    return configuration;
  }

  private static Runner newRunner() {
    return new DefaultRunner(output, new GroovyProjectFileParser(output, new DefaultTargetGraphBuilder()),
        new DefaultProjectRunner(output));
  }

  private void writeProject(String content) throws IOException {
    testDir = Files.createTempDirectory("latte-runner-test");
    Files.writeString(testDir.resolve("project.latte"), content);
  }
}

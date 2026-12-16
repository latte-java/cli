/*
 * Copyright (c) 2013-2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.cli.runtime;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.lattejava.cli.command.Command;
import org.lattejava.cli.command.InitCommand;
import org.lattejava.cli.command.InstallCommand;
import org.lattejava.cli.command.LoginCommand;
import org.lattejava.cli.command.LogoutCommand;
import org.lattejava.cli.command.UpgradeCommand;
import org.lattejava.cli.domain.Project;
import org.lattejava.cli.parser.ParseException;
import org.lattejava.cli.parser.ProjectFileParser;
import org.lattejava.cli.parser.groovy.GroovySourceTools;
import org.lattejava.cli.parser.groovy.ProjectFileTools;
import org.lattejava.cli.plugin.PluginLoadException;
import org.lattejava.dep.LicenseException;
import org.lattejava.dep.PublishException;
import org.lattejava.dep.domain.CompatibilityException;
import org.lattejava.dep.workflow.ArtifactMetaDataMissingException;
import org.lattejava.dep.workflow.ArtifactMissingException;
import org.lattejava.dep.workflow.process.ProcessFailureException;
import org.lattejava.output.Output;
import org.lattejava.security.ChecksumException;
import org.lattejava.util.CyclicException;
import org.lattejava.version.VersionException;

/**
 * Default runner. This handles global command dispatch, project file parsing, and target execution.
 * <p>
 * Global commands (like {@code init}) can run without a project file. If a project file exists and defines a target
 * that matches a global command name, the target takes precedence. A command that doesn't read the parsed project runs
 * without parsing the project file, which saves compiling it and loading its plugins.
 *
 * @author Brian Pontarelli
 */
public class DefaultRunner implements Runner {
  public static final Map<String, Command> COMMANDS = Map.of(
      "init", new InitCommand(),
      "install", new InstallCommand(),
      "login", new LoginCommand(),
      "logout", new LogoutCommand(),
      "upgrade", new UpgradeCommand()
  );

  private final Output output;

  private final ProjectFileParser projectFileParser;

  private final ProjectRunner projectRunner;

  public DefaultRunner(Output output, ProjectFileParser projectFileParser, ProjectRunner projectRunner) {
    this.output = output;
    this.projectFileParser = projectFileParser;
    this.projectRunner = projectRunner;
  }

  @Override
  public void run(Path projectDir, RuntimeConfiguration runtimeConfiguration)
      throws ArtifactMetaDataMissingException, ArtifactMissingException,
      RunException, RuntimeFailureException, CompatibilityException, CyclicException, LicenseException, ChecksumException,
      ParseException, PluginLoadException, ProcessFailureException, PublishException, VersionException {
    if (runtimeConfiguration.printVersion) {
      Main.printVersion(output);
      return;
    }

    Path projectFile = projectDir.resolve("project.latte");
    boolean hasProjectFile = Files.isRegularFile(projectFile) && Files.isReadable(projectFile);

    // No project file — handle commands, help, version, or error
    if (!hasProjectFile) {
      if (runtimeConfiguration.command != null) {
        dispatchCommand(runtimeConfiguration, null);
        return;
      } else if (runtimeConfiguration.help) {
        Main.printHelp(output);
        return;
      } else {
        throw new RunException("Project file [project.latte] is missing or not readable.");
      }
    }

    // Help and the target list need the parsed targets, and a target named after the command runs in its place, so
    // those still parse.
    Command command = runtimeConfiguration.command != null ? COMMANDS.get(runtimeConfiguration.command) : null;
    if (command != null && !command.requiresParsedProject() && !runtimeConfiguration.help &&
        !runtimeConfiguration.listTargets && !definesTarget(projectFile, runtimeConfiguration.command)) {
      command.run(runtimeConfiguration, output, new Project(projectFile.toAbsolutePath().getParent(), output));
      return;
    }

    // Project file exists — parse it
    Project project = projectFileParser.parse(projectFile, runtimeConfiguration);

    if (runtimeConfiguration.help) {
      printHelp(project);
      return;
    } else if (runtimeConfiguration.listTargets) {
      printTargets(project);
      return;
    }

    // If a global command was specified, check if the project overrides it with a target
    if (runtimeConfiguration.command != null) {
      if (project.targets.containsKey(runtimeConfiguration.command)) {
        runtimeConfiguration.args.addFirst(runtimeConfiguration.command);
      } else {
        dispatchCommand(runtimeConfiguration, project);
        return;
      }
    }

    projectRunner.run(project, runtimeConfiguration.args);
  }

  /**
   * Looks for a target by scanning the project file's source rather than compiling it. Any string literal in a
   * {@code target(...)} call's arguments that equals the name counts.
   */
  private static boolean definesTarget(Path projectFile, String name) {
    String source = ProjectFileTools.readProjectFile(projectFile);
    return GroovySourceTools.findMethodCallStringArguments(source, "target").stream()
                            .anyMatch(literal -> literal.value().equals(name));
  }

  private void dispatchCommand(RuntimeConfiguration runtimeConfiguration, Project project) {
    Command command = COMMANDS.get(runtimeConfiguration.command);
    if (command != null) {
      command.run(runtimeConfiguration, output, project);
    }
  }

  private void printHelp(Project project) {
    Main.printHelp(output);
    printTargets(project);
  }

  private void printTargets(Project project) {
    output.infoln("Targets in the project file:");
    output.infoln("");
    project.targets.forEach((name, target) -> {
      output.infoln("  %s: %s", name, target.description != null ? target.description : "No description");
    });
  }
}

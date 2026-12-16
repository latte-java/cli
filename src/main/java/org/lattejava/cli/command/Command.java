/*
 * Copyright (c) 2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.cli.command;

import org.lattejava.cli.domain.Project;
import org.lattejava.cli.runtime.RuntimeConfiguration;
import org.lattejava.output.Output;

/**
 * A built-in global command that can be invoked without a project file.
 *
 * @author Brian Pontarelli
 */
public interface Command {
  /**
   * Whether the command reads the parsed project. Parsing compiles the project file and loads every plugin it uses,
   * which is most of the command's running time and fails if a plugin cannot be loaded. A command that returns false
   * receives a project with only its directory set.
   *
   * @return True if the project file must be parsed before the command runs.
   */
  default boolean requiresParsedProject() {
    return false;
  }

  /**
   * Executes the command.
   *
   * @param configuration The runtime configuration parsed from the CLI arguments.
   * @param output        The output for user interaction and logging.
   * @param project       The project, or null if no project file exists. It is parsed only if
   *                      {@link #requiresParsedProject()} returns true.
   */
  void run(RuntimeConfiguration configuration, Output output, Project project);
}

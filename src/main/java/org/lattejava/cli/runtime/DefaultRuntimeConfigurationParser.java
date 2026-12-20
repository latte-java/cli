/*
 * Copyright (c) 2014-2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.cli.runtime;

import static org.lattejava.cli.runtime.RuntimeConfiguration.DEBUG_SWITCH;

/**
 * Default implementation that uses a simple brute force approach for now.
 *
 * @author Brian Pontarelli
 */
public class DefaultRuntimeConfigurationParser implements RuntimeConfigurationParser {

  /**
   * <p>
   * Parses the command-line arguments. There are currently 4 fixed arguments:
   * </p>
   * <pre>
   *   --noColor = Disables the colorized output of Latte
   *   --debug = Enables debug output
   *   --version = Displays the version
   *   --help = Displays the help message
   *   --listTargets = Lists the build targets
   * </pre>
   * <p>
   * If any other argument starts with {@code --} then it is considered a switch. Switches can optionally have values
   * using the equals sign like this:
   * </p>
   * <pre>
   *   --switch=value
   * </pre>
   * <p>
   * All other arguments are considered targets to execute. With no targets and no command there is nothing to run, so
   * the help is displayed, unless the targets were asked for with {@code --listTargets}.
   * </p>
   * <p>
   * This parser does care about ordering of the arguments at all.
   * </p>
   *
   * @param arguments The CLI arguments.
   * @return The RuntimeConfiguration and never null.
   */
  @Override
  public RuntimeConfiguration parse(String... arguments) {
    RuntimeConfiguration configuration = new RuntimeConfiguration();
    for (String argument : arguments) {
      if (argument.equals("--noColor")) {
        configuration.colorizeOutput = false;
      } else if (argument.equals(DEBUG_SWITCH)) {
        configuration.debug = true;
      } else if (argument.equals("--help")) {
        configuration.help = true;
      } else if (argument.equals("--listTargets")) {
        configuration.listTargets = true;
      } else if (argument.equals("--version")) {
        configuration.printVersion = true;
      } else if (argument.startsWith("--")) {
        int equals = argument.indexOf('=');
        if (equals == -1) {
          configuration.switches.add(argument.substring(2));
        } else {
          configuration.switches.add(argument.substring(2, equals), argument.substring(equals + 1));
        }
      } else if (configuration.command == null && configuration.args.isEmpty() && DefaultRunner.COMMANDS.containsKey(argument)) {
        configuration.command = argument;
      } else {
        configuration.args.add(argument);
      }
    }

    if (configuration.command == null && configuration.args.isEmpty() && !configuration.listTargets) {
      configuration.help = true;
    }

    return configuration;
  }
}

/*
 * Copyright (c) 2026, The Latte Project, All Rights Reserved
 *
 * Licensed under the MIT License (the "License");
 * you may not use this file except in compliance with the License.
 */
package org.lattejava.plugin.file

import org.lattejava.cli.parser.groovy.GroovyTools
import org.lattejava.cli.runtime.RuntimeFailureException

/**
 * Delegate for the execute method's closure. This collects the environment variables for the sub-process.
 *
 * @author Brian Pontarelli
 */
class ExecuteDelegate {
  public static final String ERROR_MESSAGE = "The file plugin [execute] method's [env] element must be called like this:\n\n" +
      "  file.execute(cmd: \"foo.sh\") {\n" +
      "    env(name: \"FILE\", value: \"bar.txt\")\n" +
      "  }"

  public final Map<String, String> environment = new LinkedHashMap<>()

  /**
   * Adds an environment variable to the sub-process. This overrides a variable of the same name that the sub-process
   * would otherwise inherit:
   *
   * <pre>
   *   env(name: "FILE", value: "bar.txt")
   * </pre>
   *
   * @param attributes The named attributes (name and value are required).
   */
  void env(Map<String, Object> attributes) {
    if (!GroovyTools.attributesValid(attributes, ["name", "value"], ["name", "value"], ["name": String.class, "value": String.class])) {
      throw new RuntimeFailureException(ERROR_MESSAGE)
    }

    environment.put(attributes["name"].toString(), attributes["value"].toString())
  }
}

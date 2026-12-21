/*
 * Copyright (c) 2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.test.internal;

/**
 * Fixture class in a package the module does not export. JavaDoc must leave it out of the module's documentation.
 *
 * @author Brian Pontarelli
 */
public class Helper {
  /**
   * Returns a greeting.
   *
   * @return The greeting.
   */
  public static String greeting() {
    return "Hello";
  }
}

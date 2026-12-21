/*
 * Copyright (c) 2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.test;

/**
 * Fixture class that uses the {@code PointBuilder} class the record-builder annotation processor generates. JavaDoc
 * can only resolve that class when the generated source directory is included.
 *
 * @author Brian Pontarelli
 */
public class Points {
  /**
   * Creates a point at the origin.
   *
   * @return The point.
   */
  public static Point origin() {
    return builder().x(0).y(0).build();
  }

  /**
   * Creates a builder for points.
   *
   * @return The builder.
   */
  public static PointBuilder builder() {
    return PointBuilder.builder();
  }
}

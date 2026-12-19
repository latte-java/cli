/*
 * Copyright (c) 2001-2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.net;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import org.lattejava.BaseUnitTest;
import org.lattejava.security.Algorithm;
import org.lattejava.security.Checksum;
import org.lattejava.security.ChecksumException;
import org.testng.annotations.Test;

import com.sun.net.httpserver.HttpServer;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.fail;

/**
 * The net tools test.
 */
public class NetToolsTest extends BaseUnitTest {
  @Test
  public void basicAuthentication() throws Exception {
    // Use case: Downloads and uploads send the same credentials, a missing password is sent as an empty one, and nothing
    // is sent without a username.
    List<String> headers = new ArrayList<>();
    HttpServer authServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    authServer.createContext("/", exchange -> {
      headers.add(exchange.getRequestHeaders().getFirst("Authorization"));
      exchange.getRequestBody().readAllBytes();
      exchange.sendResponseHeaders(200, -1);
      exchange.close();
    });
    authServer.start();

    try {
      URI uri = URI.create("http://localhost:" + authServer.getAddress().getPort() + "/file");
      for (String[] credentials : new String[][]{{"User", "Pass"}, {"User", null}, {null, null}}) {
        NetTools.downloadToPath(uri, credentials[0], credentials[1], null);
        NetTools.upload(uri, credentials[0], credentials[1], new byte[]{1});
      }
    } finally {
      authServer.stop(0);
    }

    List<String> expected = new ArrayList<>();
    for (String credentials : new String[]{"User:Pass", "User:"}) {
      String header = "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
      expected.addAll(List.of(header, header));
    }
    expected.add(null);
    expected.add(null);
    assertEquals(headers, expected);
  }

  @Test
  public void build() throws URISyntaxException {
    URI uri = NetTools.build("http://www.example.com", "org/apache/commons", "common-collections", "3.0", "commons-collections-3.0.jar");
    assertEquals(uri.toString(), "http://www.example.com/org/apache/commons/common-collections/3.0/commons-collections-3.0.jar");

    uri = NetTools.build("http://www.example.com/", "org/apache/commons", "common-collections", "3.0", "commons-collections-3.0.jar");
    assertEquals(uri.toString(), "http://www.example.com/org/apache/commons/common-collections/3.0/commons-collections-3.0.jar");

    uri = NetTools.build("http://www.example.com/", "/org/apache/commons/", "common-collections", "3.0", "commons-collections-3.0.jar");
    assertEquals(uri.toString(), "http://www.example.com/org/apache/commons/common-collections/3.0/commons-collections-3.0.jar");
  }

  @Test
  public void downloadToFile() throws Exception {
    Path path = NetTools.downloadToPath(new URI("http://localhost:7042/src/test/java/org/lattejava/net/TestFile.txt"), null, null, null);
    String result = new String(Files.readAllBytes(path), "UTF-8");
    assertEquals(result.trim(), "This file is a test file for copying and writing and such.");
  }

  @Test
  public void downloadToFileFromFile() throws Exception {
    var fileURI = projectDir.resolve("src/test/java/org/lattejava/net/TestFile.txt")
                            .toUri();
    Path path = NetTools.downloadToPath(fileURI, null, null, null);
    String result = new String(Files.readAllBytes(path), "UTF-8");
    assertEquals(result.trim(), "This file is a test file for copying and writing and such.");
  }

  @Test
  public void downloadToFileWithChecksum() throws Exception {
    Checksum checksum = Checksum.forBytes(Files.readAllBytes(projectDir.resolve("src/test/java/org/lattejava/net/TestFile.txt")), Algorithm.SHA256);
    Path path = NetTools.downloadToPath(new URI("http://localhost:7042/src/test/java/org/lattejava/net/TestFile.txt"), null, null, checksum);
    String result = new String(Files.readAllBytes(path), "UTF-8");
    assertEquals(result.trim(), "This file is a test file for copying and writing and such.");
  }

  @Test
  public void downloadToFileWithChecksumFailure() throws Exception {
    Checksum checksum = new Checksum("0".repeat(64), new byte[32], Algorithm.SHA256);
    try {
      NetTools.downloadToPath(new URI("http://localhost:7042/src/test/java/org/lattejava/net/TestFile.txt"), null, null, checksum);
      fail("Should have failed");
    } catch (ChecksumException e) {
      // Expected
    }
  }

  @Test
  public void downloadToFileWithUsernameAndPassword() throws Exception {
    HttpServer authServer = makeFileServer(7043, "User", "Pass");

    try {
      Path path = NetTools.downloadToPath(new URI("http://localhost:7043/src/test/java/org/lattejava/net/TestFile.txt"), "User", "Pass", null);
      String result = new String(Files.readAllBytes(path), "UTF-8");
      assertEquals(result.trim(), "This file is a test file for copying and writing and such.");
    } finally {
      authServer.stop(0);
    }
  }
}

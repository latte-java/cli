/*
 * Copyright (c) 2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.dep.workflow.process;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.lattejava.BaseUnitTest;
import org.lattejava.cli.auth.CredentialStore;
import org.lattejava.cli.auth.Tokens;
import org.lattejava.cli.domain.Project;
import org.lattejava.dep.domain.ResolvableItem;
import org.lattejava.dep.workflow.PublishWorkflow;
import org.lattejava.output.SystemOutOutput;
import org.testng.annotations.Test;

import com.sun.net.httpserver.HttpServer;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;
import static org.testng.Assert.fail;

/**
 * Tests the LatteProcess against a stub publish API and a stub presigned-URL target, using a temporary configuration
 * file for the stored tokens.
 *
 * @author Brian Pontarelli
 */
public class LatteProcessTest extends BaseUnitTest {
  private final SystemOutOutput output = new SystemOutOutput(false);

  @Test
  public void fetchReturnsNull() throws Exception {
    Path configFile = Files.createTempDirectory("latte-process-test").resolve("config.properties");
    LatteProcess process = new LatteProcess(output, "http://localhost:8920", null, configFile,
        new PublishAPIClient("http://localhost:8920", HttpClient.newHttpClient()));

    ResolvableItem item = new ResolvableItem("org.example", "myproject", "myproject", "1.0.0", "myproject-1.0.0.jar");
    assertNull(process.fetch(item, new PublishWorkflow()));
  }

  @Test
  public void publishFailsWhenNotLoggedIn() throws Exception {
    Path configFile = Files.createTempDirectory("latte-process-test").resolve("config.properties");
    LatteProcess process = new LatteProcess(output, "http://localhost:8921", null, configFile,
        new PublishAPIClient("http://localhost:8921", HttpClient.newHttpClient()));

    Path artifact = Files.createTempFile("latte-artifact", ".jar");
    Files.writeString(artifact, "artifact-bytes");
    ResolvableItem item = new ResolvableItem("org.example", "myproject", "myproject", "1.0.0", "myproject-1.0.0.jar");

    try {
      process.publish(new FetchResult(artifact, ItemSource.LATTE, item));
      fail("Should have thrown");
    } catch (ProcessFailureException e) {
      assertTrue(e.getMessage().contains("latte login"), e.getMessage());
    }
  }

  @Test
  public void publishUploadsBytesAndPersistsRefreshedTokens() throws Exception {
    Path configFile = Files.createTempDirectory("latte-process-test").resolve("config.properties");
    new CredentialStore(configFile).store(new Tokens("AT", "RT"));

    Path artifact = Files.createTempFile("latte-artifact", ".jar");
    Files.writeString(artifact, "artifact-bytes");

    AtomicReference<String> requestedKey = new AtomicReference<>();
    AtomicReference<byte[]> uploaded = new AtomicReference<>();

    HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 8922), 0);
    server.createContext("/api/v1/publish/org.example", exchange -> {
      requestedKey.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      exchange.getResponseHeaders().add("X-Access-Token", "new-AT");
      exchange.getResponseHeaders().add("X-Refresh-Token", "new-RT");
      byte[] body = "{\"url\":\"http://localhost:8922/upload\"}".getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.getResponseBody().close();
    });
    server.createContext("/upload", exchange -> {
      uploaded.set(exchange.getRequestBody().readAllBytes());
      exchange.sendResponseHeaders(200, -1);
      exchange.getResponseBody().close();
    });
    server.start();

    try {
      LatteProcess process = new LatteProcess(output, "http://localhost:8922", null, configFile,
          new PublishAPIClient("http://localhost:8922", HttpClient.newHttpClient()));
      ResolvableItem item = new ResolvableItem("org.example", "myproject", "myproject", "1.0.0", "myproject-1.0.0.jar");

      Path result = process.publish(new FetchResult(artifact, ItemSource.LATTE, item));

      assertNull(result);
      assertEquals(new String(uploaded.get(), StandardCharsets.UTF_8), "artifact-bytes");
      assertTrue(requestedKey.get().replace("\\/", "/").contains("org/example/myproject/1.0.0/myproject-1.0.0.jar"), requestedKey.get());

      Tokens persisted = new CredentialStore(configFile).load();
      assertEquals(persisted.accessToken(), "new-AT");
      assertEquals(persisted.refreshToken(), "new-RT");
    } finally {
      server.stop(0);
    }
  }

  @Test
  public void publish_existing() throws Exception {
    // Use case: A file that is already in the repository isn't uploaded again, and neither is its checksum. Both
    // are uploaded when the file is missing.
    Path configFile = Files.createTempDirectory("latte-process-test").resolve("config.properties");
    new CredentialStore(configFile).store(new Tokens("AT", "RT"));
    Path artifact = Files.createTempFile("latte-artifact", ".jar");
    Files.writeString(artifact, "artifact-bytes");

    var uploads = new AtomicInteger();
    HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 8922), 0);
    server.createContext("/repository/", exchange -> {
      String name = exchange.getRequestURI().getPath().substring("/repository/org/example/myproject/1.0.0/".length());
      exchange.sendResponseHeaders(name.equals("myproject-1.0.0.jar") ? 200 : name.equals("unclear.jar") ? 500 : 404, -1);
      exchange.close();
    });
    server.createContext("/api/v1/publish/org.example", exchange -> {
      byte[] body = """
          {"url": "http://localhost:8922/upload"}""".getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.createContext("/upload", exchange -> {
      uploads.incrementAndGet();
      exchange.sendResponseHeaders(200, -1);
      exchange.close();
    });
    server.start();

    try {
      LatteProcess process = new LatteProcess(output, "http://localhost:8922", "http://localhost:8922/repository", configFile,
          new PublishAPIClient("http://localhost:8922", HttpClient.newHttpClient()));

      // The JAR exists
      for (String name : List.of("myproject-1.0.0.jar.sha256", "myproject-1.0.0.jar")) {
        process.publish(new FetchResult(artifact, ItemSource.LATTE, new ResolvableItem("org.example", "myproject", "myproject", "1.0.0", name)));
      }
      assertEquals(uploads.get(), 0);

      // The source JAR doesn't
      for (String name : List.of("myproject-1.0.0-src.jar.sha256", "myproject-1.0.0-src.jar")) {
        process.publish(new FetchResult(artifact, ItemSource.LATTE, new ResolvableItem("org.example", "myproject", "myproject", "1.0.0", name)));
      }
      assertEquals(uploads.get(), 2);

      // An unclear answer stops the release instead of replacing a published file
      ProcessFailureException e = expectThrows(ProcessFailureException.class, () -> process.publish(
          new FetchResult(artifact, ItemSource.LATTE, new ResolvableItem("org.example", "myproject", "myproject", "1.0.0", "unclear.jar"))));
      assertTrue(e.getMessage().endsWith("The response was HTTP status [500]"), e.getMessage());
      assertEquals(uploads.get(), 2);
    } finally {
      server.stop(0);
    }
  }

  @Test
  public void verifyPublishReadinessFailsWhenNotLoggedIn() throws Exception {
    Path configFile = Files.createTempDirectory("latte-process-test").resolve("config.properties");
    LatteProcess process = new LatteProcess(output, "http://localhost:8940", null, configFile,
        new PublishAPIClient("http://localhost:8940", HttpClient.newHttpClient()));

    Project project = new Project(Paths.get(""), output);
    project.group = "org.example";

    PublishReadiness readiness = process.verifyPublishReadiness(project);

    assertFalse(readiness.ready());
    assertTrue(readiness.message().contains("latte login"), readiness.message());
  }

  @Test
  public void verifyPublishReadinessReadyWhenPermitted() throws Exception {
    Path configFile = Files.createTempDirectory("latte-process-test").resolve("config.properties");
    new CredentialStore(configFile).store(new Tokens("AT", "RT"));

    HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 8941), 0);
    server.createContext("/api/v1/publish/org.example", exchange -> {
      exchange.sendResponseHeaders(200, -1);
      exchange.getResponseBody().close();
    });
    server.start();

    try {
      LatteProcess process = new LatteProcess(output, "http://localhost:8941", null, configFile,
          new PublishAPIClient("http://localhost:8941", HttpClient.newHttpClient()));

      Project project = new Project(Paths.get(""), output);
      project.group = "org.example";

      PublishReadiness readiness = process.verifyPublishReadiness(project);

      assertTrue(readiness.ready());
    } finally {
      server.stop(0);
    }
  }

  @Test
  public void verifyPublishReadinessNotReadyWhenForbiddenAndPersistsRefreshedTokens() throws Exception {
    Path configFile = Files.createTempDirectory("latte-process-test").resolve("config.properties");
    new CredentialStore(configFile).store(new Tokens("AT", "RT"));

    HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 8942), 0);
    server.createContext("/api/v1/publish/org.example", exchange -> {
      exchange.getResponseHeaders().add("X-Access-Token", "new-AT");
      exchange.getResponseHeaders().add("X-Refresh-Token", "new-RT");
      exchange.sendResponseHeaders(403, -1);
      exchange.getResponseBody().close();
    });
    server.start();

    try {
      LatteProcess process = new LatteProcess(output, "http://localhost:8942", null, configFile,
          new PublishAPIClient("http://localhost:8942", HttpClient.newHttpClient()));

      Project project = new Project(Paths.get(""), output);
      project.group = "org.example";

      PublishReadiness readiness = process.verifyPublishReadiness(project);

      assertFalse(readiness.ready());
      assertTrue(readiness.message().contains("org.example"), readiness.message());

      Tokens persisted = new CredentialStore(configFile).load();
      assertEquals(persisted.accessToken(), "new-AT");
      assertEquals(persisted.refreshToken(), "new-RT");
    } finally {
      server.stop(0);
    }
  }
}

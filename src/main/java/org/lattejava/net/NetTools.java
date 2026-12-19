/*
 * Copyright (c) 2001-2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.net;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLConnection;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpClient.Redirect;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;

import org.lattejava.security.Checksum;
import org.lattejava.security.ChecksumException;
import org.lattejava.security.ChecksumTools;

/**
 * This class provides toolkit methods for helping work with URLs and URIs and other network classes.
 *
 * @author Brian Pontarelli
 */
public class NetTools {
  // better to not constantly instantiate new clients
  private static final HttpClient httpClient = HttpClient.newBuilder()
                                                         .connectTimeout(Duration.ofMillis(10_000))
                                                         .followRedirects(Redirect.NORMAL)
                                                         .build();

  /**
   * Builds a URI from the given parts. These are concatenated together with slashes, depending on the endings of each.
   *
   * @param parts The parts
   * @return The URI.
   */
  public static URI build(String... parts) {
    StringBuilder build = new StringBuilder(parts[0]);
    for (int i = 1; i < parts.length; i++) {
      boolean endSlash = build.charAt(build.length() - 1) == '/';
      boolean startSlash = parts[i].startsWith("/");
      if (!endSlash && !startSlash) {
        build.append("/");
      }

      String part = parts[i];
      if (endSlash && startSlash) {
        part = parts[i].substring(1);
      }

      boolean first = true;
      String[] splits = part.split("/");
      for (String split : splits) {
        if (!first) {
          build.append("/");
        } else {
          first = false;
        }

        build.append(URLEncoder.encode(split, StandardCharsets.UTF_8));
      }
    }

    return URI.create(build.toString());
  }

  /**
   * Downloads the resource given.
   *
   * @param uri      The resource.
   * @param username (Optional) The username that might be used to connect to the resource.
   * @param password (Optional) The password that might be used to connect to the resource.
   * @param checksum (Optional) The Checksum of the resource (to verify).
   * @return A temp file that stores the resource or null if the given URI doesn't exist.
   * @throws IOException       If the resource could not be downloaded.
   * @throws ChecksumException If the file was downloaded but doesn't match the checksum.
   */
  public static Path downloadToPath(URI uri, String username, String password, Checksum checksum) throws IOException, ChecksumException {
    return uri.getScheme().startsWith("http")
        ? fetchViaHttp(uri, username, password, checksum)
        : fetchFile(uri, checksum);
  }

  /**
   * Uploads the given bytes to the given URI using an HTTP PUT.
   *
   * @param uri      The URI to upload to.
   * @param username (Optional) The username that might be used to connect to the resource.
   * @param password (Optional) The password that might be used to connect to the resource.
   * @param bytes    The bytes to upload.
   * @throws IOException If the upload failed or the server responded with anything other than a 2xx status code.
   */
  public static void upload(URI uri, String username, String password, byte[] bytes) throws IOException {
    var requestBuilder = HttpRequest.newBuilder()
                                    .uri(uri)
                                    .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
                                    .timeout(Duration.ofMinutes(5));
    addBasicAuthentication(requestBuilder, username, password);

    HttpResponse<String> response;
    try {
      response = httpClient.send(requestBuilder.build(), BodyHandlers.ofString());
    } catch (IOException e) {
      throw new IOException("Failed to upload to [" + uri + "]. Reason [" + e.getMessage() + "]", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("The upload to [" + uri + "] was interrupted", e);
    }

    if (response.statusCode() / 100 != 2) {
      throw new IOException("Failed to upload to [" + uri + "]. The server responded with HTTP status [" + response.statusCode() + "] and body [" + response.body() + "]");
    }
  }

  private static void addBasicAuthentication(HttpRequest.Builder requestBuilder, String username, String password) {
    if (username == null) {
      return;
    }

    String credentials = username + ":" + (password != null ? password : "");
    requestBuilder.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
  }

  private static Path fetchFile(URI uri, Checksum checksum) throws IOException {
    URLConnection uc = uri.toURL().openConnection();
    uc.setConnectTimeout(4_000);
    uc.setReadTimeout(10_000);
    uc.setDoInput(true);
    uc.setDoOutput(false);
    uc.connect();
    return writeToTempFile(uc.getInputStream(), checksum);
  }

  private static Path fetchViaHttp(URI uri, String username, String password, Checksum checksum) throws IOException {
    var requestBuilder = HttpRequest.newBuilder()
                                    .uri(uri)
                                    .GET()
                                    .timeout(Duration.ofMillis(10_000));
    addBasicAuthentication(requestBuilder, username, password);

    HttpResponse<InputStream> response;
    try {
      response = httpClient.send(requestBuilder.build(), BodyHandlers.ofInputStream());
    } catch (InterruptedException | IOException e) {
      throw new IOException("Failed to download [" + uri + "] Reason [" + e.getMessage() + "]", e);
    }

    int result = response.statusCode();
    if (result != 200 && result != 404 && result != 410) {
      throw new IOException("HTTP sent an unexpected response code [" + result + "]");
    } else if (result == 404 || result == 410) {
      return null;
    }

    return writeToTempFile(response.body(), checksum);
  }

  private static Path writeToTempFile(InputStream response, Checksum checksum) throws IOException {
    File file = File.createTempFile("latte-net-tools", "download");
    file.deleteOnExit();

    try (InputStream is = response; FileOutputStream os = new FileOutputStream(file)) {
      ChecksumTools.write(is, os, checksum);
      os.flush();
    }

    return file.toPath();
  }
}

/*
 * Copyright (c) 2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.dep.workflow.process;

import module java.base;
import module java.net.http;

import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;
import org.lattejava.output.Output;

/**
 * Talks to the Publisher API of the Maven Central Portal.
 *
 * @author Brian Pontarelli
 */
public class MavenCentralAPIClient {
  public static final String PORTAL_URL = "https://central.sonatype.com/publishing/deployments";

  private final String apiURL;
  private final HttpClient httpClient;
  private final Output output;
  private final Duration pollInterval;
  private final Duration pollTimeout;

  /**
   * Creates a new MavenCentralAPIClient.
   *
   * @param output       The output for logging.
   * @param apiURL       The base URL of the Publisher API.
   * @param httpClient   The HTTP client used for all requests.
   * @param pollInterval The time to wait between two status requests.
   * @param pollTimeout  The total time to wait for a deployment.
   */
  public MavenCentralAPIClient(Output output, String apiURL, HttpClient httpClient, Duration pollInterval, Duration pollTimeout) {
    this.output = output;
    this.apiURL = apiURL;
    this.httpClient = httpClient;
    this.pollInterval = pollInterval;
    this.pollTimeout = pollTimeout;
  }

  private static String describeErrors(JSONObject status) {
    if (!(status.get("errors") instanceof JSONObject errors) || errors.isEmpty()) {
      return "Maven Central didn't provide any errors.";
    }

    StringBuilder build = new StringBuilder();
    for (Object component : errors.keySet()) {
      build.append("\n  ").append(component);
      Object messages = errors.get(component);
      for (Object message : messages instanceof List<?> list ? list : List.of(String.valueOf(messages))) {
        build.append("\n    - ").append(message);
      }
    }

    return build.toString();
  }

  /**
   * Determines if a version has already been published.
   *
   * @param credentials The credentials.
   * @param group       The Maven group ID.
   * @param name        The Maven artifact ID.
   * @param version     The version.
   * @return True if the version exists on Maven Central.
   * @throws ProcessFailureException If Maven Central didn't answer the question.
   */
  public boolean isPublished(Credentials credentials, String group, String name, String version) {
    HttpRequest request = request(credentials, "/published?namespace=" + encode(group) + "&name=" + encode(name) + "&version=" + encode(version))
        .timeout(Duration.ofSeconds(30))
        .GET()
        .build();

    HttpResponse<String> response;
    try {
      response = send(request);
    } catch (IOException e) {
      throw new ProcessFailureException("Unable to ask Maven Central if the version [" + version + "] exists. Message was [" + e.getMessage() + "]", e);
    }

    if (response.statusCode() == 200) {
      try {
        if (new JSONParser().parse(response.body()) instanceof JSONObject json && json.get("published") instanceof Boolean published) {
          return published;
        }
      } catch (ParseException e) {
        // Handled below
      }
    }

    throw new ProcessFailureException("Unable to ask Maven Central if the version [" + version + "] exists. Check that your Portal token is valid. The response was HTTP status [" + response.statusCode() + "] and body [" + response.body() + "]");
  }

  /**
   * Uploads a bundle that Maven Central publishes automatically if it is valid. This must never be retried because each
   * call can create another deployment.
   *
   * @param credentials The credentials.
   * @param bundle      The ZIP file.
   * @return The deployment ID.
   * @throws ProcessFailureException If the upload failed.
   */
  public String upload(Credentials credentials, Path bundle) {
    String checkPortal = "Maven Central might still publish the release. Check [" + PORTAL_URL + "] before you release again.";
    String boundary = "latte-" + UUID.randomUUID();
    HttpResponse<String> response;
    try {
      String header = "--" + boundary + "\r\n" +
          "Content-Disposition: form-data; name=\"bundle\"; filename=\"" + bundle.getFileName() + "\"\r\n" +
          "Content-Type: application/octet-stream\r\n\r\n";
      response = send(request(credentials, "/upload?publishingType=AUTOMATIC")
          .header("Content-Type", "multipart/form-data; boundary=" + boundary)
          .timeout(Duration.ofMinutes(10))
          .POST(HttpRequest.BodyPublishers.concat(
              HttpRequest.BodyPublishers.ofString(header),
              HttpRequest.BodyPublishers.ofFile(bundle),
              HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")
          ))
          .build());
    } catch (IOException e) {
      throw new ProcessFailureException("The upload to Maven Central failed. Message was [" + e.getMessage() + "]. " + checkPortal, e);
    }

    String details = "The response was HTTP status [" + response.statusCode() + "] and body [" + response.body() + "].";
    if (response.statusCode() / 100 == 4) {
      throw new ProcessFailureException("Maven Central rejected the upload and nothing was published. " + details);
    } else if (response.statusCode() / 100 != 2 || response.body().isBlank()) {
      throw new ProcessFailureException("The upload to Maven Central failed. " + details + " " + checkPortal);
    }

    return response.body().trim();
  }

  /**
   * Waits until Maven Central has accepted the deployment and is publishing it.
   *
   * @param credentials  The credentials.
   * @param deploymentId The deployment ID.
   * @throws ProcessFailureException If the deployment failed or wasn't accepted in time.
   */
  public void waitUntilPublishing(Credentials credentials, String deploymentId) {
    long deadline = System.nanoTime() + pollTimeout.toNanos();
    String last = "none";
    while (System.nanoTime() < deadline) {
      try {
        HttpResponse<String> response = send(request(credentials, "/status?id=" + encode(deploymentId))
            .timeout(Duration.ofSeconds(30))
            .POST(HttpRequest.BodyPublishers.noBody())
            .build());
        int code = response.statusCode();
        if (code == 200 && new JSONParser().parse(response.body()) instanceof JSONObject status) {
          last = String.valueOf(status.get("deploymentState"));
          if (last.equals("PUBLISHING") || last.equals("PUBLISHED")) {
            return;
          } else if (last.equals("FAILED")) {
            throw new ProcessFailureException("Maven Central rejected the deployment [" + deploymentId + "] and nothing was published. The errors are: " + describeErrors(status));
          }
        } else if (code != 200 && code != 401 && code != 404 && code != 429 && code / 100 != 5) {
          throw new ProcessFailureException("Unable to get the status of the Maven Central deployment [" + deploymentId + "]. The response was HTTP status [" +
              code + "] and body [" + response.body() + "]. Check [" + PORTAL_URL + "] before you release again.");
        } else {
          last = "HTTP status " + code;
        }
      } catch (IOException | ParseException e) {
        // These are often temporary, and the deployment continues without us
        last = e.toString();
      }

      output.debugln("Maven Central deployment [%s] is not done. The last status was [%s]", deploymentId, last);
      sleep(deploymentId);
    }

    throw new ProcessFailureException("Maven Central didn't finish the deployment [" + deploymentId + "] within [" + pollTimeout.toMinutes() + "] minutes. The last status was [" +
        last + "]. It might still be published. Check [" + PORTAL_URL + "] before you release again.");
  }

  private String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private HttpRequest.Builder request(Credentials credentials, String path) {
    String token = Base64.getEncoder().encodeToString((credentials.username() + ":" + credentials.password()).getBytes(StandardCharsets.UTF_8));
    return HttpRequest.newBuilder()
                      .uri(URI.create(apiURL + path))
                      .header("Authorization", "Bearer " + token);
  }

  private HttpResponse<String> send(HttpRequest request) throws IOException {
    try {
      return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ProcessFailureException("The request to Maven Central was interrupted. Check [" + PORTAL_URL + "] before you release again.", e);
    }
  }

  private void sleep(String deploymentId) {
    try {
      Thread.sleep(pollInterval);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ProcessFailureException("Waiting for the Maven Central deployment [" + deploymentId + "] was interrupted. Check [" + PORTAL_URL + "] before you release again.", e);
    }
  }

  /**
   * A Portal token.
   *
   * @param username The username of the token.
   * @param password The password of the token.
   */
  public record Credentials(String username, String password) {
  }
}

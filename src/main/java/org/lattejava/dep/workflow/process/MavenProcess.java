/*
 * Copyright (c) 2022-2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.dep.workflow.process;

import module java.base;
import module java.xml;

import org.lattejava.cli.domain.*;
import org.lattejava.dep.domain.*;
import org.lattejava.dep.maven.*;
import org.lattejava.net.*;
import org.lattejava.output.*;
import org.lattejava.security.*;

/**
 * This class is a workflow process that downloads artifacts from a Maven repository via HTTP and publishes releases to
 * one.
 * <p>
 * Maven's URL scheme is
 * <p>
 * <b>domain</b>/<b>group</b>/<b>project</b>/<b>version</b>/<b>name</b>-<b>version</b>.<b>type</b>
 * <p>
 * Publishing only works for a release, where {@link #verifyPublishReadiness} is called first, and only if the project
 * has a {@code pom.xml} file. When the main JAR is published, this publishes it along with the source JAR, JavaDoc JAR
 * and POM, which all exist by then. Everything else that Latte publishes is ignored because a POM describes a single
 * artifact.
 *
 * @author Brian Pontarelli
 */
public class MavenProcess extends URLProcess {
  /**
   * The project being released. This is null until {@link #verifyPublishReadiness} has passed.
   */
  protected Project project;

  private boolean skipped;

  public MavenProcess(Output output, String url, String username, String password) {
    super(output, url, username, password, ItemSource.MAVEN);
  }

  protected static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }

  /**
   * @return The path of the JavaDoc JAR that the Java plugin builds.
   */
  protected static Path javaDocJAR(Project project) {
    return project.directory.resolve("build/jars/" + project.name + "-" + project.version + "-javadoc.jar");
  }

  /**
   * @return The publication of the project's main JAR, or null if the project doesn't publish it.
   */
  protected static Publication mainPublication(Project project) {
    ArtifactID main = project.toArtifact().id;
    return project.publications.allPublications()
                               .stream()
                               .filter(publication -> publication.artifact.id.equals(main))
                               .findFirst()
                               .orElse(null);
  }

  private static Element findOrAddChild(Element parent, String name) {
    Element child = MavenTools.firstChild(parent, name);
    if (child == null) {
      child = parent.getOwnerDocument().createElement(name);
      parent.appendChild(child);
    }

    return child;
  }

  private static DocumentBuilder newDocumentBuilder() throws ParserConfigurationException {
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    return factory.newDocumentBuilder();
  }

  @Override
  public Path publish(FetchResult fetchResult) throws ProcessFailureException {
    if (skipped) {
      return null;
    }

    if (project == null) {
      throw new ProcessFailureException("The process [MavenProcess] can only publish a release. Use it in the [publishWorkflow] of the project and not in the [publish] section of the [workflow].");
    }

    String mainJAR = project.toArtifact().getArtifactFile();
    if (!fetchResult.item().item.equals(mainJAR)) {
      return null;
    }

    store(mainJAR, fetchResult.file());

    String prefix = project.name + "-" + project.version;
    Path sourceJAR = mainPublication(project).sourceFile;
    if (sourceJAR != null) {
      store(prefix + "-sources.jar", sourceJAR);
    }

    Path javaDocJAR = javaDocJAR(project);
    if (Files.isRegularFile(javaDocJAR)) {
      store(prefix + "-javadoc.jar", javaDocJAR);
    }

    store(prefix + ".pom", project.directory.resolve("pom.xml"));
    finish();
    return null;
  }

  @Override
  public String toString() {
    return "Maven(" + url + ")";
  }

  @Override
  public PublishReadiness verifyPublishReadiness(Project project) {
    this.project = null;

    Path pomFile = project.directory.resolve("pom.xml");
    skipped = !Files.isRegularFile(pomFile);
    if (skipped) {
      output.infoln("Skipping [%s] because the project doesn't have a [pom.xml] file", this);
      return PublishReadiness.READY;
    }

    Element pom;
    try {
      pom = newDocumentBuilder().parse(pomFile.toFile()).getDocumentElement();
    } catch (IOException | ParserConfigurationException | SAXException e) {
      return PublishReadiness.notReady("Unable to read the [pom.xml] file. Message was [" + e.getMessage() + "]");
    }

    String problem = validatePOM(project, pom);
    if (problem != null) {
      return PublishReadiness.notReady(problem);
    }

    this.project = project;
    return PublishReadiness.READY;
  }

  /**
   * Looks for a missing username or password.
   *
   * @return The problem or null if there isn't one.
   */
  protected String findCredentialsProblem() {
    if (isBlank(username) || isBlank(password)) {
      return "The username and password for [" + this + "] are not set. Set them on the process like this:\n\n" +
          "  maven(url: \"" + url + "\", username: \"...\", password: \"...\")";
    }

    return null;
  }

  /**
   * Looks for anything that would prevent the project from being published.
   *
   * @param project The project being released.
   * @param pom     The root element of the project's POM.
   * @return The problem or null if there isn't one.
   */
  protected String validatePOM(Project project, Element pom) {
    String problem = findPOMMismatch(pom, "groupId", project.group);
    if (problem == null) {
      problem = findPOMMismatch(pom, "artifactId", project.name);
    }
    if (problem == null) {
      problem = findPOMMismatch(pom, "version", project.version.toString());
    }
    if (problem == null) {
      problem = findPublicationsProblem(project);
    }
    if (problem == null) {
      problem = findCredentialsProblem();
    }

    return problem;
  }

  /**
   * Finishes the release after all the files have been stored. This updates the repository's list of versions.
   */
  protected void finish() {
    URI uri = NetTools.build(url, project.group.replace('.', '/'), project.name, "maven-metadata.xml");
    try {
      Path existing = NetTools.downloadToPath(uri, username, password, null);
      upload(uri, updateMetaData(existing));
    } catch (IOException | ParserConfigurationException | SAXException | TransformerException e) {
      throw new ProcessFailureException("Unable to update the Maven metadata [" + uri + "]. Message was [" + e.getMessage() + "]", e);
    }
  }

  @Override
  protected List<Algorithm> getChecksumAlgorithms() {
    return List.of(Algorithm.SHA1, Algorithm.MD5);
  }

  /**
   * Stores a single file of the release.
   *
   * @param fileName The Maven name of the file.
   * @param file     The file.
   */
  protected void store(String fileName, Path file) {
    URI uri = NetTools.build(url, project.group.replace('.', '/'), project.name, project.version.toString(), fileName);
    try {
      upload(uri, Files.readAllBytes(file));
    } catch (IOException e) {
      throw new ProcessFailureException("Unable to publish the file [" + file + "]. Message was [" + e.getMessage() + "]", e);
    }

    output.infoln("Published [%s]", uri);
  }

  private String findPOMMismatch(Element pom, String name, String expected) {
    String actual = MavenTools.childText(pom, name);
    if (expected.equals(actual)) {
      return null;
    }

    return "The [" + name + "] in the [pom.xml] file is [" + actual + "] but the project uses [" + expected + "]. Update the file using the [pom] plugin and commit it.";
  }

  private String findPublicationsProblem(Project project) {
    ArtifactID main = project.toArtifact().id;
    if (mainPublication(project) == null) {
      return "The project doesn't publish the main JAR [" + main + "], which [" + this + "] requires.";
    }

    ArtifactID test = new ArtifactID(project.group, project.name, project.name + "-test", "jar");
    for (Publication publication : project.publications.allPublications()) {
      if (!publication.artifact.id.equals(main) && !publication.artifact.id.equals(test)) {
        return "The publication [" + publication.artifact + "] can't be published to [" + this + "]. A Maven project can only publish its main JAR.";
      }
    }

    return null;
  }

  private byte[] updateMetaData(Path existing) throws IOException, ParserConfigurationException, SAXException, TransformerException {
    DocumentBuilder builder = newDocumentBuilder();
    Document document = existing != null ? builder.parse(existing.toFile()) : builder.newDocument();
    if (existing == null) {
      document.appendChild(document.createElement("metadata"));
    }

    String version = project.version.toString();
    Element metaData = document.getDocumentElement();
    findOrAddChild(metaData, "groupId").setTextContent(project.group);
    findOrAddChild(metaData, "artifactId").setTextContent(project.name);
    Element versioning = findOrAddChild(metaData, "versioning");
    findOrAddChild(versioning, "latest").setTextContent(version);
    findOrAddChild(versioning, "release").setTextContent(version);

    Element versions = findOrAddChild(versioning, "versions");
    boolean listed = false;
    for (Node node = versions.getFirstChild(); node != null; node = node.getNextSibling()) {
      listed |= node.getTextContent().trim().equals(version);
    }
    if (!listed) {
      versions.appendChild(document.createElement("version")).setTextContent(version);
    }

    String now = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC).format(Instant.now());
    findOrAddChild(versioning, "lastUpdated").setTextContent(now);

    ByteArrayOutputStream result = new ByteArrayOutputStream();
    TransformerFactory.newInstance().newTransformer().transform(new DOMSource(document), new StreamResult(result));
    return result.toByteArray();
  }

  private void upload(URI uri, byte[] bytes) throws IOException {
    NetTools.upload(uri, username, password, bytes);
    for (Algorithm algorithm : List.of(Algorithm.MD5, Algorithm.SHA1)) {
      byte[] sum = Checksum.forBytes(bytes, algorithm).sum.getBytes(StandardCharsets.UTF_8);
      NetTools.upload(URI.create(uri + algorithm.extension), username, password, sum);
    }
  }
}

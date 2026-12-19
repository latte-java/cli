/*
 * Copyright (c) 2022-2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.plugin.dep.maven

import javax.xml.transform.OutputKeys
import javax.xml.transform.Transformer
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

import org.lattejava.cli.domain.Project
import org.lattejava.output.Output
import org.lattejava.cli.plugin.groovy.BaseGroovyPlugin
import org.lattejava.cli.runtime.RuntimeConfiguration
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node

import groovy.xml.DOMBuilder
import groovy.xml.dom.DOMCategory

/**
 * Maven POM plugin.
 *
 * @author Brian Pontarelli
 */
class POMPlugin extends BaseGroovyPlugin {
  public POMSettings settings = new POMSettings()

  POMPlugin(Project project, RuntimeConfiguration runtimeConfiguration, Output output) {
    super(project, runtimeConfiguration, output)
  }

  /**
   * Updates the project's pom.xml file using its dependencies, creating the file if it doesn't exist. The optional
   * closure is invoked and passed the Groovy {@link Node} instance for the root element of the pom.xml file.
   *
   * @param closure The closure.
   */
  void update(Closure closure = null) {
    Path pomFile = project.directory.resolve("pom.xml")
    boolean exists = Files.exists(pomFile)
    if (exists && (Files.isDirectory(pomFile) || !Files.isReadable(pomFile) || !Files.isWritable(pomFile))) {
      fail("Maven pom.xml is not readable, writable, or is a directory (🤷)")
    }

    String text
    if (exists) {
      output.infoln("Updating the project pom.xml file")
      byte[] bytes = Files.readAllBytes(pomFile)
      text = new String(bytes, StandardCharsets.UTF_8)
    } else {
      output.infoln("Creating the project pom.xml file")
      text = """<project xmlns="http://maven.apache.org/POM/4.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd"></project>"""
    }

    Document document = DOMBuilder.newInstance().parseText(text)
    Element root = document.documentElement

    // Remove the existing dependencies
    use(DOMCategory) {
      DOMCategory.setGlobalKeepIgnorableWhitespace(true)

      removeChildren(findChild(root, "dependencies"))

      // Remove the existing licenses
      removeChildren(findChild(root, "licenses"))

      // Add the dependencies
      updatePOM(root)

      // Call the closure if it exists
      if (closure) {
        closure.call(root)
      }

      // Put the closing tag of a new file on its own line
      if (!exists) {
        closeNode(root, 0)
      }

      // Write out the POM file
      StringWriter writer = new StringWriter()
      Transformer transformer = TransformerFactory.newInstance().newTransformer()
      transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
      transformer.setOutputProperty(OutputKeys.STANDALONE, "yes")
      transformer.transform(new DOMSource(document), new StreamResult(writer))

      String result = writer.toString()
      output.debugln("New pom.xml is\n\n%s", result)
      pomFile.toFile().write(result)

      output.infoln("Update complete")
    }
  }

  private void updatePOM(Element pom) {
    setElement(pom, "modelVersion", "4.0.0", 2)
    setElement(pom, "groupId", project.group, 2)
    setElement(pom, "artifactId", project.name, 2)
    setElement(pom, "version", project.version.toString(), 2)

    Element dependencies = findChild(pom, "dependencies")
    if (dependencies == null) {
      dependencies = appendNode(pom, "dependencies", 2)
    }

    project.dependencies?.groups?.values()?.each { group ->
      def options = settings.groupToScope[group.name]
      if (options == null) {
        fail("The dependency group [%s] doesn't have a Maven scope. Add it to the pom plugin's settings like this:\n\n" +
            "  pom.settings.groupToScope[\"%s\"] = [\"scope\": \"provided\", \"optional\": false]", group.name, group.name)
      }

      group.dependencies.each { dep ->
        Element dependency = appendNode(dependencies, "dependency", 4)
        setElement(dependency, "groupId", dep.id.group, 6)
        setElement(dependency, "artifactId", dep.id.name, 6)
        // When we write out the pom.xml, we want to use the maven version if it is different
        String version = dep.nonSemanticVersion != null
            ? dep.nonSemanticVersion
            : dep.version.toString();
        setElement(dependency, "version", version, 6)
        setElement(dependency, "type", dep.id.type, 6)
        setElement(dependency, "scope", (String) options.scope, 6)
        setElement(dependency, "optional", (String) options.optional, 6)

        if (dep.exclusions.size() > 0) {
          Element exclusions = appendNode(dependency, "exclusions", 6)
          dep.exclusions.each { exclude ->
            Element exclusion = appendNode(exclusions, "exclusion", 8)
            setElement(exclusion, "groupId", exclude.group, 10)
            setElement(exclusion, "artifactId", exclude.name, 10)
            closeNode(exclusion, 8)
          }

          closeNode(exclusions, 6)
        }

        closeNode(dependency, 4)
      }
    }

    closeNode(dependencies, 2)

    Element licenses = findChild(pom, "licenses")
    if (licenses == null) {
      licenses = appendNode(pom, "licenses", 2)
    }

    project.licenses.each { lic ->
      Element license = appendNode(licenses, "license", 4)
      setElement(license, "name", lic.identifier, 6)
      setElement(license, "url", (lic.seeAlso != null && lic.seeAlso.size() > 0) ? lic.seeAlso.get(0) : null, 6)
      setElement(license, "distribution", "repo", 6)
      closeNode(license, 4)
    }

    closeNode(licenses, 2)
  }

  private static Element appendNode(Element element, String name, int indent) {
    StringBuilder build = new StringBuilder("\n")
    for (int i = 0; i < indent; i++) {
      build.append(" ")
    }

    element.appendChild(element.getOwnerDocument().createTextNode(build.toString()))
    return element.appendNode(name)
  }

  private static void closeNode(Element element, int indent) {
    StringBuilder build = new StringBuilder("\n")
    for (int i = 0; i < indent; i++) {
      build.append(" ")
    }

    element.appendChild(element.getOwnerDocument().createTextNode(build.toString()))
  }

  /**
   * Finds a child element using only the DOM API. Groovy's {@code find} and {@code each} methods for DOM node lists are
   * extension methods, and Groovy doesn't register those for classes that are loaded by Latte's plugin class loader.
   */
  private static Element findChild(Element element, String name) {
    for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
      if (node instanceof Element && node.getNodeName() == name) {
        return (Element) node
      }
    }

    return null
  }

  private static void removeChildren(Element element) {
    while (element != null && element.getFirstChild() != null) {
      element.removeChild(element.getFirstChild())
    }
  }

  private static void setElement(Element root, String nodeName, String value, int indent) {
    if (value == null) {
      return
    }

    Element node = findChild(root, nodeName)
    if (node == null) {
      node = appendNode(root, nodeName, indent)
    }
    node.setValue(value)
  }
}

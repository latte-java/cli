/*
 * Copyright (c) 2014-2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.plugin.dep.idea

import java.nio.file.Files
import java.nio.file.Path

import org.lattejava.dep.domain.Artifact
import org.lattejava.dep.domain.ResolvedArtifact
import org.lattejava.dep.graph.ResolvedArtifactGraph
import org.lattejava.cli.domain.Project
import org.lattejava.io.FileTools
import org.lattejava.output.Output
import org.lattejava.plugin.dep.DependencyPlugin
import org.lattejava.cli.plugin.groovy.BaseGroovyPlugin
import org.lattejava.cli.runtime.RuntimeConfiguration
import org.lattejava.util.Graph

import groovy.xml.XmlNodePrinter
import groovy.xml.XmlParser

/**
 * IntelliJ IDEA plugin.
 *
 * @author Brian Pontarelli
 */
class IDEAPlugin extends BaseGroovyPlugin {
  DependencyPlugin dependencyPlugin

  IDEASettings settings

  IDEAPlugin(Project project, RuntimeConfiguration runtimeConfiguration, Output output) {
    super(project, runtimeConfiguration, output)
    settings = new IDEASettings(project)
    dependencyPlugin = new DependencyPlugin(project, runtimeConfiguration, output)
  }

  /**
   * Updates the project's .iml file using its dependencies. If the file doesn't exist, it is created with the standard
   * Latte layout first, along with a .idea/modules.xml when the project has no IntelliJ IDEA project files. The
   * optional closure is invoked and passed the Groovy {@link Node} instance for the root element of the .iml file.
   *
   * @param closure The closure.
   */
  void iml(Closure closure = null) {
    Path imlFile = project.directory.resolve(FileTools.toPath(settings.imlFile))
    boolean exists = Files.exists(imlFile)
    Node root
    if (exists) {
      if (!Files.isRegularFile(imlFile) || !Files.isReadable(imlFile) || !Files.isWritable(imlFile)) {
        fail("IntelliJ IDEA module file [${imlFile}] isn't readable and writable")
      }

      output.infoln("Updating the project IML file [${imlFile}]")
      root = new XmlParser().parse(imlFile.toFile())
    } else {
      output.infoln("Creating the project IML file [${imlFile}]")
      root = defaultModule()
    }

    Node component = root.component.find { it.@name == 'NewModuleRootManager' }
    if (!component) {
      fail("Invalid IntelliJ IDEA module file [${imlFile}]. It doesn't appear to be valid.")
    }

    // Remove the libraries
    component.findAll { it.@type == "module-library" }.each { component.remove(it) }

    // Remove the modules
    component.findAll { it.@type == "module" }.each { component.remove(it) }

    // Setup the dependency/module mapping so we can exclude them
    Map<Artifact, String> dependencyModuleMap = [:]
    settings.moduleMap.each { id, module ->
      dependencyModuleMap.put(new Artifact(id), module)
    }

    // Add the dependencies
    if (project.artifactGraph != null) {
      addDependencies(dependencyModuleMap, component)
    }

    // Call the closure if it exists
    if (closure) {
      closure.call(root)
    }

    // Write out the .iml file
    def writer = new StringWriter()
    new XmlNodePrinter(new PrintWriter(writer), "  ").print(root)
    def result = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" + writer.toString().replace("/>", " />").trim() + "\n\n"
    output.debugln("New .iml file is\n\n%s", result)
    imlFile.toFile().write(result)

    if (!exists) {
      writeModulesFile(imlFile)
    }

    output.infoln("Update complete")
  }

  private void addDependencies(dependencyModuleMap, component) {
    String userHome = System.getProperty("user.home")
    Set<ResolvedArtifact> addedToIML = new HashSet<>()
    settings.dependenciesMap.each { scope, dependencySet ->
      ResolvedArtifactGraph graph = dependencyPlugin.resolve {
        dependencySet.each { deps -> dependencies(deps) }
      }

      if (graph.size() > 0) {
        graph.traverse(graph.root, false, null, { origin, destination, edge, depth, isLast ->
          // If we already added the artifact, we can skip it and keep traversing because this group could be transitive
          // and we need to traverse down the graph still.
          if (addedToIML.contains(destination)) {
            return true
          }

          // Handle the module case and the library case
          Artifact dependency = destination.toArtifact()
          if (dependencyModuleMap.containsKey(dependency)) {
            component.appendNode("orderEntry", appendScope(["type": "module", "module-name": dependencyModuleMap.get(dependency)], scope))
          } else {
            Node orderEntry = component.appendNode("orderEntry", appendScope(["type": "module-library"], scope))
            Node library = orderEntry.appendNode("library")
            library.appendNode("CLASSES").appendNode("root", [url: "jar://${toRelativePATH(destination.file, userHome)}!/"])
            library.appendNode("JAVADOC")
            Node source = library.appendNode("SOURCES")
            if (destination.sourceFile != null) {
              source.appendNode("root", [url: "jar://${toRelativePATH(destination.sourceFile, userHome)}!/"])
            }
          }

          addedToIML.add(destination)
        } as Graph.GraphConsumer)
      }
    }
  }

  /**
   * Builds a module that matches the default layout of the Java and Groovy plugins. Only the source and resource
   * directories that exist are added. The generated source directories of the Java plugin's layout are always added.
   */
  private Node defaultModule() {
    Node root = new Node(null, "module", [type: "JAVA_MODULE", version: "4"])
    Node component = root.appendNode("component", [name: "NewModuleRootManager", "inherit-compiler-output": "false"])
    component.appendNode("output", [url: 'file://$MODULE_DIR$/build/classes/main'])
    component.appendNode("output-test", [url: 'file://$MODULE_DIR$/build/classes/test'])
    component.appendNode("exclude-output")

    Node content = component.appendNode("content", [url: 'file://$MODULE_DIR$'])
    [
        "src/main/java"     : [isTestSource: "false"],
        "src/main/groovy"   : [isTestSource: "false"],
        "src/test/java"     : [isTestSource: "true"],
        "src/test/groovy"   : [isTestSource: "true"],
        "src/main/resources": [type: "java-resource"],
        "src/test/resources": [type: "java-test-resource"]
    ].each { directory, attributes ->
      if (Files.isDirectory(project.directory.resolve(directory))) {
        content.appendNode("sourceFolder", [url: 'file://$MODULE_DIR$/' + directory] + attributes)
      }
    }

    // The generated directories are made by the build, so they are added even when they don't exist yet
    content.appendNode("sourceFolder", [url: 'file://$MODULE_DIR$/build/generated/main', isTestSource: "false", generated: "true"])
    content.appendNode("sourceFolder", [url: 'file://$MODULE_DIR$/build/generated/test', isTestSource: "true", generated: "true"])
    content.appendNode("excludeFolder", [url: 'file://$MODULE_DIR$/build'])

    component.appendNode("orderEntry", [type: "inheritedJdk"])
    component.appendNode("orderEntry", [type: "sourceFolder", forTests: "false"])
    return root
  }

  /**
   * Writes a .idea/modules.xml that lists the module. Without it, IntelliJ IDEA ignores the .iml file when it opens the
   * project directory, detects modules of its own and overwrites the file. A project directory that already has a .idea
   * directory or a .ipr file is left alone.
   */
  private void writeModulesFile(Path imlFile) {
    Path ideaDirectory = project.directory.resolve(".idea")
    if (Files.exists(ideaDirectory) || project.directory.toFile().list().any { it.endsWith(".ipr") }) {
      return
    }

    Path modulesFile = ideaDirectory.resolve("modules.xml")
    output.infoln("Creating the IntelliJ IDEA project file [${modulesFile}]")

    String path = '$PROJECT_DIR$/' + project.directory.relativize(imlFile)
    Files.createDirectories(ideaDirectory)
    modulesFile.toFile().write("""<?xml version="1.0" encoding="UTF-8"?>
<project version="4">
  <component name="ProjectModuleManager">
    <modules>
      <module fileurl="file://${path}" filepath="${path}" />
    </modules>
  </component>
</project>
""")
  }

  private toRelativePATH(Path path, String userHome) {
    def artifactRealPath = path.toRealPath().toString()
    def projectRealPath = project.directory.toRealPath().toString()

    // Only perform a replace if the project path or user home are at the front of the real path
    // - While unlikely, a path could repeat, and we only want to replace the prefix of the path

    if (artifactRealPath.startsWith(projectRealPath)) {
      artifactRealPath = "\$MODULE_DIR\$" + artifactRealPath.substring(projectRealPath.length())
    }

    if (artifactRealPath.startsWith(userHome)) {
      artifactRealPath = "\$USER_HOME\$" + artifactRealPath.substring(userHome.length())
    }

    return artifactRealPath
  }

  private static Map<String, String> appendScope(Map<String, String> attributes, String scope) {
    if (scope != "COMPILE") {
      attributes["scope"] = scope
    }
    return attributes
  }
}

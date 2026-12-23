/*
 * Copyright (c) 2014-2026 The Latte Project
 * SPDX-License-Identifier: MIT
 */
package org.lattejava.plugin.release

import org.lattejava.cli.domain.Project
import org.lattejava.cli.plugin.groovy.BaseGroovyPlugin
import org.lattejava.cli.runtime.Main
import org.lattejava.cli.runtime.RuntimeConfiguration
import org.lattejava.dep.workflow.PublishWorkflow
import org.lattejava.dep.workflow.process.PublishReadiness
import org.lattejava.output.Output
import org.lattejava.plugin.dep.DependencyPlugin
import org.lattejava.version.Version

import static org.lattejava.lang.RuntimeTools.ProcessResult

/**
 * Release git plugin. This releases a project that is maintained in a Git repository.
 *
 * @author Brian Pontarelli
 */
class ReleaseGitPlugin extends BaseGroovyPlugin {
  /**
   * The first version of Latte that skips files that are already published when a release is resumed.
   */
  static final Version RESUME_VERSION = new Version("0.6.4")

  /**
   * The version of Latte that is running, or null if it isn't known.
   */
  String cliVersion = Main.class.getPackage().getImplementationVersion()

  DependencyPlugin dependencyPlugin

  ReleaseGitSettings settings = new ReleaseGitSettings()

  ReleaseGitPlugin(Project project, RuntimeConfiguration runtimeConfiguration, Output output) {
    super(project, runtimeConfiguration, output)

    dependencyPlugin = new DependencyPlugin(project, runtimeConfiguration, output)
    settings.tag = project.version.toString()
  }

  void release() {
    if (!project.publishWorkflow) {
      fail("You must specify a publishWorkflow in the project definition of your project.latte file.")
    }

    Git git = new Git(project.directory)
    updateGitAndCheckWorkingCopy(git)
    checkIfTagIsAvailable(git)
    checkDependenciesForIntegrationVersions()
    checkPluginsForIntegrationVersions()
    verifyPublishReadiness()
    tag(git)
    publish()
  }

  private void publish() {
    output.infoln("Publishing project artifacts")

    // Finish each repository before starting the next one, so that a failure leaves the earlier ones complete
    project.publishWorkflow.getProcesses().each({ process ->
      output.infoln("Publishing to [${process}]")
      project.publications.allPublications().each({ publication ->
        project.dependencyService.publish(publication, new PublishWorkflow(process))
      })
    })
  }

  private void tag(Git git) {
    if (git.doesTagExist(settings.tag)) {
      output.infoln("Skipping the creation of the tag [${settings.tag}] because it already exists. Pushing it in case it wasn't pushed.")
    } else {
      output.infoln("Creating tag [${settings.tag}]")
    }

    try {
      git.tag(settings.tag, "Release version [${settings.tag}].")
    } catch (RuntimeException e) {
      fail("Unable to create Git tag for the release. Error is [%s]", e.getMessage())
    }
  }

  private void verifyPublishReadiness() {
    output.infoln("Verifying publish readiness")

    project.publishWorkflow.getProcesses().each({ process ->
      PublishReadiness readiness = process.verifyPublishReadiness(project)
      if (!readiness.ready()) {
        fail("Unable to release. [${readiness.message()}]")
      }
    })
  }

  private void checkPluginsForIntegrationVersions() {
    output.infoln("Checking plugins for integration versions")

    project.plugins.each({ dependency, plugin ->
      if (dependency.version.isIntegration()) {
        fail("Your project depends on the integration version of the plugin [${dependency}]. You cannot depend on " +
            "integration builds of plugins when releasing a project.")
      }
    })
  }

  private void checkDependenciesForIntegrationVersions() {
    output.infoln("Checking dependencies for integration versions")

    if (!project.artifactGraph) {
      return
    }

    project.artifactGraph.traverse(project.artifactGraph.root, true, null, { origin, destination, edge, depth, isLast ->
      if (destination.version.integration) {
        fail("Your project contains a dependency on the artifact [${destination}] which is an integration release. You " +
            "cannot depend on any integration releases when releasing a project.")
      }

      return true
    })
  }

  private void checkIfTagIsAvailable(Git git) {
    output.infoln("Checking if tag [${settings.tag}] already exists")

    ProcessResult result = git.fetchTags()
    if (result.exitCode != 0) {
      fail("Unable to fetch new tags from the remote git repository. Unable to perform a release.")
    }

    if (git.isTagOnHead(settings.tag)) {
      if (cliVersion != null && new Version(cliVersion) < RESUME_VERSION) {
        fail("The tag [${settings.tag}] is already on this commit, but resuming a release requires Latte [${RESUME_VERSION}] or " +
            "later and this is [${cliVersion}]. Upgrade Latte and run the release again.")
      }

      output.infoln("The tag [${settings.tag}] is already on this commit. Resuming the release.")
    } else if (git.doesTagExist(settings.tag)) {
      fail("The tag [${settings.tag}] already exists on a different commit. Update the version of the project, or " +
          "to finish that release, check out the tagged commit on a new branch and push the branch.")
    }
  }

  private void updateGitAndCheckWorkingCopy(Git git) {
    // Do a pull
    output.infoln("Updating working copy and verifying it can be released.")

    ProcessResult result = git.pull()
    if (result.exitCode != 0) {
      fail("Unable to pull from remote Git repository. Unable to perform a release. Git output is:\n\n${result.output}")
    }

    // See if the working copy is ahead
    result = git.status("-sb")
    if (result.exitCode != 0) {
      fail("Unable to check the status of your local git repository. Unable to perform a release. Git output is:\n\n${result.output}")
    }

    String status = result.output.trim()
    if (status.toLowerCase().contains("ahead")) {
      fail("Your git working copy appears to have local changes that haven't been pushed. Unable to perform a release.")
    }

    // Check for local modifications
    result = git.status("--porcelain")
    if (result.exitCode != 0) {
      fail("Unable to check the status of your local git repository. Unable to perform a release. Git output is:\n\n${result.output}")
    }

    status = result.output.trim()
    if (!status.isEmpty()) {
      fail("Cannot release from a dirty directory. Git status output is:\n\n${status}")
    }
  }
}

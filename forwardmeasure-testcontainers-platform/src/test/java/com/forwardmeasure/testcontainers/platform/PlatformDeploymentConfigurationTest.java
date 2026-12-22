/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.forwardmeasure.testcontainers.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What a deployment accepts and what it hands the installer - without a container or a cluster. */
class PlatformDeploymentConfigurationTest {

  private static Path workspace(Path directory) throws Exception {
    Path installer = directory.resolve("forwardmeasure-platform/deploy/install-platform.sh");
    Files.createDirectories(installer.getParent());
    Files.writeString(installer, "#!/usr/bin/env bash\n");
    return directory;
  }

  @Test
  void theK3sDeploymentOfEachEngineAndFrameworkIsAccepted(@TempDir Path directory)
      throws Exception {
    Path workspace = workspace(directory);
    for (String engine : PlatformDeploymentConfiguration.ENGINES)
      for (String framework : PlatformDeploymentConfiguration.FRAMEWORKS) {
        var configuration =
            PlatformDeploymentConfiguration.k3s(
                workspace, engine, framework, directory.resolve("state"));
        assertEquals("k3s", configuration.environment());
        assertEquals("justice", configuration.tenant());
        assertEquals("forwardmeasure.test", configuration.domain());
        assertEquals(
            workspace.resolve("forwardmeasure-platform/deploy/install-platform.sh"),
            configuration.installer());
      }
  }

  @Test
  void anUnknownEngineFrameworkOrWorkspaceIsRefusedNamingIt(@TempDir Path directory)
      throws Exception {
    Path workspace = workspace(directory);
    var engine =
        assertThrows(
            IllegalArgumentException.class,
            () -> PlatformDeploymentConfiguration.k3s(workspace, "pekko", "quarkus", directory));
    assertTrue(engine.getMessage().contains("pekko"));
    var framework =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                PlatformDeploymentConfiguration.k3s(
                    workspace, "pekko-postgresql", "helidon", directory));
    assertTrue(framework.getMessage().contains("helidon"));
    var missing =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                PlatformDeploymentConfiguration.k3s(
                    directory.resolve("elsewhere"), "pekko-postgresql", "quarkus", directory));
    assertTrue(missing.getMessage().contains("install-platform.sh"));
  }

  @Test
  void aNodeTooSmallForThePlatformIsRefused(@TempDir Path directory) throws Exception {
    var configuration =
        PlatformDeploymentConfiguration.k3s(
            workspace(directory), "pekko-postgresql", "quarkus", directory);
    assertThrows(IllegalArgumentException.class, () -> configuration.withNode(4L << 30, 16));
    assertThrows(IllegalArgumentException.class, () -> configuration.withNode(64L << 30, 1));
    assertThrows(
        IllegalArgumentException.class, () -> configuration.withInstallTimeout(Duration.ZERO));
    assertEquals(64L << 30, configuration.withNode(64L << 30, 24).nodeMemoryBytes());
  }

  @Test
  void theInstallerRunsWithThisClusterOnlyAndNoInheritedRunState(@TempDir Path directory)
      throws Exception {
    var configuration =
        new PlatformDeploymentConfiguration(
            workspace(directory),
            "k3s",
            "pekko-cassandra",
            "micronaut",
            "justice",
            "forwardmeasure.test",
            32L << 30,
            8,
            400,
            Duration.ofMinutes(30),
            directory.resolve("state"),
            Map.of(
                "FORWARDMEASURE_LLM_IDENTITY_ADJUDICATION_API_KEY",
                "identity-adjudication",
                "FORWARDMEASURE_LLM_DOCUMENT_EXTRACTION_API_KEY",
                "document-extraction",
                "FORWARDMEASURE_LLM_ACTIVITY_CLASSIFICATION_API_KEY",
                "activity-classification",
                "FORWARDMEASURE_LLM_NARRATIVE_GENERATION_API_KEY",
                "narrative-generation"));
    Map<String, String> inherited =
        Map.of(
            "PATH", "/usr/bin",
            "KUBECONFIG", "/home/someone/.kube/config",
            "FORWARDMEASURE_RESOLVED_SELECTION", "{\"environment\":\"gcp-openworkflow-prod\"}",
            "FORWARDMEASURE_LOCAL_IMAGE_DIGESTS", "/elsewhere/record.json",
            "FORWARDMEASURE_ENGINE", "pekko-postgresql");
    Path kubeconfig = directory.resolve("state/kubeconfig");
    var environment =
        PlatformK3sDeployment.installerEnvironment(
            configuration, inherited, kubeconfig, "0123456789abcdef");
    assertEquals(kubeconfig.toString(), environment.get("KUBECONFIG"));
    assertEquals("pekko-cassandra", environment.get("FORWARDMEASURE_ENGINE"));
    assertEquals("micronaut", environment.get("FORWARDMEASURE_FRAMEWORK"));
    assertEquals(
        "docker exec -i 0123456789abcdef", environment.get("FORWARDMEASURE_K3S_NODE_COMMAND"));
    assertEquals(
        directory.resolve("state/install").toString(),
        environment.get("FORWARDMEASURE_INSTALL_STATE"));
    assertEquals(
        "identity-adjudication",
        environment.get("FORWARDMEASURE_LLM_IDENTITY_ADJUDICATION_API_KEY"));
    assertEquals(
        "document-extraction", environment.get("FORWARDMEASURE_LLM_DOCUMENT_EXTRACTION_API_KEY"));
    assertEquals(
        "activity-classification",
        environment.get("FORWARDMEASURE_LLM_ACTIVITY_CLASSIFICATION_API_KEY"));
    assertEquals(
        "narrative-generation", environment.get("FORWARDMEASURE_LLM_NARRATIVE_GENERATION_API_KEY"));
    assertEquals("/usr/bin", environment.get("PATH"));
    assertFalse(environment.containsKey("FORWARDMEASURE_RESOLVED_SELECTION"));
    assertFalse(environment.containsKey("FORWARDMEASURE_LOCAL_IMAGE_DIGESTS"));
    assertEquals(
        java.util.List.of("bash", configuration.installer().toString(), "--environment", "k3s"),
        PlatformK3sDeployment.installerCommand(configuration));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PlatformK3sDeployment.installerEnvironment(
                configuration, inherited, kubeconfig, "x; rm -rf /"));
  }

  @Test
  void thePlatformsHostsOnTheirDefaultPortGoToThePublishedPorts() {
    String domain = "forwardmeasure.test";
    assertEquals(
        URI.create(
            "https://auth.forwardmeasure.test:54321/realms/forwardmeasure/login-actions/authenticate?session_code=a%2Bb&tab_id=x"),
        PlatformK3sDeployment.local(
            URI.create(
                "https://auth.forwardmeasure.test/realms/forwardmeasure/login-actions/authenticate?session_code=a%2Bb&tab_id=x"),
            domain,
            54321,
            54320));
    assertEquals(
        URI.create("https://justice.forwardmeasure.test:54321"),
        PlatformK3sDeployment.local(
            URI.create("https://justice.forwardmeasure.test:443"), domain, 54321, 54320));
    assertEquals(
        URI.create("http://justice.forwardmeasure.test:54320/x"),
        PlatformK3sDeployment.local(
            URI.create("http://justice.forwardmeasure.test/x"), domain, 54321, 54320));
    URI elsewhere = URI.create("https://api.anthropic.com/v1/messages");
    assertEquals(elsewhere, PlatformK3sDeployment.local(elsewhere, domain, 54321, 54320));
    URI explicit = URI.create("https://auth.forwardmeasure.test:8443/x");
    assertEquals(explicit, PlatformK3sDeployment.local(explicit, domain, 54321, 54320));
  }
}

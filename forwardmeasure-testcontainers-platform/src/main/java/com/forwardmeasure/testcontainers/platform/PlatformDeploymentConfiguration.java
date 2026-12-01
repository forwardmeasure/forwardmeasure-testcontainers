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

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What one {@link PlatformK3sDeployment} installs, and on what.
 *
 * @param workspace the directory holding the sibling checkouts the installer deploys from
 *     (forwardmeasure-platform, forwardmeasure-openworkflow, ... and helm-charts), as on the
 *     machine that installs a GCP cluster
 * @param environment the installer environment: {@code k3s} (forwardmeasure-platform
 *     deploy/helmfile/environments/k3s.yaml)
 * @param engine {@code kafka-streams}, {@code pekko-postgresql} or {@code pekko-cassandra}
 * @param framework {@code quarkus}, {@code spring} or {@code micronaut}
 * @param tenant the tenant alias the journey runs in: the k3s cluster file's tenant
 * @param domain the k3s cluster file's domain
 * @param nodeMemoryBytes the K3s node container's memory, shared by everything the platform runs
 * @param nodeCpus the node container's CPUs
 * @param maxPods the kubelet's pod limit (K3s defaults to 110; the whole platform runs more)
 * @param installTimeout how long the installer may take, image import included
 * @param stateDirectory where this deployment keeps its kubeconfig, the installer's state (its
 *     generated credentials and the node's image digests) and its log; a fresh one per cluster
 * @param installerEnvironment extra variables handed to the installer, such as the four
 *     task-specific LLM provider keys and FORWARDMEASURE_DOCKER_HUB_AUTH (a Docker Hub login),
 *     which nothing can generate
 */
public record PlatformDeploymentConfiguration(
    Path workspace,
    String environment,
    String engine,
    String framework,
    String tenant,
    String domain,
    long nodeMemoryBytes,
    double nodeCpus,
    int maxPods,
    Duration installTimeout,
    Path stateDirectory,
    Map<String, String> installerEnvironment) {

  public static final Set<String> ENGINES =
      Set.of("kafka-streams", "pekko-postgresql", "pekko-cassandra");

  public static final Set<String> FRAMEWORKS = Set.of("quarkus", "spring", "micronaut");

  /** The variables an install may take from the caller's environment, and pass on unchanged. */
  public static final Set<String> PASSED_THROUGH =
      Set.of(
          "FORWARDMEASURE_LLM_IDENTITY_ADJUDICATION_API_KEY",
          "FORWARDMEASURE_LLM_DOCUMENT_EXTRACTION_API_KEY",
          "FORWARDMEASURE_LLM_ACTIVITY_CLASSIFICATION_API_KEY",
          "FORWARDMEASURE_LLM_NARRATIVE_GENERATION_API_KEY",
          "FORWARDMEASURE_HUGGINGFACE_TOKEN",
          "FORWARDMEASURE_DOCKER_HUB_AUTH",
          "FORWARDMEASURE_INSTALL_PARALLELISM");

  /**
   * What the whole platform asks of one node, from the k3s environment's renders for one tenant
   * (2026-11-19): the Deployments and StatefulSets request about 30 GiB (55 pods: the JVM services,
   * three OpenSearch nodes, Keycloak, Docling, Istio, PostgreSQL), Itineris's three Cassandra nodes
   * 12 GiB, the six Kafka brokers and controllers about 9 GiB, named-entity recognition 2 to 6 GiB
   * and the operators, Knative, Apicurio, Superset and Valkey about 3 GiB: about 60 GiB. Pekko on
   * Cassandra adds OpenWorkflow's own three Cassandra nodes, 12 GiB more. The kubelet in the node
   * schedules against the host's memory; the container's limit is the real bound, so the host needs
   * this much free.
   */
  public static final long DEFAULT_NODE_MEMORY_BYTES = 64L * 1024 * 1024 * 1024;

  /** The node's memory for pekko-cassandra: OpenWorkflow's own Cassandra on top. */
  public static final long CASSANDRA_NODE_MEMORY_BYTES = 80L * 1024 * 1024 * 1024;

  public static final double DEFAULT_NODE_CPUS = 16;

  public static final int DEFAULT_MAX_PODS = 400;

  public static final Duration DEFAULT_INSTALL_TIMEOUT = Duration.ofMinutes(90);

  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,62}");

  private static final Pattern DOMAIN_NAME =
      Pattern.compile("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+");

  private static final Pattern VARIABLE = Pattern.compile("[A-Z][A-Z0-9_]*");

  public PlatformDeploymentConfiguration {
    Objects.requireNonNull(workspace, "workspace");
    if (!Files.isRegularFile(
        workspace.resolve("forwardmeasure-platform/deploy/install-platform.sh")))
      throw new IllegalArgumentException(
          workspace + " holds no forwardmeasure-platform checkout (deploy/install-platform.sh)");
    if (environment == null || !NAME.matcher(environment).matches())
      throw new IllegalArgumentException("Invalid installer environment: " + environment);
    if (!ENGINES.contains(engine))
      throw new IllegalArgumentException("engine must be one of " + ENGINES + ", not " + engine);
    if (!FRAMEWORKS.contains(framework))
      throw new IllegalArgumentException(
          "framework must be one of " + FRAMEWORKS + ", not " + framework);
    if (tenant == null || !NAME.matcher(tenant).matches())
      throw new IllegalArgumentException("Invalid tenant alias: " + tenant);
    if (domain == null || !DOMAIN_NAME.matcher(domain).matches())
      throw new IllegalArgumentException("Invalid domain: " + domain);
    if (nodeMemoryBytes < 8L * 1024 * 1024 * 1024)
      throw new IllegalArgumentException(
          "The platform needs at least 8 GiB on its node, not " + nodeMemoryBytes + " bytes");
    if (!(nodeCpus >= 2))
      throw new IllegalArgumentException("The platform needs at least 2 CPUs, not " + nodeCpus);
    if (maxPods < 110) throw new IllegalArgumentException("maxPods below K3s's 110: " + maxPods);
    Objects.requireNonNull(installTimeout, "installTimeout");
    if (installTimeout.isNegative() || installTimeout.isZero())
      throw new IllegalArgumentException("installTimeout must be positive");
    Objects.requireNonNull(stateDirectory, "stateDirectory");
    installerEnvironment =
        Map.copyOf(Objects.requireNonNull(installerEnvironment, "installerEnvironment"));
    installerEnvironment.forEach(
        (name, value) -> {
          if (!VARIABLE.matcher(name).matches() || value == null)
            throw new IllegalArgumentException("Invalid installer variable: " + name);
        });
  }

  /**
   * The k3s environment's deployment of one engine and framework, sized by default, its state in
   * {@code stateDirectory}, with the variables of {@link #PASSED_THROUGH} the caller's environment
   * sets.
   */
  public static PlatformDeploymentConfiguration k3s(
      Path workspace, String engine, String framework, Path stateDirectory) {
    var passed = new java.util.TreeMap<String, String>();
    for (String name : PASSED_THROUGH) {
      String value = System.getenv(name);
      if (value != null && !value.isBlank()) passed.put(name, value);
    }
    return new PlatformDeploymentConfiguration(
        workspace.toAbsolutePath().normalize(),
        "k3s",
        engine,
        framework,
        "justice",
        "forwardmeasure.test",
        "pekko-cassandra".equals(engine) ? CASSANDRA_NODE_MEMORY_BYTES : DEFAULT_NODE_MEMORY_BYTES,
        DEFAULT_NODE_CPUS,
        DEFAULT_MAX_PODS,
        DEFAULT_INSTALL_TIMEOUT,
        stateDirectory.toAbsolutePath().normalize(),
        passed);
  }

  public PlatformDeploymentConfiguration withNode(long memoryBytes, double cpus) {
    return new PlatformDeploymentConfiguration(
        workspace,
        environment,
        engine,
        framework,
        tenant,
        domain,
        memoryBytes,
        cpus,
        maxPods,
        installTimeout,
        stateDirectory,
        installerEnvironment);
  }

  public PlatformDeploymentConfiguration withInstallTimeout(Duration timeout) {
    return new PlatformDeploymentConfiguration(
        workspace,
        environment,
        engine,
        framework,
        tenant,
        domain,
        nodeMemoryBytes,
        nodeCpus,
        maxPods,
        timeout,
        stateDirectory,
        installerEnvironment);
  }

  /** The installer's own script in the workspace. */
  public Path installer() {
    return workspace.resolve("forwardmeasure-platform/deploy/install-platform.sh");
  }
}

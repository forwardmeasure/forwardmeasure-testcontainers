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
package com.forwardmeasure.testcontainers.kubernetes;

import io.fabric8.kubernetes.client.Config;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.testcontainers.containers.Container;
import org.testcontainers.k3s.K3sContainer;
import org.testcontainers.utility.MountableFile;

/** Explicitly owned single-node K3s Testcontainer with a real Kubernetes API server. */
public final class KubernetesTestContainer implements AutoCloseable {

  /**
   * Absolute path of the JaCoCo runtime agent jar. Set by the platform's {@code coverage} profile;
   * when absent, {@link #withJacocoCoverage} is a no-op.
   */
  public static final String JACOCO_AGENT_PROPERTY = "forwardmeasure.testcontainers.jacoco.agent";

  /** Execution-data file the cluster's coverage is appended to (the module's jacoco.exec). */
  public static final String JACOCO_OUTPUT_PROPERTY = "forwardmeasure.testcontainers.jacoco.output";

  /** Label the coverage policy puts on every pod it injects the agent into. */
  public static final String JACOCO_POD_LABEL = "forwardmeasure.io/jacoco";

  static final String COVERAGE_NODE_PATH = "/var/lib/forwardmeasure/coverage";

  private static final String COVERAGE_VOLUME = "forwardmeasure-jacoco";

  private static final List<String> SYSTEM_NAMESPACES =
      List.of("kube-system", "kube-public", "kube-node-lease");

  private final KubernetesContainerConfiguration configuration;

  private final K3sContainer container;

  private JacocoCoverage coverage;

  private boolean coverageCollected;

  private boolean started;

  private boolean closed;

  /** K3s server arguments appended to the container's own (server --disable=traefik --tls-san=). */
  private final List<String> serverArguments = new ArrayList<>();

  /** Agent jar, destination file and the image prefixes whose pods get the agent. */
  record JacocoCoverage(Path agent, Path output, List<String> imagePrefixes) {}

  public KubernetesTestContainer() {
    this(KubernetesContainerConfiguration.defaults());
  }

  public KubernetesTestContainer(KubernetesContainerConfiguration configuration) {
    this.configuration = Objects.requireNonNull(configuration, "configuration");
    this.container = new K3sContainer(configuration.image());
  }

  /** Joins a caller-owned network so disposable pods can reach fixture infrastructure. */
  public synchronized KubernetesTestContainer withNetwork(
      org.testcontainers.containers.Network network, String alias) {
    if (started || closed) throw new IllegalStateException("Configure network before startup");
    Objects.requireNonNull(network, "network");
    if (alias == null || alias.isBlank())
      throw new IllegalArgumentException("A network alias is required");
    container.withNetwork(network).withNetworkAliases(alias);
    return this;
  }

  /** Streams the K3s server's own output, e.g. into an SLF4J logger. */
  public synchronized KubernetesTestContainer withLogConsumer(
      java.util.function.Consumer<org.testcontainers.containers.output.OutputFrame> consumer) {
    if (started || closed) throw new IllegalStateException("Configure logging before startup");
    container.withLogConsumer(Objects.requireNonNull(consumer, "consumer"));
    return this;
  }

  /**
   * Appends K3s server arguments (for example {@code --kubelet-arg=max-pods=400}) to the ones the
   * container starts with: {@code server --disable=traefik --tls-san=<host>}. Each must be one
   * {@code --flag} or {@code --flag=value} argument.
   */
  public synchronized KubernetesTestContainer withServerArguments(String... arguments) {
    if (started || closed)
      throw new IllegalStateException("Configure server arguments before starting the cluster");
    for (String argument : Objects.requireNonNull(arguments, "arguments")) {
      if (argument == null
          || !argument.startsWith("--")
          || argument.isBlank()
          || argument.chars().anyMatch(Character::isWhitespace))
        throw new IllegalArgumentException("Invalid K3s server argument: " + argument);
      serverArguments.add(argument);
    }
    return this;
  }

  /**
   * Publishes node ports to the test host, such as 443, where K3s's ServiceLB serves a LoadBalancer
   * Service (a Gateway's): {@link #mappedPort(int)} tells where each is reachable.
   */
  public synchronized KubernetesTestContainer withExposedNodePorts(int... ports) {
    if (started || closed)
      throw new IllegalStateException("Configure exposed ports before starting the cluster");
    for (int port : ports) {
      if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid port: " + port);
      container.addExposedPort(port);
    }
    return this;
  }

  /**
   * Bounds the node's memory and CPU (Docker's --memory and --cpus): everything the cluster runs
   * shares them.
   */
  public synchronized KubernetesTestContainer withResources(long memoryBytes, double cpus) {
    if (started || closed)
      throw new IllegalStateException("Configure resources before starting the cluster");
    if (memoryBytes < 512L * 1024 * 1024)
      throw new IllegalArgumentException("A K3s node needs at least 512 MiB, not " + memoryBytes);
    if (!(cpus >= 1))
      throw new IllegalArgumentException("A K3s node needs at least one CPU, not " + cpus);
    long nanoCpus = Math.round(cpus * 1_000_000_000d);
    container.withCreateContainerCmdModifier(
        command ->
            command
                .getHostConfig()
                .withMemory(memoryBytes)
                .withMemorySwap(memoryBytes)
                .withNanoCPUs(nanoCpus));
    return this;
  }

  /** Bind an external fixture read-only into the disposable node before startup. */
  public synchronized KubernetesTestContainer withReadOnlyHostFile(Path source, String target) {
    if (started || closed)
      throw new IllegalStateException("Configure fixture mounts before starting the cluster");
    if (!Files.isRegularFile(source))
      throw new IllegalArgumentException("Fixture must be a regular file");
    container.withFileSystemBind(
        source.toAbsolutePath().toString(),
        target,
        org.testcontainers.containers.BindMode.READ_ONLY);
    return this;
  }

  /**
   * Records JaCoCo coverage from every JVM this cluster runs out of an image starting with one of
   * {@code imagePrefixes} - Deployments and the Jobs a workflow engine dispatches alike. A
   * MutatingAdmissionPolicy adds the agent to each matching container as its pod is created, so
   * nothing in the product's manifests or workflows changes. Each JVM appends to one execution-data
   * file on the node when it exits; {@link #collectJacocoCoverage()} (or {@link #close()}) stops
   * every workload gracefully and appends that file to {@link #JACOCO_OUTPUT_PROPERTY}.
   *
   * <p>Opt-in: without {@link #JACOCO_AGENT_PROPERTY} (set by the platform's {@code coverage}
   * profile) this does nothing.
   */
  public synchronized KubernetesTestContainer withJacocoCoverage(String... imagePrefixes) {
    if (started || closed)
      throw new IllegalStateException("Configure coverage before starting the cluster");
    String agent = System.getProperty(JACOCO_AGENT_PROPERTY, "");
    if (agent.isBlank()) return this;
    Path agentJar = Path.of(agent);
    if (!Files.isRegularFile(agentJar))
      throw new IllegalArgumentException("JaCoCo agent is not a regular file: " + agentJar);
    String output = System.getProperty(JACOCO_OUTPUT_PROPERTY, "");
    if (output.isBlank())
      throw new IllegalArgumentException(JACOCO_OUTPUT_PROPERTY + " is required with the agent");
    if (imagePrefixes.length == 0)
      throw new IllegalArgumentException("At least one image prefix is required");
    for (String prefix : imagePrefixes) {
      if (prefix == null || prefix.isBlank() || prefix.contains("'"))
        throw new IllegalArgumentException("Invalid image prefix: " + prefix);
    }
    coverage = new JacocoCoverage(agentJar, Path.of(output), List.of(imagePrefixes));
    return this;
  }

  public synchronized KubernetesTestContainer start() {
    if (closed) {
      throw new IllegalStateException("Kubernetes test container has been closed");
    }
    if (!started) {
      try {
        if (!serverArguments.isEmpty()) {
          List<String> command = new ArrayList<>(List.of(container.getCommandParts()));
          command.addAll(serverArguments);
          container.setCommand(command.toArray(String[]::new));
        }
        container.start();
        started = true;
        if (coverage != null) installCoveragePolicy();
      } catch (RuntimeException | Error failure) {
        container.close();
        started = false;
        closed = true;
        throw failure;
      }
    }
    return this;
  }

  /**
   * Stops every workload outside the system namespaces gracefully - so each injected JVM's shutdown
   * hook writes its execution data - and appends the recorded data to the output file. Fails when
   * injected pods ran but nothing was recorded: coverage that was asked for but silently missing is
   * a bug. A cluster that never ran a matching pod has nothing to collect. Idempotent; {@link
   * #close()} calls it when the test did not.
   */
  public synchronized void collectJacocoCoverage() {
    if (coverage == null || coverageCollected) return;
    ensureStarted();
    coverageCollected = true;
    String injectedPods =
        kubectl("get", "pods", "-A", "-l", JACOCO_POD_LABEL + "=injected", "-o", "name").trim();
    String namespaces = kubectl("get", "namespaces", "-o", "jsonpath={.items[*].metadata.name}");
    for (String namespace : namespaces.trim().split("\\s+")) {
      if (namespace.isBlank() || SYSTEM_NAMESPACES.contains(namespace)) continue;
      kubectl(
          "delete",
          "deployments,statefulsets,daemonsets,replicasets,jobs",
          "--all",
          "-n",
          namespace,
          "--wait=true",
          "--timeout=180s");
    }
    kubectl(
        "delete",
        "pods",
        "-A",
        "-l",
        JACOCO_POD_LABEL + "=injected",
        "--wait=true",
        "--timeout=180s");
    try {
      byte[] recorded =
          container.copyFileFromContainer(
              COVERAGE_NODE_PATH + "/jacoco.exec", java.io.InputStream::readAllBytes);
      if (recorded.length == 0) {
        if (injectedPods.isEmpty()) return;
        throw new IllegalStateException(
            "Injected pods ran but no JVM recorded coverage: " + injectedPods);
      }
      Path output = coverage.output().toAbsolutePath();
      Files.createDirectories(output.getParent());
      Files.write(
          output,
          recorded,
          java.nio.file.StandardOpenOption.CREATE,
          java.nio.file.StandardOpenOption.APPEND);
    } catch (IOException failure) {
      throw new IllegalStateException("Failed to collect the cluster's JaCoCo coverage", failure);
    }
  }

  private void installCoveragePolicy() {
    try {
      Container.ExecResult prepared =
          container.execInContainer(
              "sh",
              "-c",
              "mkdir -p "
                  + COVERAGE_NODE_PATH
                  + " && touch "
                  + COVERAGE_NODE_PATH
                  + "/jacoco.exec && chmod 0777 "
                  + COVERAGE_NODE_PATH
                  + " && chmod 0666 "
                  + COVERAGE_NODE_PATH
                  + "/jacoco.exec");
      if (prepared.getExitCode() != 0)
        throw new IllegalStateException("Preparing the coverage directory failed: " + prepared);
      container.copyFileToContainer(
          MountableFile.forHostPath(coverage.agent(), 0644),
          COVERAGE_NODE_PATH + "/jacocoagent.jar");
      Path policy = Files.createTempFile("k3s-jacoco-policy", ".yaml");
      try {
        Files.writeString(policy, coveragePolicy(coverage.imagePrefixes()));
        container.copyFileToContainer(
            MountableFile.forHostPath(policy), "/tmp/forwardmeasure-jacoco-policy.yaml");
      } finally {
        Files.deleteIfExists(policy);
      }
      kubectl("apply", "-f", "/tmp/forwardmeasure-jacoco-policy.yaml");
      awaitCoveragePolicyActive(coverage.imagePrefixes().get(0));
    } catch (IOException failure) {
      throw new IllegalStateException("Failed to install the JaCoCo coverage policy", failure);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted installing the coverage policy", failure);
    }
  }

  /**
   * Admission policies load asynchronously; a server-side dry run proves this one now rewrites a
   * matching pod before any workload is created.
   */
  private void awaitCoveragePolicyActive(String imagePrefix) throws InterruptedException {
    // A prefix may already reach into the tag ("eclipse-temurin:"); complete whichever part it ends
    // in so the probe is a valid reference that still matches.
    String probeImage =
        imagePrefix + (imagePrefix.contains(":") ? "coverage-probe" : "coverage-probe:0");
    long deadline = System.nanoTime() + java.time.Duration.ofSeconds(60).toNanos();
    String lastSeen = "";
    while (System.nanoTime() < deadline) {
      lastSeen =
          kubectl(
              "run",
              "forwardmeasure-jacoco-probe",
              "--image=" + probeImage,
              "--restart=Never",
              "--dry-run=server",
              "--env=JAVA_TOOL_OPTIONS=-Xmx64m",
              "-o",
              "jsonpath={.metadata.labels}{' '}{.spec.containers[0].env}");
      if (lastSeen.contains("injected") && lastSeen.contains("-Xmx64m -javaagent:")) return;
      Thread.sleep(1_000);
    }
    throw new IllegalStateException(
        "The JaCoCo coverage policy never took effect; last dry-run pod: " + lastSeen);
  }

  /** The MutatingAdmissionPolicy and binding that add the agent to matching containers. */
  static String coveragePolicy(List<String> imagePrefixes) {
    String prefixes =
        imagePrefixes.stream()
            .map(prefix -> "'" + prefix + "'")
            .collect(java.util.stream.Collectors.joining(", ", "[", "]"));
    String matches =
        "(c, "
            + prefixes
            + ".exists(p, c.image.startsWith(p) || c.image.startsWith('docker.io/' + p)))";
    String agent =
        "-javaagent:"
            + COVERAGE_NODE_PATH
            + "/jacocoagent.jar=destfile="
            + COVERAGE_NODE_PATH
            + "/jacoco.exec,append=true,includes=com.forwardmeasure.*";
    return """
    apiVersion: admissionregistration.k8s.io/v1
    kind: MutatingAdmissionPolicy
    metadata:
      name: forwardmeasure-jacoco
    spec:
      matchConstraints:
        resourceRules:
          - apiGroups: [""]
            apiVersions: ["v1"]
            operations: ["CREATE"]
            resources: ["pods"]
      matchConditions:
        - name: forwardmeasure-image
          expression: "object.spec.containers.exists%1$s"
      failurePolicy: Fail
      reinvocationPolicy: Never
      mutations:
        - patchType: ApplyConfiguration
          applyConfiguration:
            expression: >
              Object{
                metadata: Object.metadata{labels: {"%2$s": "injected"}},
                spec: Object.spec{
                  volumes: [Object.spec.volumes{
                    name: "%3$s",
                    hostPath: Object.spec.volumes.hostPath{path: "%4$s", type: "Directory"}
                  }],
                  containers: object.spec.containers.filter%1$s.map(c,
                    Object.spec.containers{
                      name: c.name,
                      volumeMounts: [Object.spec.containers.volumeMounts{
                        name: "%3$s", mountPath: "%4$s"
                      }],
                      env: [Object.spec.containers.env{
                        name: "JAVA_TOOL_OPTIONS",
                        value: (has(c.env)
                            ? c.env.filter(e, e.name == "JAVA_TOOL_OPTIONS" && has(e.value))
                                .map(e, e.value + " ").join("")
                            : "") + "%5$s"
                      }]
                    })
                }
              }
    ---
    apiVersion: admissionregistration.k8s.io/v1
    kind: MutatingAdmissionPolicyBinding
    metadata:
      name: forwardmeasure-jacoco
    spec:
      policyName: forwardmeasure-jacoco
    """
        .formatted(matches, JACOCO_POD_LABEL, COVERAGE_VOLUME, COVERAGE_NODE_PATH, agent);
  }

  private String kubectl(String... args) {
    String[] command = new String[args.length + 1];
    command[0] = "kubectl";
    System.arraycopy(args, 0, command, 1, args.length);
    try {
      Container.ExecResult result = container.execInContainer(command);
      if (result.getExitCode() != 0)
        throw new IllegalStateException(
            String.join(" ", command)
                + " exited "
                + result.getExitCode()
                + ": "
                + result.getStdout()
                + result.getStderr());
      return result.getStdout();
    } catch (IOException failure) {
      throw new IllegalStateException(String.join(" ", command) + " failed", failure);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(String.join(" ", command) + " interrupted", failure);
    }
  }

  /** The raw kubeconfig YAML for the running cluster, reachable from the test host. */
  public String kubeConfigYaml() {
    ensureStarted();
    return container.getKubeConfigYaml();
  }

  /**
   * A new {@link KubernetesClient} built from this cluster's kubeconfig. Each call returns an
   * independent client - callers own closing whatever they create.
   */
  public KubernetesClient createClient() {
    return new KubernetesClientBuilder()
        .withConfig(Config.fromKubeconfig(kubeConfigYaml()))
        .build();
  }

  /** The host the cluster's published ports are reachable on from the test (Docker's host). */
  public String host() {
    ensureStarted();
    return container.getHost();
  }

  /**
   * Where a node port published with {@link #withExposedNodePorts(int...)} is on {@link #host()}.
   */
  public int mappedPort(int nodePort) {
    ensureStarted();
    return container.getMappedPort(nodePort);
  }

  /**
   * The node container's Docker id: {@code docker exec -i <id> ctr ...} reaches its containerd,
   * which is how an installer imports locally built images.
   */
  public String containerId() {
    ensureStarted();
    return container.getContainerId();
  }

  public KubernetesContainerConfiguration configuration() {
    return configuration;
  }

  public boolean isRunning() {
    return started && container.isRunning();
  }

  /**
   * Makes a locally-built (host {@code docker images}) image available to this cluster's own
   * containerd, with no registry round-trip - a real Job/Deployment can then reference it by plain
   * {@code image:tag}, no imagePullSecret needed. K3s's own pod network can't see the host Docker
   * daemon's image cache, so a plain {@code docker build} on the host is otherwise invisible here.
   * Mirrors the recipe forwardmeasure-entity-intelligence's own {@code
   * IngestionPipelineFowfK3sVerificationTest} had to hand-roll against a raw {@code K3sContainer}
   * because this class didn't expose one - added here so every {@code @WithKubernetesContainer}
   * consumer gets it for free instead of re-deriving it.
   */
  public void loadImage(String image) {
    ensureStarted();
    Objects.requireNonNull(image, "image");
    try {
      Path tar = Files.createTempFile("k3s-load-image", ".tar");
      try {
        Process save =
            new ProcessBuilder("docker", "save", "-o", tar.toString(), image).inheritIO().start();
        int exitCode = save.waitFor();
        if (exitCode != 0) {
          throw new IllegalStateException("docker save exited " + exitCode + " for " + image);
        }
        String remotePath = "/tmp/" + tar.getFileName();
        container.copyFileToContainer(MountableFile.forHostPath(tar), remotePath);
        Container.ExecResult result =
            container.execInContainer("ctr", "images", "import", remotePath);
        if (result.getExitCode() != 0) {
          throw new IllegalStateException(
              "ctr images import failed for "
                  + image
                  + ": "
                  + result.getStdout()
                  + result.getStderr());
        }
      } finally {
        Files.deleteIfExists(tar);
      }
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted loading image " + image + " into K3s", failure);
    } catch (IOException failure) {
      throw new IllegalStateException("Failed to load image " + image + " into K3s", failure);
    }
  }

  /**
   * Same as {@link #loadImage} (a locally-built image, no registry round-trip), but for a Job/
   * Deployment dispatched against a policy that requires images to be {@code @sha256:}-pinned (this
   * org's own established convention - see {@code KubernetesJobPolicy}/{@code
   * KubernetesDeploymentPolicy}'s own sha256-digest-pinned allowlists) rather than a plain, mutable
   * tag. Returns a real, verified-resolvable digest reference for {@code image} - not a fabricated
   * one: {@code docker save}+{@code ctr images import} alone does *not* make an image resolvable by
   * its own manifest digest (confirmed empirically, 2026-09-24 - a bare {@code ctr run} against a
   * synthesized {@code repo@sha256:<digest>} reference right after import fails with "not found,"
   * even though {@code ctr images ls} already reports that exact digest against the plain-tagged
   * entry); an explicit {@code ctr images tag <plain> <digest-ref>} is required to actually alias
   * the already-imported content under that name, confirmed live to resolve afterward with zero
   * network access.
   *
   * @return {@code image}'s own repository, re-qualified with its real manifest digest (e.g. {@code
   *     forwardmeasure/foo:1.1.0} in, {@code forwardmeasure/foo@sha256:<64 hex>} out) - the string
   *     to use wherever a real Job/Deployment payload needs a digest-pinned reference.
   */
  public String loadImageAndPinDigest(String image) {
    loadImage(image);
    return pinDigest(
        image,
        command -> {
          var result = container.execInContainer(command);
          return new ImageCommandResult(
              result.getExitCode(), result.getStdout(), result.getStderr());
        });
  }

  @FunctionalInterface
  interface ImageCommand {
    ImageCommandResult execute(String... command) throws IOException, InterruptedException;
  }

  record ImageCommandResult(int exitCode, String stdout, String stderr) {}

  /** Command boundary shared by real containerd and deterministic failure-contract tests. */
  static String pinDigest(String image, ImageCommand command) {
    try {
      ImageCommandResult listed = command.execute("ctr", "images", "ls");
      if (listed.exitCode() != 0) {
        throw new IllegalStateException(
            "ctr images ls failed: " + listed.stdout() + listed.stderr());
      }
      String digest = null;
      String qualifiedRef = null;
      String imageWithDefaultTag = image;
      if (!image.contains("@") && image.lastIndexOf(':') <= image.lastIndexOf('/')) {
        imageWithDefaultTag += ":latest";
      }
      for (String line : listed.stdout().split("\n")) {
        if (line.isBlank()) continue;
        String[] fields = line.trim().split("\\s+");
        String ref = fields[0];
        // ctr images ls's own REF column normalizes an unqualified name (this org's own
        // convention throughout - no explicit registry host) onto its fully-qualified docker.io
        // form (confirmed live 2026-09-24: "forwardmeasure/foo:1.1.0" is imported as
        // "docker.io/forwardmeasure/foo:1.1.0") - matching the raw line's own prefix against the
        // unqualified image string therefore never matches; compare the REF field itself instead,
        // against the supplied reference or its implicit :latest form, exactly or as a path suffix
        // after any registry-host qualification. The qualified form
        // is also what "ctr images tag" itself needs as its own source argument below - the
        // unqualified image string isn't a real, resolvable reference inside containerd at all.
        if (!matchesImageReference(ref, image) && !matchesImageReference(ref, imageWithDefaultTag))
          continue;
        for (String field : fields) {
          if (field.matches("sha256:[0-9a-f]{64}")) {
            digest = field;
            qualifiedRef = ref;
            break;
          }
        }
      }
      if (digest == null) {
        throw new IllegalStateException(
            "Could not find " + image + "'s own manifest digest in: " + listed.stdout());
      }
      String repository =
          qualifiedRef.contains("@")
              ? qualifiedRef.substring(0, qualifiedRef.indexOf('@'))
              : qualifiedRef;
      int lastColon = repository.lastIndexOf(':');
      int lastSlash = repository.lastIndexOf('/');
      if (lastColon > lastSlash) {
        repository = repository.substring(0, lastColon);
      }
      String digestReference = repository + "@" + digest;
      ImageCommandResult tagged =
          command.execute("ctr", "images", "tag", qualifiedRef, digestReference);
      if (tagged.exitCode() != 0) {
        throw new IllegalStateException(
            "ctr images tag failed for "
                + digestReference
                + ": "
                + tagged.stdout()
                + tagged.stderr());
      }
      return digestReference;
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "Interrupted pinning a digest reference for " + image + " in K3s", failure);
    } catch (IOException failure) {
      throw new IllegalStateException(
          "Failed to pin a digest reference for " + image + " in K3s", failure);
    }
  }

  private static boolean matchesImageReference(String ref, String image) {
    return ref.equals(image) || ref.endsWith("/" + image);
  }

  @Override
  public synchronized void close() {
    if (!closed) {
      try {
        if (isRunning()) collectJacocoCoverage();
      } finally {
        container.close();
        started = false;
        closed = true;
      }
    }
  }

  private void ensureStarted() {
    if (!isRunning()) {
      throw new IllegalStateException("Kubernetes test container is not running");
    }
  }
}

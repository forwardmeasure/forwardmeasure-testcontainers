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

import com.forwardmeasure.testcontainers.kubernetes.KubernetesTestContainer;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The whole ForwardMeasure platform in one K3s Testcontainer, installed the one way it is installed
 * anywhere: forwardmeasure-platform's {@code deploy/install-platform.sh --environment k3s} and
 * every product's Helm charts, run against the container's kubeconfig. Nothing here deploys a
 * release, creates a database or writes a manifest: the installer imports the locally built images
 * into the node (through {@code docker exec -i <node> ctr}), generates the installation's
 * credentials, and installs every release with its readiness checks.
 *
 * <p>Once {@link #start()} returns, the platform answers through its gateway: {@link
 * #gatewayBaseUrl()} is the tenant's host on the port the node publishes, its names resolve in this
 * JVM ({@link LocalDomains}), and {@link #sslContext()} trusts the cluster's local CA beside the
 * public roots. The cluster is throwaway: {@link #close()} removes it, and the GCP clusters are
 * never touched (the installer runs with this cluster's kubeconfig only, and its preflight refuses
 * a cloud context).
 */
public final class PlatformK3sDeployment implements AutoCloseable {

  private static final Logger LOGGER = LoggerFactory.getLogger(PlatformK3sDeployment.class);

  /**
   * The local CA's root (releases/platform-certificates/k3s: Secret <gateway.clusterIssuer>-root).
   */
  static final String CA_NAMESPACE = "cert-manager";

  static final String CA_SECRET = "platform-local-ca-root";

  /** The platform administrator Keycloak's bootstrap creates (identity.bootstrapSecret). */
  static final String ADMINISTRATOR = "platform-admin";

  static final String ADMINISTRATOR_NAMESPACE = "keycloak";

  static final String ADMINISTRATOR_SECRET = "keycloak-bootstrap-admin-user-credentials";

  /** Studio's public client and the platform's realm (shared identity values). */
  static final String PUBLIC_CLIENT = "forwardmeasure-public";

  static final String REALM = "forwardmeasure";

  /**
   * Variables of the caller's environment the installer must not inherit: each run resolves its
   * own.
   */
  static final List<String> RUN_SCOPED =
      List.of(
          "FORWARDMEASURE_RESOLVED_SELECTION",
          "FORWARDMEASURE_CREDENTIAL_FINGERPRINTS",
          "FORWARDMEASURE_LOCAL_IMAGE_DIGESTS",
          "FORWARDMEASURE_K3S_CREDENTIALS",
          "FORWARDMEASURE_INSTALL_PREPARED",
          "FORWARDMEASURE_INSTALL_RUN",
          "FORWARDMEASURE_ENVIRONMENT_VALUES_DIR",
          "FORWARDMEASURE_SECRET_INVENTORY",
          "KUBECONFIG");

  private final PlatformDeploymentConfiguration configuration;

  private final KubernetesTestContainer kubernetes;

  private Path kubeconfig;

  private SSLContext sslContext;

  private String caCertificate;

  private boolean started;

  public PlatformK3sDeployment(PlatformDeploymentConfiguration configuration) {
    this.configuration = Objects.requireNonNull(configuration, "configuration");
    this.kubernetes =
        new KubernetesTestContainer()
            .withServerArguments("--kubelet-arg=max-pods=" + configuration.maxPods())
            .withExposedNodePorts(443, 80)
            .withResources(configuration.nodeMemoryBytes(), configuration.nodeCpus());
  }

  /** Starts the node, installs the platform into it and waits until its gateway answers. */
  public synchronized PlatformK3sDeployment start() {
    if (started) return this;
    try {
      Files.createDirectories(configuration.stateDirectory());
      kubernetes.start();
      kubeconfig = configuration.stateDirectory().resolve("kubeconfig");
      Files.writeString(kubeconfig, kubernetes.kubeConfigYaml());
      Files.setPosixFilePermissions(kubeconfig, PosixFilePermissions.fromString("rw-------"));
      LocalDomains.register(configuration.domain(), InetAddress.getByName(kubernetes.host()));
      install();
      caCertificate = readCaCertificate();
      sslContext = trusting(caCertificate);
      awaitGateway();
      started = true;
      LOGGER.info(
          "Platform installed in K3s ({} on {}): {}",
          configuration.engine(),
          configuration.framework(),
          gatewayBaseUrl());
      return this;
    } catch (IOException failure) {
      close();
      throw new UncheckedIOException("Could not prepare the K3s deployment", failure);
    } catch (RuntimeException | Error failure) {
      close();
      throw failure;
    }
  }

  /** The installer, as the platform's own runbook runs it, against this cluster only. */
  private void install() throws IOException {
    List<String> command = installerCommand(configuration);
    Map<String, String> environment =
        installerEnvironment(configuration, System.getenv(), kubeconfig, kubernetes.containerId());
    ProcessBuilder builder =
        new ProcessBuilder(command)
            .directory(configuration.workspace().toFile())
            .redirectErrorStream(true);
    builder.environment().clear();
    builder.environment().putAll(environment);
    Path log = configuration.stateDirectory().resolve("install.log");
    LOGGER.info("Installing the platform: {} (log {})", String.join(" ", command), log);
    Process process = builder.start();
    Deque<String> tail = new ArrayDeque<>();
    Thread reader =
        Thread.ofPlatform()
            .name("platform-installer-output")
            .start(() -> copy(process.getInputStream(), log, tail));
    try {
      if (!process.waitFor(configuration.installTimeout().toSeconds(), TimeUnit.SECONDS)) {
        process.destroyForcibly();
        throw new IllegalStateException(
            "The installer did not finish within "
                + configuration.installTimeout()
                + "; log "
                + log
                + tailOf(tail));
      }
      reader.join(TimeUnit.SECONDS.toMillis(30));
      if (process.exitValue() != 0)
        throw new IllegalStateException(
            "The installer exited " + process.exitValue() + "; log " + log + tailOf(tail));
    } catch (InterruptedException interrupted) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while the installer ran", interrupted);
    }
  }

  static List<String> installerCommand(PlatformDeploymentConfiguration configuration) {
    return List.of(
        "bash", configuration.installer().toString(), "--environment", configuration.environment());
  }

  /**
   * What the installer runs with: the caller's environment (PATH, HOME, Docker's settings) without
   * any run-scoped installer variable, this cluster's kubeconfig as the only one, the selection,
   * the node to import images into, this deployment's own state, and the configured extras.
   */
  static Map<String, String> installerEnvironment(
      PlatformDeploymentConfiguration configuration,
      Map<String, String> inherited,
      Path kubeconfig,
      String nodeContainerId) {
    if (nodeContainerId == null || !nodeContainerId.matches("[0-9a-f]{12,64}"))
      throw new IllegalArgumentException("Invalid node container id: " + nodeContainerId);
    var environment = new LinkedHashMap<String, String>(inherited);
    RUN_SCOPED.forEach(environment::remove);
    environment.putAll(configuration.installerEnvironment());
    environment.put("KUBECONFIG", kubeconfig.toString());
    environment.put("FORWARDMEASURE_ENGINE", configuration.engine());
    environment.put("FORWARDMEASURE_FRAMEWORK", configuration.framework());
    environment.put("FORWARDMEASURE_K3S_NODE_COMMAND", "docker exec -i " + nodeContainerId);
    environment.put(
        "FORWARDMEASURE_INSTALL_STATE",
        configuration.stateDirectory().resolve("install").toString());
    return environment;
  }

  private static void copy(InputStream output, Path log, Deque<String> tail) {
    try (var lines = new BufferedReader(new InputStreamReader(output, StandardCharsets.UTF_8));
        Writer file = Files.newBufferedWriter(log, StandardCharsets.UTF_8)) {
      String line;
      while ((line = lines.readLine()) != null) {
        file.write(line);
        file.write('\n');
        file.flush();
        LOGGER.info("[install] {}", line);
        synchronized (tail) {
          tail.addLast(line);
          if (tail.size() > 60) tail.removeFirst();
        }
      }
    } catch (IOException failure) {
      LOGGER.warn("Could not keep the installer's output in {}: {}", log, failure.toString());
    }
  }

  private static String tailOf(Deque<String> tail) {
    synchronized (tail) {
      return tail.isEmpty() ? "" : "; its last lines:\n  " + String.join("\n  ", tail);
    }
  }

  private String readCaCertificate() {
    try (KubernetesClient client = kubernetes.createClient()) {
      Secret secret = client.secrets().inNamespace(CA_NAMESPACE).withName(CA_SECRET).get();
      if (secret == null || secret.getData() == null || !secret.getData().containsKey("ca.crt"))
        throw new IllegalStateException(
            "The cluster has no local CA ("
                + CA_NAMESPACE
                + "/"
                + CA_SECRET
                + " ca.crt): platform-certificates did not issue it");
      return new String(
          Base64.getDecoder().decode(secret.getData().get("ca.crt")), StandardCharsets.US_ASCII);
    }
  }

  /** The public roots of this JVM plus the cluster's local CA. */
  static SSLContext trusting(String caPem) {
    try {
      KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
      store.load(null, null);
      TrustManagerFactory defaults =
          TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      defaults.init((KeyStore) null);
      int index = 0;
      for (var manager : defaults.getTrustManagers()) {
        if (manager instanceof javax.net.ssl.X509TrustManager x509)
          for (X509Certificate issuer : x509.getAcceptedIssuers())
            store.setCertificateEntry("public-" + index++, issuer);
      }
      var certificates =
          CertificateFactory.getInstance("X.509")
              .generateCertificates(
                  new ByteArrayInputStream(caPem.getBytes(StandardCharsets.US_ASCII)));
      if (certificates.isEmpty())
        throw new IllegalArgumentException("The local CA holds no certificate");
      for (var certificate : certificates)
        store.setCertificateEntry("local-ca-" + index++, certificate);
      TrustManagerFactory factory =
          TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      factory.init(store);
      SSLContext context = SSLContext.getInstance("TLS");
      context.init(null, factory.getTrustManagers(), null);
      return context;
    } catch (GeneralSecurityException | IOException failure) {
      throw new IllegalStateException("Could not trust the cluster's local CA", failure);
    }
  }

  /** Keycloak's discovery document through the gateway: TLS, DNS, routing and identity all up. */
  private void awaitGateway() {
    HttpClient http =
        HttpClient.newBuilder()
            .sslContext(sslContext)
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    URI discovery =
        local(URI.create(authBaseUrl() + "/realms/" + REALM + "/.well-known/openid-configuration"));
    long deadline = System.nanoTime() + Duration.ofMinutes(10).toNanos();
    String last = "no answer";
    while (System.nanoTime() < deadline) {
      try {
        var response =
            http.send(
                HttpRequest.newBuilder(discovery).timeout(Duration.ofSeconds(20)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 200) return;
        last = "HTTP " + response.statusCode();
      } catch (IOException failure) {
        last = failure.toString();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted while waiting for the gateway", interrupted);
      }
      try {
        Thread.sleep(5_000);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted while waiting for the gateway", interrupted);
      }
    }
    throw new IllegalStateException("The gateway never served " + discovery + ": " + last);
  }

  /**
   * {@code uri} as this test reaches it: a host under the platform's domain on its default port
   * (443, or 80 for http) goes to the port the node publishes it on. Everything else is unchanged.
   */
  public URI local(URI uri) {
    return local(
        uri, configuration.domain(), kubernetes.mappedPort(443), kubernetes.mappedPort(80));
  }

  static URI local(URI uri, String domain, int httpsPort, int httpPort) {
    String host = uri.getHost();
    if (host == null || !(host.equals(domain) || host.endsWith("." + domain))) return uri;
    boolean https = "https".equals(uri.getScheme());
    int defaultPort = https ? 443 : 80;
    if (uri.getPort() != -1 && uri.getPort() != defaultPort) return uri;
    return URI.create(
        uri.getScheme()
            + "://"
            + (uri.getRawUserInfo() == null ? "" : uri.getRawUserInfo() + "@")
            + host
            + ":"
            + (https ? httpsPort : httpPort)
            + (uri.getRawPath() == null ? "" : uri.getRawPath())
            + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery())
            + (uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment()));
  }

  /**
   * A refresh token of {@code username}, issued for this deployment's tenant (Studio's sign-in).
   */
  public String refreshToken(String username, String password) {
    ensureStarted();
    return new KeycloakSignIn(
            URI.create(authBaseUrl() + "/realms/" + REALM), PUBLIC_CLIENT, this::local, sslContext)
        .refreshToken(
            username, password, "openid offline_access organization:" + configuration.tenant());
  }

  /**
   * A refresh token of the platform administrator Keycloak's bootstrap creates, who holds the
   * bootstrap tenant's roles (this deployment's tenant): its password is the installation's own
   * generated one, read from the cluster.
   */
  public String administratorRefreshToken() {
    ensureStarted();
    String password;
    try (KubernetesClient client = kubernetes.createClient()) {
      Secret secret =
          client
              .secrets()
              .inNamespace(ADMINISTRATOR_NAMESPACE)
              .withName(ADMINISTRATOR_SECRET)
              .get();
      if (secret == null || secret.getData() == null || !secret.getData().containsKey("password"))
        throw new IllegalStateException(
            "The cluster has no "
                + ADMINISTRATOR_NAMESPACE
                + "/"
                + ADMINISTRATOR_SECRET
                + " password");
      password =
          new String(
              Base64.getDecoder().decode(secret.getData().get("password")), StandardCharsets.UTF_8);
    }
    return refreshToken(ADMINISTRATOR, password);
  }

  public PlatformDeploymentConfiguration configuration() {
    return configuration;
  }

  public Path kubeconfig() {
    ensureStarted();
    return kubeconfig;
  }

  public String environment() {
    return configuration.environment();
  }

  /** The tenant's host on the port the node publishes the gateway's 443 on. */
  public URI gatewayBaseUrl() {
    return local(URI.create("https://" + configuration.tenant() + "." + configuration.domain()));
  }

  /** Keycloak's host (auth.&lt;domain&gt;) on the port the node publishes the gateway's 443 on. */
  public URI authBaseUrl() {
    return local(URI.create("https://auth." + configuration.domain()));
  }

  public SSLContext sslContext() {
    ensureStarted();
    return sslContext;
  }

  /** The cluster's local CA, PEM. */
  public String caCertificate() {
    ensureStarted();
    return caCertificate;
  }

  public KubernetesClient createClient() {
    return kubernetes.createClient();
  }

  private void ensureStarted() {
    if (!started) throw new IllegalStateException("The platform deployment has not started");
  }

  @Override
  public synchronized void close() {
    started = false;
    try {
      LocalDomains.unregister(configuration.domain());
    } finally {
      kubernetes.close();
    }
  }
}

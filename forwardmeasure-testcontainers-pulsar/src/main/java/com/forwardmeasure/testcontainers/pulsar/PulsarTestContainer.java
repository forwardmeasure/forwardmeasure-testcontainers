/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.forwardmeasure.testcontainers.pulsar;

import java.time.Duration;
import java.util.Objects;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;

/** Explicitly owned Apache Pulsar standalone container with host and network endpoints. */
public final class PulsarTestContainer implements AutoCloseable {
  public static final int BROKER_PORT = 6650;
  public static final int HTTP_PORT = 8080;

  private final PulsarContainerConfiguration configuration;
  private final GenericContainer<?> container;
  private boolean started;
  private boolean closed;

  public PulsarTestContainer() {
    this(PulsarContainerConfiguration.defaults());
  }

  public PulsarTestContainer(PulsarContainerConfiguration configuration) {
    this.configuration = Objects.requireNonNull(configuration, "configuration");
    container =
        new GenericContainer<>(configuration.image())
            .withEnv("PULSAR_MEM", "-Xms256m -Xmx512m -XX:MaxDirectMemorySize=256m")
            .withCommand(
                "sh",
                "-c",
                "bin/apply-config-from-env.py conf/standalone.conf"
                    + " && exec bin/pulsar standalone -nfw -nss")
            .withExposedPorts(BROKER_PORT, HTTP_PORT)
            .waitingFor(Wait.forLogMessage(".*messaging service is ready.*", 1))
            .withStartupTimeout(Duration.ofMinutes(4));
    configuration
        .networkId()
        .ifPresent(networkId -> container.withNetwork(existingNetwork(networkId)));
    if (!configuration.networkAliases().isEmpty()) {
      container.withNetworkAliases(configuration.networkAliases().toArray(String[]::new));
    }
  }

  public synchronized PulsarTestContainer start() {
    if (closed) throw new IllegalStateException("Pulsar test container has been closed");
    if (!started) {
      try {
        container.start();
        initializeDefaultNamespace();
        started = true;
      } catch (RuntimeException | Error | java.io.IOException | InterruptedException failure) {
        container.close();
        closed = true;
        if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
        if (failure instanceof RuntimeException runtime) throw runtime;
        if (failure instanceof Error error) throw error;
        throw new IllegalStateException("Cannot initialize Pulsar test namespace", failure);
      }
    }
    return this;
  }

  public String serviceUrl() {
    ensureStarted();
    return "pulsar://" + container.getHost() + ":" + container.getMappedPort(BROKER_PORT);
  }

  public String httpServiceUrl() {
    ensureStarted();
    return "http://" + container.getHost() + ":" + container.getMappedPort(HTTP_PORT);
  }

  public String networkServiceUrl() {
    ensureStarted();
    if (configuration.networkAliases().isEmpty()) {
      throw new IllegalStateException("No Pulsar container network alias is configured");
    }
    return "pulsar://" + configuration.networkAliases().getFirst() + ":" + BROKER_PORT;
  }

  public String containerName() {
    ensureStarted();
    return container.getContainerName();
  }

  public PulsarContainerConfiguration configuration() {
    return configuration;
  }

  public boolean isRunning() {
    return started && container.isRunning();
  }

  @Override
  public synchronized void close() {
    if (!closed) {
      container.close();
      started = false;
      closed = true;
    }
  }

  private Network existingNetwork(String networkId) {
    return new Network() {
      @Override
      public String getId() {
        return networkId;
      }

      @Override
      public void close() {}
    };
  }

  private void initializeDefaultNamespace() throws java.io.IOException, InterruptedException {
    requireCreated(
        "Creating Pulsar public tenant",
        container.execInContainer(
            "bin/pulsar-admin",
            "--admin-url",
            "http://127.0.0.1:8080",
            "tenants",
            "create",
            "public",
            "--allowed-clusters",
            "standalone",
            "--admin-roles",
            "admin"));
    requireCreated(
        "Creating Pulsar public/default namespace",
        container.execInContainer(
            "bin/pulsar-admin",
            "--admin-url",
            "http://127.0.0.1:8080",
            "namespaces",
            "create",
            "public/default"));
  }

  private static void requireCreated(
      String operation, org.testcontainers.containers.Container.ExecResult result) {
    String detail = result.getStdout() + result.getStderr();
    if (result.getExitCode() != 0
        && !detail.toLowerCase(java.util.Locale.ROOT).contains("already exist")) {
      throw new IllegalStateException(operation + " failed: " + result.getStderr());
    }
  }

  private void ensureStarted() {
    if (!isRunning()) throw new IllegalStateException("Pulsar test container is not running");
  }
}

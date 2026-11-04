/*
 * Licensed to the Apache Software Foundation (ASF) under one or more contributor license
 * agreements. See the NOTICE file distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file to You under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at https://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.
 * See the License for the specific language governing permissions and limitations under the License.
 */
package com.forwardmeasure.testcontainers.valkey;

import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;

/** Explicitly owned Valkey Bundle fixture that proves JSON and Search modules are loaded. */
public final class ValkeySearchTestContainer implements AutoCloseable {
  public static final String DEFAULT_IMAGE = "valkey/valkey-bundle:9.1.1";
  private static final int PORT = 6379;

  private final GenericContainer<?> container;
  private final String password;
  private boolean started;
  private boolean closed;

  public ValkeySearchTestContainer(String password) {
    this(null, null, password);
  }

  public ValkeySearchTestContainer(Network network, String alias, String password) {
    this.password = Objects.requireNonNull(password, "password");
    if (password.isBlank()) throw new IllegalArgumentException("password must not be blank");
    if (network != null && (alias == null || alias.isBlank())) {
      throw new IllegalArgumentException("alias must not be blank when a network is supplied");
    }
    container =
        new GenericContainer<>(DEFAULT_IMAGE)
            .withExposedPorts(PORT)
            .withCommand("--requirepass", password)
            .withCreateContainerCmdModifier(
                command -> command.getHostConfig().withMemory(512L * 1024 * 1024))
            .waitingFor(Wait.forListeningPort());
    if (network != null) container.withNetwork(network).withNetworkAliases(alias);
  }

  public synchronized ValkeySearchTestContainer start() {
    if (closed) throw new IllegalStateException("Valkey Search test container has been closed");
    if (!started) {
      try {
        container.start();
        started = true;
        verifyModules();
      } catch (RuntimeException | Error failure) {
        close();
        throw failure;
      }
    }
    return this;
  }

  public String host() {
    ensureStarted();
    return container.getHost();
  }

  public int port() {
    ensureStarted();
    return container.getMappedPort(PORT);
  }

  public String password() {
    return password;
  }

  public boolean searchReady() {
    ensureStarted();
    try {
      String loadedModules = modules();
      return loadedModules.contains("search") && loadedModules.contains("json");
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Failed to inspect Valkey modules", failure);
    } catch (IOException failure) {
      throw new IllegalStateException("Failed to inspect Valkey modules", failure);
    }
  }

  private void verifyModules() {
    if (!searchReady()) {
      throw new IllegalStateException("Valkey Bundle did not load both Search and JSON modules");
    }
  }

  private String modules() throws IOException, InterruptedException {
    var result =
        container.execInContainer(
            "valkey-cli", "--no-auth-warning", "-a", password, "MODULE", "LIST");
    if (result.getExitCode() != 0) {
      throw new IllegalStateException("Valkey MODULE LIST failed: " + result.getStderr());
    }
    return result.getStdout().toLowerCase(Locale.ROOT);
  }

  private void ensureStarted() {
    if (!started || closed) {
      throw new IllegalStateException("Valkey Search test container is not running");
    }
  }

  @Override
  public synchronized void close() {
    if (closed) return;
    closed = true;
    container.close();
    started = false;
  }
}

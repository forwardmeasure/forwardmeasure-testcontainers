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
package com.forwardmeasure.testcontainers.docling;

import java.net.URI;
import java.util.Objects;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

/**
 * An explicitly owned docling-serve Testcontainer: the converter the platform runs, at the image
 * and settings it deploys. {@link #baseUrl()} is where its OpenAPI document's operations are served
 * (the address the platform's HTTP endpoint route gives docling-serve's document). A document it
 * converts must be served over HTTP from a host port named in the configuration, addressed as
 * {@link #HOST_ALIAS}.
 */
public final class DoclingTestContainer implements AutoCloseable {

  public static final int API_PORT = 5001;

  /** The name the container reaches the test's host by. */
  public static final String HOST_ALIAS = "host.testcontainers.internal";

  private final DoclingContainerConfiguration configuration;

  private final GenericContainer<?> container;

  private boolean started;

  private boolean closed;

  public DoclingTestContainer() {
    this(DoclingContainerConfiguration.defaults());
  }

  public DoclingTestContainer(DoclingContainerConfiguration configuration) {
    this.configuration = Objects.requireNonNull(configuration, "configuration");
    this.container =
        new GenericContainer<>(configuration.image())
            .withEnv(configuration.environment())
            .withExposedPorts(API_PORT)
            .withAccessToHost(!configuration.hostPorts().isEmpty())
            .waitingFor(
                Wait.forHttp("/ready")
                    .forPort(API_PORT)
                    .withStartupTimeout(configuration.startupTimeout()));
    if (!configuration.hostPorts().isEmpty()) {
      // docling-core fetches only from globally routable addresses; the test's host is private.
      // The override (sitecustomize.py, imported at Python start-up) admits only the addresses
      // HOST_ALIAS resolves to, and leaves every other URL to docling-core's own guard.
      container.withCopyToContainer(
          MountableFile.forClasspathResource(
              "com/forwardmeasure/testcontainers/docling/sitecustomize.py"),
          SITE_PACKAGES + "/sitecustomize.py");
    }
  }

  /** The pinned image's Python site-packages, where Python imports sitecustomize from. */
  static final String SITE_PACKAGES = "/opt/app-root/lib/python3.12/site-packages";

  public synchronized DoclingTestContainer start() {
    if (closed) {
      throw new IllegalStateException("Docling test container has been closed");
    }
    if (!started) {
      try {
        // Exposed before the container starts: the host gateway is attached at creation.
        configuration.hostPorts().forEach(port -> Testcontainers.exposeHostPorts(port));
        container.start();
        started = true;
      } catch (RuntimeException | Error failure) {
        container.close();
        closed = true;
        throw failure;
      }
    }
    return this;
  }

  /** The base URL docling-serve's operations are served at, from the test's host. */
  public URI baseUrl() {
    ensureStarted();
    return URI.create("http://" + container.getHost() + ':' + container.getMappedPort(API_PORT));
  }

  /** The URL the container fetches {@code path} on host port {@code port} by. */
  public static URI hostUrl(int port, String path) {
    if (!path.startsWith("/")) {
      throw new IllegalArgumentException("A host path starts with /: " + path);
    }
    return URI.create("http://" + HOST_ALIAS + ':' + port + path);
  }

  /** The container's log so far, for a failing test's diagnostic. */
  public String logs() {
    return container.getLogs();
  }

  public DoclingContainerConfiguration configuration() {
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

  private void ensureStarted() {
    if (!isRunning()) {
      throw new IllegalStateException("Docling test container is not running");
    }
  }
}

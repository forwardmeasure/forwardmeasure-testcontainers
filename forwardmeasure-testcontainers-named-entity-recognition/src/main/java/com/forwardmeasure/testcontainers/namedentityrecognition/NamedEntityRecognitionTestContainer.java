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
package com.forwardmeasure.testcontainers.namedentityrecognition;

import java.net.URI;
import java.util.Objects;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * An explicitly owned named-entity-recognition Testcontainer: the platform's GLiNER predictor.
 * {@link #apiBaseUrl()} is where its API is served, the address the platform's HTTP endpoint route
 * gives the named-entity-recognition logical API (its predictor serves the API under {@value
 * #API_PREFIX}).
 */
public final class NamedEntityRecognitionTestContainer implements AutoCloseable {

  public static final int API_PORT = 8080;

  public static final String API_PREFIX = "/api/v1/named-entity-recognition";

  private final NamedEntityRecognitionContainerConfiguration configuration;

  private final GenericContainer<?> container;

  private boolean started;

  private boolean closed;

  public NamedEntityRecognitionTestContainer() {
    this(NamedEntityRecognitionContainerConfiguration.defaults());
  }

  public NamedEntityRecognitionTestContainer(
      NamedEntityRecognitionContainerConfiguration configuration) {
    this.configuration = Objects.requireNonNull(configuration, "configuration");
    this.container =
        new GenericContainer<>(configuration.image())
            .withEnv(configuration.environment())
            .withExposedPorts(API_PORT)
            .waitingFor(
                Wait.forHttp("/q/health/ready")
                    .forPort(API_PORT)
                    .withStartupTimeout(configuration.startupTimeout()));
  }

  public synchronized NamedEntityRecognitionTestContainer start() {
    if (closed) {
      throw new IllegalStateException("Named-entity-recognition test container has been closed");
    }
    if (!started) {
      try {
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

  /** The base URL of the API, from the test's host: {@code http://<host>:<port>/api/v1/...}. */
  public URI apiBaseUrl() {
    ensureStarted();
    return URI.create(
        "http://" + container.getHost() + ':' + container.getMappedPort(API_PORT) + API_PREFIX);
  }

  /** The container's log so far, for a failing test's diagnostic. */
  public String logs() {
    return container.getLogs();
  }

  public NamedEntityRecognitionContainerConfiguration configuration() {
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
      throw new IllegalStateException("Named-entity-recognition test container is not running");
    }
  }
}

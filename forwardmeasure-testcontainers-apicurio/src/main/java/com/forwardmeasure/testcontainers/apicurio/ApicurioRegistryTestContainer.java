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
package com.forwardmeasure.testcontainers.apicurio;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * Apicurio Registry as the platform runs it: the platform BOM's {@code apicurio-registry.version},
 * every call authenticated by the realm's tokens (anonymous reads off), and authorized by the
 * caller's realm role read from its token (sr-readonly reads, sr-developer also writes, sr-admin
 * administers), with owner-only, group, and authenticated-read access off, as the
 * apicurio-registry-deployment chart configures it.
 *
 * <p>The registry validates tokens against {@code realmUrl}, which must be the issuer the tokens
 * name (a Keycloak container reached by its network alias, with that alias as its hostname).
 */
public final class ApicurioRegistryTestContainer implements AutoCloseable {
  /** Explicit image selection, for reviewing another registry release without changing defaults. */
  public static final String IMAGE_PROPERTY = "forwardmeasure.testcontainers.apicurio.image";

  /** The registry's API path. */
  public static final String API_PATH = "/apis/registry/v3";

  private static final int PORT = 8080;
  private static final int MANAGEMENT_PORT = 9000;

  private final String networkAlias;
  private final GenericContainer<?> container;

  /**
   * @param network the network the registry shares with Keycloak and the services under test
   * @param networkAlias the registry's name on that network
   * @param realmUrl the realm whose tokens the registry accepts ({@code
   *     http://<alias>:8080/realms/<realm>})
   * @param clientId the OIDC client the registry validates tokens for
   */
  public ApicurioRegistryTestContainer(
      Network network, String networkAlias, String realmUrl, String clientId) {
    Objects.requireNonNull(network, "network");
    this.networkAlias = required(networkAlias, "networkAlias");
    GenericContainer<?> registry = new GenericContainer<>(DockerImageName.parse(image()));
    securedEnvironment(realmUrl, clientId).forEach(registry::withEnv);
    this.container =
        registry
            .withNetwork(network)
            .withNetworkAliases(this.networkAlias)
            .withExposedPorts(PORT, MANAGEMENT_PORT)
            .waitingFor(
                Wait.forHttp("/health/ready")
                    .forPort(MANAGEMENT_PORT)
                    .withStartupTimeout(Duration.ofMinutes(3)));
  }

  /**
   * The registry's settings: authentication and role-based authorization on, roles from the token,
   * every other access path off. The same settings the platform's registry release applies.
   */
  public static Map<String, String> securedEnvironment(String realmUrl, String clientId) {
    Map<String, String> environment = new LinkedHashMap<>();
    environment.put("QUARKUS_OIDC_TENANT_ENABLED", "true");
    environment.put("QUARKUS_OIDC_AUTH_SERVER_URL", required(realmUrl, "realmUrl"));
    environment.put("QUARKUS_OIDC_CLIENT_ID", required(clientId, "clientId"));
    environment.put("APICURIO_AUTH_ANONYMOUS_READ_ACCESS_ENABLED", "false");
    environment.put("APICURIO_AUTH_AUTHENTICATED_READ_ACCESS_ENABLED", "false");
    environment.put("APICURIO_AUTH_OWNER_ONLY_AUTHORIZATION", "false");
    environment.put("APICURIO_AUTH_OWNER_ONLY_AUTHORIZATION_LIMIT_GROUP_ACCESS", "false");
    environment.put("APICURIO_AUTH_ROLE_BASED_AUTHORIZATION", "true");
    environment.put("APICURIO_AUTH_ROLE_SOURCE", "token");
    environment.put("APICURIO_AUTH_ROLES_ADMIN", "sr-admin");
    environment.put("APICURIO_AUTH_ROLES_DEVELOPER", "sr-developer");
    environment.put("APICURIO_AUTH_ROLES_READONLY", "sr-readonly");
    return environment;
  }

  public ApicurioRegistryTestContainer start() {
    container.start();
    return this;
  }

  /**
   * The registry's API as the host reaches it ({@code http://localhost:<port>/apis/registry/v3}).
   */
  public URI apiUrl() {
    return URI.create(
        "http://" + container.getHost() + ":" + container.getMappedPort(PORT) + API_PATH);
  }

  /** The registry's API as containers on its network reach it. */
  public URI networkApiUrl() {
    return URI.create("http://" + networkAlias + ":" + PORT + API_PATH);
  }

  /** The image this container runs. */
  public static String image() {
    String override = System.getProperty(IMAGE_PROPERTY);
    if (override != null) {
      return required(override, IMAGE_PROPERTY);
    }
    Properties properties = new Properties();
    try (var stream =
        ApicurioRegistryTestContainer.class.getResourceAsStream(
            "/apicurio-testcontainer.properties")) {
      if (stream == null) {
        throw new IllegalStateException("Missing apicurio-testcontainer.properties");
      }
      properties.load(stream);
      return required(properties.getProperty("image"), "image");
    } catch (java.io.IOException failure) {
      throw new IllegalStateException(
          "Unable to load the Apicurio test image configuration", failure);
    }
  }

  private static String required(String value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
    return value;
  }

  @Override
  public void close() {
    container.stop();
  }
}

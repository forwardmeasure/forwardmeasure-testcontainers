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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** What the registry runs as, checked without starting it. */
class ApicurioRegistryTestContainerTest {
  @Test
  void theImageIsTheRegistryThePlatformPins() {
    assertEquals("quay.io/apicurio/apicurio-registry:3.3.3", ApicurioRegistryTestContainer.image());
  }

  @Test
  void everyCallIsAuthenticatedAndAuthorizedByTheTokensRealmRole() {
    Map<String, String> environment =
        ApicurioRegistryTestContainer.securedEnvironment(
            "http://keycloak:8080/realms/forwardmeasure", "apicurio-registry");
    assertEquals(
        "http://keycloak:8080/realms/forwardmeasure",
        environment.get("QUARKUS_OIDC_AUTH_SERVER_URL"));
    assertEquals("apicurio-registry", environment.get("QUARKUS_OIDC_CLIENT_ID"));
    assertEquals("true", environment.get("QUARKUS_OIDC_TENANT_ENABLED"));
    assertEquals("false", environment.get("APICURIO_AUTH_ANONYMOUS_READ_ACCESS_ENABLED"));
    assertEquals("false", environment.get("APICURIO_AUTH_AUTHENTICATED_READ_ACCESS_ENABLED"));
    assertEquals("false", environment.get("APICURIO_AUTH_OWNER_ONLY_AUTHORIZATION"));
    assertEquals("true", environment.get("APICURIO_AUTH_ROLE_BASED_AUTHORIZATION"));
    assertEquals("token", environment.get("APICURIO_AUTH_ROLE_SOURCE"));
    assertEquals("sr-admin", environment.get("APICURIO_AUTH_ROLES_ADMIN"));
    assertEquals("sr-developer", environment.get("APICURIO_AUTH_ROLES_DEVELOPER"));
    assertEquals("sr-readonly", environment.get("APICURIO_AUTH_ROLES_READONLY"));
    assertThrows(
        IllegalArgumentException.class,
        () -> ApicurioRegistryTestContainer.securedEnvironment(" ", "apicurio-registry"));
  }
}

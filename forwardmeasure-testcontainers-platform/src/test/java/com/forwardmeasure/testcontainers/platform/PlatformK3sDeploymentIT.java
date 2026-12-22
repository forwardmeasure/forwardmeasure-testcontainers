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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The whole platform installed into one K3s Testcontainer by the real installer, for one engine and
 * framework (-Dplatform.k3s.engine, -Dplatform.k3s.framework; pekko-postgresql on Quarkus by
 * default). Starts Docker and a K3s node of 64 GiB (80 GiB for pekko-cassandra) and 16 CPUs,
 * imports every locally built image (./build.sh --skip-push first) and needs the four task-specific
 * LLM provider keys and FORWARDMEASURE_DOCKER_HUB_AUTH: it runs only with -Dplatform.k3s.it=true,
 * on a machine sized for it (forwardmeasure-platform docs/self-hosted-test-runners.md, "Run the
 * Demo Journey in K3s").
 */
class PlatformK3sDeploymentIT {

  @Test
  void theInstallerDeploysThePlatformItsGatewayAnswersAndItRecordsTheSelection() throws Exception {
    Path workspace =
        Path.of(System.getProperty("platform.k3s.workspace", "../..")).toAbsolutePath().normalize();
    String engine = System.getProperty("platform.k3s.engine", "pekko-postgresql");
    String framework = System.getProperty("platform.k3s.framework", "quarkus");
    Path state = Files.createTempDirectory("platform-k3s-");
    var configuration = PlatformDeploymentConfiguration.k3s(workspace, engine, framework, state);
    try (var platform = new PlatformK3sDeployment(configuration).start();
        var client = platform.createClient()) {
      var selection =
          client
              .configMaps()
              .inNamespace("forwardmeasure-platform")
              .withName("forwardmeasure-deployment-selection")
              .get();
      var recorded = new ObjectMapper().readTree(selection.getData().get("selection.json"));
      assertEquals("k3s", recorded.path("environment").asText());
      assertEquals(engine, recorded.path("engine").asText());
      assertEquals(framework, recorded.path("framework").asText());

      HttpClient http = HttpClient.newBuilder().sslContext(platform.sslContext()).build();
      var studio =
          http.send(
              HttpRequest.newBuilder(platform.gatewayBaseUrl().resolve("/ei/studio/"))
                  .GET()
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertTrue(
          studio.statusCode() < 500, "Studio through the tenant's gateway: " + studio.statusCode());
      String token = platform.administratorRefreshToken();
      assertFalse(token.isBlank());
    }
  }
}

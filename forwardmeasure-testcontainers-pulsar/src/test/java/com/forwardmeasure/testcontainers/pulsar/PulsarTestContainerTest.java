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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.pulsar.client.api.Message;
import org.apache.pulsar.client.api.PulsarClient;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Network;

class PulsarTestContainerTest {
  @Test
  void startsPulsarAndRoundTripsARealMessage() throws Exception {
    try (var pulsar = new PulsarTestContainer().start()) {
      assertSame(pulsar, pulsar.start());
      assertTrue(pulsar.isRunning());
      assertThrows(IllegalStateException.class, pulsar::networkServiceUrl);
      String topic = "persistent://public/default/test-" + UUID.randomUUID();
      try (PulsarClient client = PulsarClient.builder().serviceUrl(pulsar.serviceUrl()).build()) {
        try (var consumer =
            client.newConsumer().topic(topic).subscriptionName("verify").subscribe()) {
          try (var producer = client.newProducer().topic(topic).create()) {
            producer.send("hello-pulsar".getBytes(java.nio.charset.StandardCharsets.UTF_8));
          }
          Message<byte[]> received = consumer.receive(10, TimeUnit.SECONDS);
          assertEquals(
              "hello-pulsar",
              new String(received.getData(), java.nio.charset.StandardCharsets.UTF_8));
          consumer.acknowledge(received);
        }
      }
    }
  }

  @Test
  void networkAliasIsReachableByASiblingContainer() throws Exception {
    String alias = "pulsar-network-alias";
    try (Network network = Network.newNetwork();
        var pulsar =
            new PulsarTestContainer(
                    PulsarContainerConfiguration.defaults()
                        .withNetwork(network.getId(), List.of(alias)))
                .start()) {
      assertEquals("pulsar://" + alias + ":6650", pulsar.networkServiceUrl());
      try (var client =
          new org.testcontainers.containers.GenericContainer<>(
                  PulsarContainerConfiguration.DEFAULT_IMAGE)
              .withNetwork(network)
              .withCommand("sleep", "infinity")) {
        client.start();
        var result =
            client.execInContainer(
                "bin/pulsar-client",
                "--url",
                pulsar.networkServiceUrl(),
                "produce",
                "--messages",
                "hello-network",
                "--num-produce",
                "1",
                "persistent://public/default/network-" + UUID.randomUUID());
        assertEquals(0, result.getExitCode(), result.getStderr());
      }
    }
  }

  @Test
  void rejectsEndpointsBeforeStartupAndAfterClose() {
    var pulsar = new PulsarTestContainer();
    assertThrows(IllegalStateException.class, pulsar::serviceUrl);
    pulsar.close();
    assertFalse(pulsar.isRunning());
    assertThrows(IllegalStateException.class, pulsar::start);
  }

  @Test
  void configurationIsDefensive() {
    var aliases = new java.util.ArrayList<>(List.of("broker"));
    var config =
        new PulsarContainerConfiguration(
            PulsarContainerConfiguration.DEFAULT_IMAGE, java.util.Optional.of("network"), aliases);
    aliases.clear();
    assertEquals(List.of("broker"), config.networkAliases());
    assertThrows(IllegalArgumentException.class, () -> config.withNetwork(" ", List.of("broker")));
    assertThrows(IllegalArgumentException.class, () -> config.withNetwork("network", List.of(" ")));
    assertTrue(config.toString().contains("broker"));
  }
}

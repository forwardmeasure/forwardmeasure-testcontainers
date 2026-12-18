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

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.testcontainers.utility.DockerImageName;

/** Immutable configuration for one Apache Pulsar standalone test container. */
public record PulsarContainerConfiguration(
    DockerImageName image, Optional<String> networkId, List<String> networkAliases) {
  public static final DockerImageName DEFAULT_IMAGE =
      DockerImageName.parse("apachepulsar/pulsar:4.2.4");

  public PulsarContainerConfiguration {
    Objects.requireNonNull(image, "image");
    networkId =
        Objects.requireNonNull(networkId, "networkId").map(value -> required(value, "networkId"));
    networkAliases = List.copyOf(Objects.requireNonNull(networkAliases, "networkAliases"));
    networkAliases.forEach(alias -> required(alias, "networkAlias"));
  }

  public static PulsarContainerConfiguration defaults() {
    return new PulsarContainerConfiguration(DEFAULT_IMAGE, Optional.empty(), List.of());
  }

  public PulsarContainerConfiguration withNetwork(String networkId, List<String> aliases) {
    return new PulsarContainerConfiguration(image, Optional.of(networkId), aliases);
  }

  private static String required(String value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
    return value;
  }
}

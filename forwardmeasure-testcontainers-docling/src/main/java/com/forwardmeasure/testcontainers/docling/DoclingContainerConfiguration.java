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

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.testcontainers.utility.DockerImageName;

/**
 * Immutable configuration for one docling-serve test container: the image the platform deploys, the
 * environment its chart sets, and the host ports the container may reach.
 *
 * @param image the docling-serve image
 * @param environment the container's environment
 * @param hostPorts host ports exposed to the container as {@code host.testcontainers.internal}, so
 *     docling-serve can fetch a document a test serves (a conversion source is always a URL)
 * @param startupTimeout how long the container may take to load its models and report ready
 */
public record DoclingContainerConfiguration(
    DockerImageName image,
    Map<String, String> environment,
    List<Integer> hostPorts,
    Duration startupTimeout) {

  /**
   * docling-serve 1.37.0 for CPU, by the digest the platform's docling chart pins
   * (helm-charts/charts/docling-serve-helm-chart values.yaml image.cpu.digest, chart 0.0.13, the
   * chartVersions.docling the platform installs). Its OpenAPI document is the one the
   * platform-contracts bundle publishes (docling-serve-1.37.0.openapi.json). The image bundles the
   * standard pipeline's models, so it starts without a model download.
   */
  public static final DockerImageName DEFAULT_IMAGE =
      DockerImageName.parse(
          "quay.io/docling-project/docling-serve-cpu@sha256:6eda9c524992147c1b0b06a1a9be4894bd68b1f43c86d92c32f996c4c60d18a3");

  /**
   * The environment the docling chart sets (values.yaml env), and the platform's thread count
   * (environments/base.yaml.gotmpl models.docling.threads): one conversion at a time, sharing its
   * models, with the accurate presets production uses.
   */
  public static final Map<String, String> DEFAULT_ENVIRONMENT =
      Map.ofEntries(
          Map.entry("DOCLING_SERVE_ENABLE_UI", "0"),
          Map.entry("DOCLING_SERVE_LOAD_MODELS_AT_BOOT", "1"),
          Map.entry("DOCLING_SERVE_ENG_LOC_NUM_WORKERS", "1"),
          Map.entry("DOCLING_SERVE_ENG_LOC_SHARE_MODELS", "true"),
          Map.entry("DOCLING_SERVE_DEFAULT_CODE_FORMULA_PRESET", "codeformulav2"),
          Map.entry("DOCLING_SERVE_DEFAULT_LAYOUT_PRESET", "docling_layout_default"),
          Map.entry("DOCLING_SERVE_DEFAULT_TABLE_STRUCTURE_PRESET", "tableformer_v1_accurate"),
          Map.entry(
              "DOCLING_SERVE_DEFAULT_PICTURE_CLASSIFICATION_PRESET",
              "document_figure_classifier_v2"),
          Map.entry("DOCLING_SERVE_LOG_FORMAT", "json"),
          Map.entry("DOCLING_NUM_THREADS", "8"));

  /** Model loading at boot takes minutes on a cold image; a conversion is not part of this. */
  public static final Duration DEFAULT_STARTUP_TIMEOUT = Duration.ofMinutes(15);

  public DoclingContainerConfiguration {
    Objects.requireNonNull(image, "image");
    environment = Map.copyOf(Objects.requireNonNull(environment, "environment"));
    hostPorts = List.copyOf(Objects.requireNonNull(hostPorts, "hostPorts"));
    for (int port : hostPorts) {
      if (port < 1 || port > 65_535) {
        throw new IllegalArgumentException("Host port out of range: " + port);
      }
    }
    Objects.requireNonNull(startupTimeout, "startupTimeout");
    if (startupTimeout.isZero() || startupTimeout.isNegative()) {
      throw new IllegalArgumentException("startupTimeout must be positive");
    }
  }

  public static DoclingContainerConfiguration defaults() {
    return new DoclingContainerConfiguration(
        DEFAULT_IMAGE, DEFAULT_ENVIRONMENT, List.of(), DEFAULT_STARTUP_TIMEOUT);
  }

  /** This configuration, letting the container reach {@code ports} on the test's host. */
  public DoclingContainerConfiguration withHostPorts(List<Integer> ports) {
    return new DoclingContainerConfiguration(image, environment, ports, startupTimeout);
  }
}

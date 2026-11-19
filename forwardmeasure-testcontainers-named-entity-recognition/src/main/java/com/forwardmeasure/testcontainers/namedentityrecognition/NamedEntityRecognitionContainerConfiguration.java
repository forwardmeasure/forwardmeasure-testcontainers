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

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import org.testcontainers.utility.DockerImageName;

/**
 * Immutable configuration for one named-entity-recognition test container: the predictor image the
 * platform deploys, with the model it serves.
 *
 * @param image the named-entity-recognition service image
 * @param environment the container's environment
 * @param startupTimeout how long the container may take to fetch and load its model
 */
public record NamedEntityRecognitionContainerConfiguration(
    DockerImageName image, Map<String, String> environment, Duration startupTimeout) {

  /**
   * The predictor image of the platform's named-entity-recognition release, by the digest it pins
   * (forwardmeasure-platform deploy/helmfile/releases/named-entity-recognition/model.values.yaml,
   * model ner-gliner-medium-v2-1). A private image: pulling it needs the Docker Hub login the test
   * runners have.
   */
  public static final DockerImageName DEFAULT_IMAGE =
      DockerImageName.parse(
          "docker.io/forwardmeasure/named-entity-recognition-service@sha256:db8b3ec1298c8cb42aa309899b1d48be5c7dd8b30f479f0f5b69f55b43988a6b");

  /**
   * The release's model, at its pinned revision, on CPU. Production reads it from the model cache
   * volume, offline; a test container has no such volume, so it fetches the same revision from
   * Hugging Face at startup (offline mode off, no local-only loading, and no offline backbone view,
   * which needs the cache's model directory).
   */
  public static final Map<String, String> DEFAULT_ENVIRONMENT =
      Map.ofEntries(
          Map.entry("NER_DEVICE", "cpu"),
          Map.entry("NER_MODEL_NAME", "urchade/gliner_medium-v2.1"),
          Map.entry("NER_MODEL_PATH", "urchade/gliner_medium-v2.1"),
          Map.entry("NER_MODEL_REVISION", "40ec419335d09393f298636f471328b722c6da9e"),
          Map.entry("NER_LOCAL_FILES_ONLY", "false"),
          Map.entry("NER_BACKBONE_CONFIG_PATH", ""),
          Map.entry("NER_BACKBONE_TOKENIZER_PATH", ""),
          Map.entry("HF_HUB_OFFLINE", "0"),
          Map.entry("TRANSFORMERS_OFFLINE", "0"));

  /** A cold start downloads the model (about 800 MB) before the service reports ready. */
  public static final Duration DEFAULT_STARTUP_TIMEOUT = Duration.ofMinutes(20);

  public NamedEntityRecognitionContainerConfiguration {
    Objects.requireNonNull(image, "image");
    environment = Map.copyOf(Objects.requireNonNull(environment, "environment"));
    Objects.requireNonNull(startupTimeout, "startupTimeout");
    if (startupTimeout.isZero() || startupTimeout.isNegative()) {
      throw new IllegalArgumentException("startupTimeout must be positive");
    }
  }

  public static NamedEntityRecognitionContainerConfiguration defaults() {
    return new NamedEntityRecognitionContainerConfiguration(
        DEFAULT_IMAGE, DEFAULT_ENVIRONMENT, DEFAULT_STARTUP_TIMEOUT);
  }
}

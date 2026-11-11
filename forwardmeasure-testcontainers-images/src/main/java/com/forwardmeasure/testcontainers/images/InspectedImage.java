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
package com.forwardmeasure.testcontainers.images;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectImageResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.ContainerConfig;
import java.util.Map;

/** What the local Docker daemon holds under an image reference. */
sealed interface InspectedImage {

  /** The image is in the local image cache with these labels (empty when it has none). */
  record Present(Map<String, String> labels) implements InspectedImage {
    public Present {
      labels = Map.copyOf(labels);
    }
  }

  /** The local image cache has no such image; {@code detail} is the daemon's own message. */
  record Absent(String detail) implements InspectedImage {}

  /** Reads the image's labels through the Docker API Testcontainers is configured with. */
  static InspectedImage inspect(DockerClient docker, String image) {
    try {
      InspectImageResponse response = docker.inspectImageCmd(image).exec();
      ContainerConfig config = response.getConfig();
      Map<String, String> labels = config == null ? null : config.getLabels();
      return new Present(labels == null ? Map.of() : labels);
    } catch (NotFoundException absent) {
      return new Absent(absent.getMessage());
    }
  }
}

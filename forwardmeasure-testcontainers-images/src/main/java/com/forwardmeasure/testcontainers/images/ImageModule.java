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

/**
 * A locally built image and the Maven module that builds it.
 *
 * @param image the image reference a fixture starts, e.g. {@code
 *     forwardmeasure/openworkflow-migrations:1.1.0}
 * @param artifactId the artifactId of the module whose build produces {@code image}, e.g. {@code
 *     openworkflow-migrations}; it names the module in the rebuild command
 */
public record ImageModule(String image, String artifactId) {

  public ImageModule {
    if (image == null || image.isBlank())
      throw new IllegalArgumentException("An image is required");
    if (artifactId == null || artifactId.isBlank())
      throw new IllegalArgumentException(
          "The artifactId of the module that builds " + image + " is required");
  }

  public static ImageModule of(String image, String artifactId) {
    return new ImageModule(image, artifactId);
  }
}

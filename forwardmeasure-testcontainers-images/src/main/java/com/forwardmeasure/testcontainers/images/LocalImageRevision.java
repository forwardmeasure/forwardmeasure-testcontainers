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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.DockerClientFactory;

/**
 * Refuses locally built ForwardMeasure images that were not built from the current state of the
 * checkout that builds them. The platform's {@code container-image} profile labels every image with
 * {@code org.opencontainers.image.revision} (the repository's HEAD commit, with {@code -dirty}
 * appended when tracked files had uncommitted changes) and {@code org.opencontainers.image.source}
 * (the repository's name). A fixture calls {@link #requireBuiltFrom} before it starts any
 * container; the call reads each image's labels through the Docker API Testcontainers already uses,
 * reads the checkout's HEAD and status with git, and throws one {@link IllegalStateException}
 * naming every image that does not match, with the command that rebuilds it.
 *
 * <p>An image is accepted when its recorded revision equals the checkout's: the same HEAD, and
 * uncommitted changes on both sides or on neither. When both have uncommitted changes the commit
 * matches but the changes may not, so the image is accepted with a WARN. There is no way to turn
 * the check off.
 */
public final class LocalImageRevision {

  private static final Logger LOGGER = LoggerFactory.getLogger(LocalImageRevision.class);

  private LocalImageRevision() {}

  /**
   * The local checkout named by a required system property, which the consuming module's POM sets
   * from {@code ${project.basedir}} (a sibling of the consuming repository).
   *
   * @throws IllegalStateException when the property is missing or blank, or names no directory
   */
  public static Path checkout(String systemProperty) {
    Objects.requireNonNull(systemProperty, "systemProperty");
    String value = System.getProperty(systemProperty);
    if (value == null || value.isBlank()) {
      throw new IllegalStateException(
          "System property "
              + systemProperty
              + " is required: it names the local checkout that builds this test's images, and"
              + " the module's POM sets it from ${project.basedir}");
    }
    Path checkout = Path.of(value).toAbsolutePath().normalize();
    if (!Files.isDirectory(checkout)) {
      throw new IllegalStateException(
          "System property "
              + systemProperty
              + " names "
              + checkout
              + ", which is not a directory");
    }
    return checkout;
  }

  /** {@link #requireBuiltFrom(Path, List)} for the checkout named by {@code systemProperty}. */
  public static void requireBuiltFrom(String systemProperty, ImageModule... images) {
    requireBuiltFrom(checkout(systemProperty), List.of(images));
  }

  /** {@link #requireBuiltFrom(Path, List)} for these images. */
  public static void requireBuiltFrom(Path checkout, ImageModule... images) {
    requireBuiltFrom(checkout, List.of(images));
  }

  /**
   * Throws unless every image was built from {@code checkout}'s current HEAD and uncommitted-change
   * state.
   *
   * @throws IllegalStateException naming each image that does not match: its recorded revision (or
   *     that it has none), the checkout's HEAD, and the command that rebuilds it
   */
  public static void requireBuiltFrom(Path checkout, List<ImageModule> images) {
    Objects.requireNonNull(checkout, "checkout");
    requireImages(images);
    // The checkout first: a missing or broken checkout fails without touching Docker.
    CheckoutRevision state = CheckoutRevision.read(checkout);
    var docker = DockerClientFactory.instance().client();
    requireBuiltFrom(checkout, images, image -> InspectedImage.inspect(docker, image), state);
  }

  /** The comparison itself, given how to inspect an image and the checkout's state. */
  static void requireBuiltFrom(
      Path checkout,
      List<ImageModule> images,
      Function<String, InspectedImage> inspector,
      CheckoutRevision state) {
    requireImages(images);
    List<String> refusals = new ArrayList<>();
    List<String> refusedModules = new ArrayList<>();
    for (ImageModule module : images) {
      String rebuild = rebuildCommand(checkout, List.of(module.artifactId()));
      ImageRevisionVerdict verdict =
          ImageRevisionVerdict.judge(
              module, inspector.apply(module.image()), checkout, state, rebuild);
      switch (verdict) {
        case ImageRevisionVerdict.Accepted accepted -> {}
        case ImageRevisionVerdict.AcceptedWithWarning warned -> LOGGER.warn(warned.warning());
        case ImageRevisionVerdict.Refused refused -> {
          refusals.add(refused.reason());
          if (!refusedModules.contains(module.artifactId()))
            refusedModules.add(module.artifactId());
        }
      }
    }
    if (refusals.isEmpty()) return;
    String message =
        "Local images were not built from the current state of "
            + checkout
            + "; rebuild them before running this test:\n"
            + String.join("\n", refusals)
            + (refusedModules.size() > 1
                ? "\nRebuild them all at once: " + rebuildCommand(checkout, refusedModules)
                : "");
    throw new IllegalStateException(message);
  }

  private static void requireImages(List<ImageModule> images) {
    if (images.isEmpty()) throw new IllegalArgumentException("At least one image is required");
  }

  /**
   * The platform build of these modules: {@code build.sh} of the {@code forwardmeasure-platform}
   * checkout next to {@code checkout}, every ForwardMeasure repository being a sibling of the
   * others.
   */
  static String rebuildCommand(Path checkout, List<String> artifactIds) {
    Path buildScript =
        checkout
            .toAbsolutePath()
            .normalize()
            .resolveSibling("forwardmeasure-platform")
            .resolve("build.sh");
    return buildScript
        + artifactIds.stream()
            .map(artifactId -> " --module :" + artifactId)
            .collect(Collectors.joining());
  }
}

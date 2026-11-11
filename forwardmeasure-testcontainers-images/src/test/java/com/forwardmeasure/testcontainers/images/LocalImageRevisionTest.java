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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The checkout property and the aggregated refusal, with images inspected by a lookup table. */
class LocalImageRevisionTest {

  private static final String HEAD = "b82d9132dd364db4c5b86eb08fcdf17d422c769c";

  private static final String REPOSITORY = "forwardmeasure-openworkflow";

  private static final Path CHECKOUT = Path.of("/work/forwardmeasure-openworkflow");

  private static final ImageModule MIGRATIONS =
      ImageModule.of("forwardmeasure/openworkflow-migrations:1.1.0", "openworkflow-migrations");

  private static final ImageModule ENGINE =
      ImageModule.of(
          "forwardmeasure/openworkflow-engine-pekko-quarkus:1.1.0",
          "openworkflow-engine-pekko-quarkus");

  private static final ImageModule PROVISIONING =
      ImageModule.of(
          "forwardmeasure/openworkflow-tenant-provisioning:1.1.0",
          "openworkflow-tenant-provisioning");

  @TempDir Path directory;

  @Test
  void aMissingCheckoutPropertyFailsNamingTheProperty() {
    String property = "image-revision-test.missing";
    System.clearProperty(property);

    var failure =
        assertThrows(IllegalStateException.class, () -> LocalImageRevision.checkout(property));

    assertTrue(
        failure.getMessage().contains("System property " + property + " is required"),
        failure.getMessage());
  }

  @Test
  void aBlankCheckoutPropertyFails() {
    String property = "image-revision-test.blank";
    System.setProperty(property, " ");
    try {
      assertThrows(IllegalStateException.class, () -> LocalImageRevision.checkout(property));
    } finally {
      System.clearProperty(property);
    }
  }

  @Test
  void aCheckoutPropertyNamingNoDirectoryFails() {
    String property = "image-revision-test.absent";
    System.setProperty(property, directory.resolve("forwardmeasure-absent").toString());
    try {
      var failure =
          assertThrows(IllegalStateException.class, () -> LocalImageRevision.checkout(property));

      assertTrue(failure.getMessage().contains("which is not a directory"), failure.getMessage());
    } finally {
      System.clearProperty(property);
    }
  }

  @Test
  void theCheckoutPropertyIsNormalised() throws IOException {
    String property = "image-revision-test.sibling";
    Path sibling = Files.createDirectory(directory.resolve("forwardmeasure-openworkflow"));
    Files.createDirectories(directory.resolve("forwardmeasure-data-streaming/launcher"));
    System.setProperty(
        property,
        directory
            .resolve("forwardmeasure-data-streaming/launcher/../../forwardmeasure-openworkflow")
            .toString());
    try {
      assertEquals(sibling, LocalImageRevision.checkout(property));
    } finally {
      System.clearProperty(property);
    }
  }

  @Test
  void theRebuildCommandIsThePlatformBuildOfTheModulesNextToTheCheckout() {
    assertEquals(
        "/work/forwardmeasure-platform/build.sh --module :openworkflow-migrations",
        LocalImageRevision.rebuildCommand(CHECKOUT, List.of("openworkflow-migrations")));
    assertEquals(
        "/work/forwardmeasure-platform/build.sh --module :a --module :b",
        LocalImageRevision.rebuildCommand(CHECKOUT, List.of("a", "b")));
  }

  @Test
  void matchingImagesPass() {
    var images = Map.of(MIGRATIONS.image(), labelled(HEAD), ENGINE.image(), labelled(HEAD));

    assertDoesNotThrow(
        () ->
            LocalImageRevision.requireBuiltFrom(
                CHECKOUT, List.of(MIGRATIONS, ENGINE), lookup(images), clean()));
  }

  @Test
  void dirtyImagesOfADirtyCheckoutPassWithAWarning() {
    var images = Map.of(MIGRATIONS.image(), labelled(HEAD + "-dirty"));

    assertDoesNotThrow(
        () ->
            LocalImageRevision.requireBuiltFrom(
                CHECKOUT,
                List.of(MIGRATIONS),
                lookup(images),
                new CheckoutRevision(REPOSITORY, HEAD, true)));
  }

  @Test
  void everyRefusedImageIsReportedWithOneCombinedRebuild() {
    var images =
        Map.of(
            MIGRATIONS.image(), labelled(HEAD),
            ENGINE.image(), labelled("4e1f3a0c9d7b6e5a4f3c2b1a0e9d8c7b6a5f4e3d"),
            PROVISIONING.image(), (InspectedImage) new InspectedImage.Present(Map.of()));

    var failure =
        assertThrows(
            IllegalStateException.class,
            () ->
                LocalImageRevision.requireBuiltFrom(
                    CHECKOUT, List.of(MIGRATIONS, ENGINE, PROVISIONING), lookup(images), clean()));

    String message = failure.getMessage();
    assertTrue(
        message.startsWith(
            "Local images were not built from the current state of"
                + " /work/forwardmeasure-openworkflow; rebuild them before running this test:\n"),
        message);
    assertTrue(!message.contains("openworkflow-migrations:1.1.0"), message);
    assertTrue(
        message.contains("  " + ENGINE.image() + "\n    recorded revision: 4e1f3a0c"), message);
    assertTrue(
        message.contains(
            "  "
                + PROVISIONING.image()
                + "\n"
                + "    recorded revision: no revision label: built before revisions were"
                + " recorded"),
        message);
    assertTrue(
        message.endsWith(
            "\n"
                + "Rebuild them all at once: /work/forwardmeasure-platform/build.sh --module"
                + " :openworkflow-engine-pekko-quarkus --module :openworkflow-tenant-provisioning"),
        message);
  }

  @Test
  void oneRefusedImageNeedsNoCombinedRebuild() {
    var images =
        Map.of(ENGINE.image(), (InspectedImage) new InspectedImage.Absent("No such image"));

    var failure =
        assertThrows(
            IllegalStateException.class,
            () ->
                LocalImageRevision.requireBuiltFrom(
                    CHECKOUT, List.of(ENGINE), lookup(images), clean()));

    assertTrue(
        failure
            .getMessage()
            .endsWith(
                "rebuild: /work/forwardmeasure-platform/build.sh --module"
                    + " :openworkflow-engine-pekko-quarkus"),
        failure.getMessage());
  }

  @Test
  void atLeastOneImageIsRequired() {
    assertThrows(
        IllegalArgumentException.class,
        () -> LocalImageRevision.requireBuiltFrom(CHECKOUT, List.of(), lookup(Map.of()), clean()));
  }

  @Test
  void theDockerCheckNeedsAtLeastOneImage() {
    assertThrows(
        IllegalArgumentException.class, () -> LocalImageRevision.requireBuiltFrom(directory));
  }

  @Test
  void theDockerCheckFailsOnAMissingCheckoutPropertyBeforeReadingAnyImage() {
    String property = "image-revision-test.unset";
    System.clearProperty(property);

    var failure =
        assertThrows(
            IllegalStateException.class,
            () -> LocalImageRevision.requireBuiltFrom(property, MIGRATIONS));

    assertTrue(failure.getMessage().contains(property), failure.getMessage());
  }

  @Test
  void theDockerCheckFailsOnADirectoryOutsideGitBeforeReadingAnyImage() {
    var failure =
        assertThrows(
            IllegalStateException.class,
            () -> LocalImageRevision.requireBuiltFrom(directory, List.of(MIGRATIONS)));

    assertTrue(failure.getMessage().contains("rev-parse --verify HEAD"), failure.getMessage());
  }

  @Test
  void anImageNeedsTheModuleThatBuildsIt() {
    assertThrows(IllegalArgumentException.class, () -> ImageModule.of("forwardmeasure/x:1", " "));
    assertThrows(IllegalArgumentException.class, () -> ImageModule.of("", "x"));
  }

  private static CheckoutRevision clean() {
    return new CheckoutRevision(REPOSITORY, HEAD, false);
  }

  private static InspectedImage labelled(String revision) {
    return new InspectedImage.Present(
        Map.of(
            ImageRevisionVerdict.REVISION_LABEL, revision,
            ImageRevisionVerdict.SOURCE_LABEL, REPOSITORY));
  }

  private static Function<String, InspectedImage> lookup(Map<String, InspectedImage> images) {
    return image -> {
      InspectedImage inspected = images.get(image);
      if (inspected == null) throw new AssertionError("Unexpected image " + image);
      return inspected;
    };
  }
}

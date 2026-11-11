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
package com.forwardmeasure.testcontainers.junit.images;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.forwardmeasure.testcontainers.images.ImageModule;
import com.forwardmeasure.testcontainers.junit.images.WithLocalImageRevisions.LocalImage;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Resolves the annotation without Docker: every failure here happens before an image is read. */
class LocalImageRevisionExtensionTest {

  static final String CHECKOUT = "local-image-revision-extension-test.checkout";

  static final String IMAGE = "local-image-revision-extension-test.image";

  @WithLocalImageRevisions(
      checkoutProperty = CHECKOUT,
      images = {
        @LocalImage(
            image = "forwardmeasure/openworkflow-migrations:1.1.0",
            artifactId = "openworkflow-migrations"),
        @LocalImage(imageProperty = IMAGE, artifactId = "openworkflow-tenant-provisioning")
      })
  static final class Annotated {}

  @WithLocalImageRevisions(
      checkoutProperty = CHECKOUT,
      images = @LocalImage(image = "forwardmeasure/a:1", imageProperty = IMAGE, artifactId = "a"))
  static final class Ambiguous {}

  @WithLocalImageRevisions(checkoutProperty = CHECKOUT, images = @LocalImage(artifactId = "a"))
  static final class Unnamed {}

  static final class Unannotated {}

  @TempDir Path directory;

  @Test
  void resolvesNamedImagesAndImagesFromProperties() {
    System.setProperty(IMAGE, "forwardmeasure/openworkflow-tenant-provisioning:1.1.0");
    try {
      assertEquals(
          List.of(
              ImageModule.of(
                  "forwardmeasure/openworkflow-migrations:1.1.0", "openworkflow-migrations"),
              ImageModule.of(
                  "forwardmeasure/openworkflow-tenant-provisioning:1.1.0",
                  "openworkflow-tenant-provisioning")),
          LocalImageRevisionExtension.images(annotation(Annotated.class)));
    } finally {
      System.clearProperty(IMAGE);
    }
  }

  @Test
  void aMissingImagePropertyFails() {
    System.clearProperty(IMAGE);

    var failure =
        assertThrows(
            IllegalStateException.class,
            () -> LocalImageRevisionExtension.images(annotation(Annotated.class)));

    assertTrue(
        failure.getMessage().contains("System property " + IMAGE + " is required"),
        failure.getMessage());
  }

  @Test
  void anImageNeedsExactlyOneOfANameAndAProperty() {
    assertThrows(
        IllegalStateException.class,
        () -> LocalImageRevisionExtension.images(annotation(Ambiguous.class)));
    assertThrows(
        IllegalStateException.class,
        () -> LocalImageRevisionExtension.images(annotation(Unnamed.class)));
  }

  @Test
  void aMissingCheckoutPropertyFailsTheClass() {
    System.clearProperty(CHECKOUT);

    var failure =
        assertThrows(
            IllegalStateException.class,
            () -> LocalImageRevisionExtension.requireBuiltFrom(Annotated.class));

    assertTrue(failure.getMessage().contains(CHECKOUT), failure.getMessage());
  }

  @Test
  void aCheckoutOutsideGitFailsTheClassBeforeAnyImageIsRead() {
    System.setProperty(CHECKOUT, directory.toString());
    System.setProperty(IMAGE, "forwardmeasure/openworkflow-tenant-provisioning:1.1.0");
    try {
      var failure =
          assertThrows(
              IllegalStateException.class,
              () -> LocalImageRevisionExtension.requireBuiltFrom(Annotated.class));

      assertTrue(failure.getMessage().contains("rev-parse --verify HEAD"), failure.getMessage());
    } finally {
      System.clearProperty(CHECKOUT);
      System.clearProperty(IMAGE);
    }
  }

  @Test
  void anUnannotatedClassIsRefused() {
    assertThrows(
        IllegalStateException.class,
        () -> LocalImageRevisionExtension.requireBuiltFrom(Unannotated.class));
  }

  private static WithLocalImageRevisions annotation(Class<?> type) {
    return type.getAnnotation(WithLocalImageRevisions.class);
  }
}

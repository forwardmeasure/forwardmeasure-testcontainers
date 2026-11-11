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

import com.forwardmeasure.testcontainers.images.ImageModule;
import com.forwardmeasure.testcontainers.images.LocalImageRevision;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/** Runs {@link LocalImageRevision} for {@link WithLocalImageRevisions} before the test class. */
public final class LocalImageRevisionExtension implements BeforeAllCallback {

  @Override
  public void beforeAll(ExtensionContext context) {
    requireBuiltFrom(context.getRequiredTestClass());
  }

  static void requireBuiltFrom(Class<?> testClass) {
    WithLocalImageRevisions annotation = testClass.getAnnotation(WithLocalImageRevisions.class);
    if (annotation == null) {
      throw new IllegalStateException(
          testClass.getName()
              + " is not annotated with @"
              + WithLocalImageRevisions.class.getSimpleName());
    }
    LocalImageRevision.requireBuiltFrom(
        LocalImageRevision.checkout(annotation.checkoutProperty()), images(annotation));
  }

  static List<ImageModule> images(WithLocalImageRevisions annotation) {
    return Arrays.stream(annotation.images()).map(LocalImageRevisionExtension::image).toList();
  }

  private static ImageModule image(WithLocalImageRevisions.LocalImage image) {
    boolean named = !image.image().isBlank();
    boolean fromProperty = !image.imageProperty().isBlank();
    if (named == fromProperty) {
      throw new IllegalStateException(
          "@LocalImage for "
              + image.artifactId()
              + " needs exactly one of image and imageProperty");
    }
    if (named) return ImageModule.of(image.image(), image.artifactId());
    String reference = System.getProperty(image.imageProperty());
    if (reference == null || reference.isBlank()) {
      throw new IllegalStateException(
          "System property "
              + image.imageProperty()
              + " is required: it names the image "
              + image.artifactId()
              + " builds");
    }
    return ImageModule.of(reference, image.artifactId());
  }
}

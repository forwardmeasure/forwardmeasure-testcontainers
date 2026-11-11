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

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Refuses the test class when a locally built image it starts was not built from the current state
 * of the checkout that builds it ({@code LocalImageRevision}). JUnit runs class-level extensions in
 * the order they are declared, so declare this above every container annotation: the check then
 * runs before any container starts.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ExtendWith(LocalImageRevisionExtension.class)
public @interface WithLocalImageRevisions {

  /**
   * The required system property naming the checkout that builds {@link #images()}; the module's
   * POM sets it from {@code ${project.basedir}}.
   */
  String checkoutProperty();

  /** The images, all built by that checkout. */
  LocalImage[] images();

  /** One image and the module that builds it. */
  @Target({})
  @Retention(RetentionPolicy.RUNTIME)
  @interface LocalImage {

    /** The image reference; exactly one of this and {@link #imageProperty()}. */
    String image() default "";

    /**
     * A required system property holding the image reference; exactly one of this and {@link
     * #image()}.
     */
    String imageProperty() default "";

    /** The artifactId of the module that builds the image. */
    String artifactId();
  }
}

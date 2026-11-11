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

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The state of a git checkout, read the same way the platform's {@code container-image} profile
 * reads it when it labels an image: {@code git rev-parse --verify HEAD}, {@code git status
 * --porcelain --untracked-files=no -- :(top) :(top,exclude)deploy} (any output means uncommitted
 * changes to tracked files outside {@code deploy/}, which never goes into an image) and the last
 * path segment of {@code remote.origin.url} without {@code .git}.
 *
 * @param repository the repository's name, e.g. {@code forwardmeasure-openworkflow}
 * @param head the full commit at HEAD
 * @param dirty whether tracked files have uncommitted changes
 */
record CheckoutRevision(String repository, String head, boolean dirty) {

  static final String DIRTY_SUFFIX = "-dirty";

  /** The value the build records in {@code org.opencontainers.image.revision} for this state. */
  String revision() {
    return dirty ? head + DIRTY_SUFFIX : head;
  }

  static CheckoutRevision read(Path checkout) {
    String head = git(checkout, "rev-parse", "--verify", "HEAD").strip();
    String status =
        git(
            checkout,
            "status",
            "--porcelain",
            "--untracked-files=no",
            "--",
            ":(top)",
            ":(top,exclude)deploy");
    String origin = git(checkout, "config", "--get", "remote.origin.url").strip();
    return new CheckoutRevision(repositoryName(origin), head, !status.isBlank());
  }

  /**
   * The last path segment of an origin URL without a {@code .git} suffix, as Ant's {@code basename
   * suffix=".git"} computes it in the build.
   */
  static String repositoryName(String originUrl) {
    String url = originUrl.strip();
    while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
    String name = url.substring(url.lastIndexOf('/') + 1);
    if (name.endsWith(".git")) name = name.substring(0, name.length() - ".git".length());
    if (name.isBlank())
      throw new IllegalStateException(
          "Cannot name the repository of origin URL '" + originUrl + "'");
    return name;
  }

  private static String git(Path checkout, String... arguments) {
    List<String> command = new ArrayList<>(List.of("git", "-C", checkout.toString()));
    command.addAll(List.of(arguments));
    try {
      Process process = new ProcessBuilder(command).start();
      process.getOutputStream().close();
      CompletableFuture<String> errors =
          CompletableFuture.supplyAsync(() -> readAll(process.getErrorStream()));
      String output = readAll(process.getInputStream());
      int exitCode = process.waitFor();
      if (exitCode != 0) {
        throw new IllegalStateException(
            "'"
                + String.join(" ", command)
                + "' exited "
                + exitCode
                + ": "
                + errors.join().strip());
      }
      return output;
    } catch (IOException failure) {
      throw new IllegalStateException("Cannot run '" + String.join(" ", command) + "'", failure);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "Interrupted running '" + String.join(" ", command) + "'", failure);
    }
  }

  private static String readAll(InputStream stream) {
    try (stream) {
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }
}

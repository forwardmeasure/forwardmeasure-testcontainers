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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Reads real git checkouts created in a temporary directory; no Docker. */
class CheckoutRevisionTest {

  @TempDir Path directory;

  @Test
  void namesTheRepositoryAfterTheLastSegmentOfItsOrigin() {
    assertEquals(
        "forwardmeasure-openworkflow",
        CheckoutRevision.repositoryName(
            "git@github.com:forwardmeasure/forwardmeasure-openworkflow.git"));
    assertEquals(
        "forwardmeasure-openworkflow",
        CheckoutRevision.repositoryName(
            "https://github.com/forwardmeasure/forwardmeasure-openworkflow"));
    assertEquals(
        "forwardmeasure-openworkflow",
        CheckoutRevision.repositoryName(
            "https://github.com/forwardmeasure/forwardmeasure-openworkflow.git/"));
    assertThrows(IllegalStateException.class, () -> CheckoutRevision.repositoryName("/"));
  }

  @Test
  void readsACleanCheckout() throws Exception {
    Path checkout = repository();

    CheckoutRevision state = CheckoutRevision.read(checkout);

    assertEquals("forwardmeasure-example", state.repository());
    assertEquals(git(checkout, "rev-parse", "HEAD").strip(), state.head());
    assertFalse(state.dirty());
    assertEquals(state.head(), state.revision());
  }

  @Test
  void aChangedTrackedFileMakesTheCheckoutDirty() throws Exception {
    Path checkout = repository();
    Files.writeString(checkout.resolve("README"), "changed\n", StandardCharsets.UTF_8);

    CheckoutRevision state = CheckoutRevision.read(checkout);

    assertTrue(state.dirty());
    assertEquals(state.head() + "-dirty", state.revision());
  }

  @Test
  void anUntrackedFileDoesNotMakeTheCheckoutDirty() throws Exception {
    Path checkout = repository();
    Files.writeString(checkout.resolve("build.log"), "output\n", StandardCharsets.UTF_8);

    assertFalse(CheckoutRevision.read(checkout).dirty());
  }

  @Test
  void aChangedFileUnderDeployDoesNotMakeTheCheckoutDirty() throws Exception {
    Path checkout = repository();
    Path pins = Files.createDirectories(checkout.resolve("deploy/helmfile/environments"));
    Files.writeString(pins.resolve("image-versions.yaml"), "pinned: a\n", StandardCharsets.UTF_8);
    git(checkout, "add", "deploy");
    git(
        checkout,
        "-c",
        "user.name=Image Revision Test",
        "-c",
        "user.email=image-revision-test@forwardmeasure.invalid",
        "-c",
        "commit.gpgsign=false",
        "commit",
        "--quiet",
        "-m",
        "pins");
    // The owner's pin files live under deploy/ and never go into an image.
    Files.writeString(pins.resolve("image-versions.yaml"), "pinned: b\n", StandardCharsets.UTF_8);

    assertFalse(CheckoutRevision.read(checkout).dirty());
    Files.writeString(checkout.resolve("README"), "changed\n", StandardCharsets.UTF_8);
    assertTrue(CheckoutRevision.read(checkout).dirty(), "a change outside deploy/ still counts");
  }

  @Test
  void aCheckoutWithoutAnOriginIsRefused() throws Exception {
    Path checkout = repository();
    git(checkout, "remote", "remove", "origin");

    var failure = assertThrows(IllegalStateException.class, () -> CheckoutRevision.read(checkout));

    assertTrue(failure.getMessage().contains("remote.origin.url"), failure.getMessage());
  }

  @Test
  void aDirectoryOutsideGitIsRefusedWithGitsOwnMessage() {
    var failure = assertThrows(IllegalStateException.class, () -> CheckoutRevision.read(directory));

    assertTrue(failure.getMessage().contains("rev-parse --verify HEAD"), failure.getMessage());
    assertTrue(
        failure.getMessage().toLowerCase().contains("not a git repository"), failure.getMessage());
  }

  @Test
  void anInterruptedReadFailsAndKeepsTheInterrupt() throws Exception {
    Path checkout = repository();
    Thread.currentThread().interrupt();
    try {
      var failure =
          assertThrows(IllegalStateException.class, () -> CheckoutRevision.read(checkout));

      assertTrue(failure.getMessage().startsWith("Interrupted running 'git"), failure.getMessage());
      assertTrue(
          failure.getCause() instanceof InterruptedException, String.valueOf(failure.getCause()));
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }

  private Path repository() throws IOException, InterruptedException {
    Path checkout = Files.createDirectory(directory.resolve("forwardmeasure-example"));
    git(checkout, "init", "--quiet");
    Files.writeString(checkout.resolve("README"), "example\n", StandardCharsets.UTF_8);
    git(checkout, "add", "README");
    git(
        checkout,
        "-c",
        "user.name=Image Revision Test",
        "-c",
        "user.email=image-revision-test@forwardmeasure.invalid",
        "-c",
        "commit.gpgsign=false",
        "commit",
        "--quiet",
        "-m",
        "example");
    git(
        checkout,
        "remote",
        "add",
        "origin",
        "git@github.com:forwardmeasure/forwardmeasure-example.git");
    return checkout;
  }

  private static String git(Path checkout, String... arguments)
      throws IOException, InterruptedException {
    List<String> command = new ArrayList<>(List.of("git", "-C", checkout.toString()));
    command.addAll(List.of(arguments));
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    int exitCode = process.waitFor();
    if (exitCode != 0)
      throw new IllegalStateException(command + " exited " + exitCode + ": " + output);
    return output;
  }
}

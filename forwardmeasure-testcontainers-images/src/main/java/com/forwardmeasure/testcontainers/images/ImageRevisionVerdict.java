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

import java.nio.file.Path;

/**
 * Whether one local image was built from a checkout's current state: the comparison alone, with no
 * Docker or git access, so every outcome is testable directly.
 */
sealed interface ImageRevisionVerdict {

  String REVISION_LABEL = "org.opencontainers.image.revision";

  String SOURCE_LABEL = "org.opencontainers.image.source";

  String UNLABELLED = "no revision label: built before revisions were recorded";

  /** Built from the checkout's HEAD, and neither had uncommitted changes. */
  record Accepted() implements ImageRevisionVerdict {}

  /**
   * Built from the checkout's HEAD with uncommitted changes while the checkout also has uncommitted
   * changes: the commit matches, the uncommitted changes may not.
   */
  record AcceptedWithWarning(String warning) implements ImageRevisionVerdict {}

  /** Not built from the checkout's current state; {@code reason} says what to rebuild and how. */
  record Refused(String reason) implements ImageRevisionVerdict {}

  static ImageRevisionVerdict judge(
      ImageModule module,
      InspectedImage inspected,
      Path checkout,
      CheckoutRevision state,
      String rebuildCommand) {
    String where =
        "    checkout: "
            + checkout
            + " ("
            + state.repository()
            + ") at HEAD "
            + state.head()
            + (state.dirty() ? " with uncommitted changes" : ", no uncommitted changes")
            + "\n    rebuild: "
            + rebuildCommand;
    if (inspected instanceof InspectedImage.Absent absent) {
      return refused(
          module, "not in the local Docker image cache (" + absent.detail() + ")", where);
    }
    var labels = ((InspectedImage.Present) inspected).labels();
    String recorded = labels.get(REVISION_LABEL);
    if (recorded == null || recorded.isBlank()) return refused(module, UNLABELLED, where);
    String source = labels.get(SOURCE_LABEL);
    if (source == null || source.isBlank()) {
      return refused(
          module, recorded + ", but no " + SOURCE_LABEL + " label naming its repository", where);
    }
    if (!source.equals(state.repository())) {
      return refused(
          module, recorded + " of repository " + source + ", not of " + state.repository(), where);
    }
    if (!recorded.equals(state.revision())) {
      String mismatch;
      if (recorded.equals(state.head())) {
        mismatch = recorded + ", without the checkout's uncommitted changes";
      } else if (recorded.equals(state.head() + CheckoutRevision.DIRTY_SUFFIX)) {
        mismatch = recorded + ", with uncommitted changes the checkout no longer has";
      } else {
        mismatch = recorded;
      }
      return refused(module, mismatch, where);
    }
    if (state.dirty()) {
      return new AcceptedWithWarning(
          module.image()
              + " was built from "
              + state.repository()
              + " "
              + recorded
              + " (HEAD with uncommitted changes) and "
              + checkout
              + " has uncommitted changes at the same HEAD: the image may not match the"
              + " uncommitted changes. To be sure, rebuild it: "
              + rebuildCommand);
    }
    return new Accepted();
  }

  private static Refused refused(ImageModule module, String recorded, String where) {
    return new Refused(
        "  " + module.image() + "\n    recorded revision: " + recorded + "\n" + where);
  }
}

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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ImageRevisionVerdictTest {

  private static final String HEAD = "b82d9132dd364db4c5b86eb08fcdf17d422c769c";

  private static final String OLDER = "4e1f3a0c9d7b6e5a4f3c2b1a0e9d8c7b6a5f4e3d";

  private static final String REPOSITORY = "forwardmeasure-openworkflow";

  private static final Path CHECKOUT = Path.of("/work/forwardmeasure-openworkflow");

  private static final ImageModule MODULE =
      ImageModule.of(
          "forwardmeasure/openworkflow-execution-management-quarkus:1.1.0",
          "openworkflow-execution-management-quarkus-service");

  private static final String REBUILD =
      "/work/forwardmeasure-platform/build.sh --module"
          + " :openworkflow-execution-management-quarkus-service";

  private static final CheckoutRevision CLEAN = new CheckoutRevision(REPOSITORY, HEAD, false);

  private static final CheckoutRevision DIRTY = new CheckoutRevision(REPOSITORY, HEAD, true);

  @Test
  void acceptsAnImageBuiltFromTheCleanHead() {
    assertInstanceOf(ImageRevisionVerdict.Accepted.class, judge(labelled(HEAD), CLEAN));
  }

  @Test
  void acceptsADirtyImageAtTheHeadOfADirtyCheckoutWithAWarning() {
    var verdict =
        assertInstanceOf(
            ImageRevisionVerdict.AcceptedWithWarning.class,
            judge(labelled(HEAD + "-dirty"), DIRTY));

    assertTrue(verdict.warning().contains(MODULE.image()), verdict.warning());
    assertTrue(verdict.warning().contains(HEAD + "-dirty"), verdict.warning());
    assertTrue(
        verdict.warning().contains("may not match the uncommitted changes"), verdict.warning());
    assertTrue(verdict.warning().contains(REBUILD), verdict.warning());
  }

  @Test
  void refusesAnImageBuiltFromAnotherCommit() {
    String reason = refusal(judge(labelled(OLDER), CLEAN));

    assertEquals(
        "  forwardmeasure/openworkflow-execution-management-quarkus:1.1.0\n"
            + "    recorded revision: "
            + OLDER
            + "\n"
            + "    checkout: /work/forwardmeasure-openworkflow (forwardmeasure-openworkflow) at"
            + " HEAD "
            + HEAD
            + ", no uncommitted changes\n"
            + "    rebuild: "
            + REBUILD,
        reason);
  }

  @Test
  void refusesADirtyImageOfAnotherCommitEvenWhenTheCheckoutIsDirty() {
    String reason = refusal(judge(labelled(OLDER + "-dirty"), DIRTY));

    assertTrue(reason.contains("recorded revision: " + OLDER + "-dirty\n"), reason);
    assertTrue(reason.contains("at HEAD " + HEAD + " with uncommitted changes"), reason);
  }

  @Test
  void refusesAnImageWithoutRevisionLabels() {
    String reason =
        refusal(judge(new InspectedImage.Present(Map.of("maintainer", "base image")), CLEAN));

    assertTrue(
        reason.contains(
            "recorded revision: no revision label: built before revisions were recorded"),
        reason);
    assertTrue(reason.contains("at HEAD " + HEAD), reason);
    assertTrue(reason.contains("rebuild: " + REBUILD), reason);
  }

  @Test
  void refusesACleanImageWhenTheCheckoutHasUncommittedChanges() {
    String reason = refusal(judge(labelled(HEAD), DIRTY));

    assertTrue(
        reason.contains(
            "recorded revision: " + HEAD + ", without the checkout's uncommitted changes"),
        reason);
  }

  @Test
  void refusesADirtyImageWhenTheCheckoutNoLongerHasUncommittedChanges() {
    String reason = refusal(judge(labelled(HEAD + "-dirty"), CLEAN));

    assertTrue(
        reason.contains(
            "recorded revision: "
                + HEAD
                + "-dirty, with uncommitted changes the checkout no longer has"),
        reason);
  }

  @Test
  void refusesAnImageOfAnotherRepository() {
    var labels =
        new InspectedImage.Present(
            Map.of(
                ImageRevisionVerdict.REVISION_LABEL,
                HEAD,
                ImageRevisionVerdict.SOURCE_LABEL,
                "forwardmeasure-data-streaming"));

    String reason = refusal(judge(labels, CLEAN));

    assertTrue(
        reason.contains(
            "recorded revision: "
                + HEAD
                + " of repository forwardmeasure-data-streaming, not of "
                + REPOSITORY),
        reason);
  }

  @Test
  void refusesAnImageWithARevisionButNoSourceLabel() {
    var labels = new InspectedImage.Present(Map.of(ImageRevisionVerdict.REVISION_LABEL, HEAD));

    String reason = refusal(judge(labels, CLEAN));

    assertTrue(reason.contains("no org.opencontainers.image.source label"), reason);
  }

  @Test
  void refusesAnImageMissingFromTheLocalCache() {
    String reason =
        refusal(judge(new InspectedImage.Absent("No such image: " + MODULE.image()), CLEAN));

    assertTrue(
        reason.contains(
            "recorded revision: not in the local Docker image cache (No such image: "
                + MODULE.image()
                + ")"),
        reason);
    assertTrue(reason.contains("rebuild: " + REBUILD), reason);
  }

  private static ImageRevisionVerdict judge(InspectedImage image, CheckoutRevision state) {
    return ImageRevisionVerdict.judge(MODULE, image, CHECKOUT, state, REBUILD);
  }

  private static InspectedImage labelled(String revision) {
    return new InspectedImage.Present(
        Map.of(
            ImageRevisionVerdict.REVISION_LABEL,
            revision,
            ImageRevisionVerdict.SOURCE_LABEL,
            REPOSITORY,
            "maintainer",
            "base image"));
  }

  private static String refusal(ImageRevisionVerdict verdict) {
    return assertInstanceOf(ImageRevisionVerdict.Refused.class, verdict).reason();
  }
}

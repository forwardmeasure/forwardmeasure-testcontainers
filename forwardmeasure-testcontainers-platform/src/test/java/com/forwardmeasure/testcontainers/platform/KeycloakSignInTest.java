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
package com.forwardmeasure.testcontainers.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** Reading Keycloak's sign-in pages, as its keycloak.v2 login theme renders them. */
class KeycloakSignInTest {

  @Test
  void theLoginFormsActionIsReadEitherWayItsAttributesComeAndUnescaped() {
    String action =
        "https://auth.forwardmeasure.internal/realms/forwardmeasure/login-actions/authenticate?session_code=abc&amp;execution=e1&amp;client_id=forwardmeasure-public&amp;tab_id=t";
    String expected = action.replace("&amp;", "&");
    assertEquals(
        expected,
        KeycloakSignIn.loginAction(
            "<html><body><form id=\"kc-form-login\" class=\"pf-v5-c-form\""
                + " onsubmit=\"login.disabled = true; return true;\" action=\""
                + action
                + "\" method=\"post\" novalidate=\"novalidate\"></form></body></html>"));
    assertEquals(
        expected,
        KeycloakSignIn.loginAction(
            "<form action=\"" + action + "\" method=\"post\" id=\"kc-form-login\">"));
    assertThrows(
        IllegalStateException.class,
        () -> KeycloakSignIn.loginAction("<form id=\"kc-update-password-form\" action=\"x\">"));
  }

  @Test
  void aRefusedSignInsMessageIsReadForTheFailure() {
    assertEquals(
        "Invalid username or password.",
        KeycloakSignIn.feedback(
            "<span id=\"input-error\" class=\"pf-v5-c-helper-text__item-text\""
                + " aria-live=\"polite\">\n"
                + "  Invalid username or password.\n"
                + "</span>"));
    assertEquals("", KeycloakSignIn.feedback("<html></html>"));
    assertEquals("", KeycloakSignIn.feedback(null));
  }

  @Test
  void theRedirectsQueryIsDecoded() {
    assertEquals(
        Map.of("state", "1f", "session_state", "a b", "code", "c.d/e"),
        KeycloakSignIn.query("state=1f&session_state=a+b&code=c.d%2Fe"));
  }
}

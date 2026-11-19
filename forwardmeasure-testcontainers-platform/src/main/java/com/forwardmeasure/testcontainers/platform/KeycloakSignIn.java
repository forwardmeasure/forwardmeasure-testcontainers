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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.net.ssl.SSLContext;

/**
 * A person's sign-in to Keycloak without a browser: the authorization code flow with PKCE that
 * Studio's public client runs, its login form posted as a browser would post it. Nothing in
 * Keycloak is configured for it - no direct-access grant, no client secret - so the token is what
 * the person would get in Studio. Used only against a throwaway K3s cluster's Keycloak.
 *
 * <p>Keycloak names its own URLs by its configured hostname (https://auth.&lt;domain&gt;, port
 * 443); {@code local} maps each to where the test reaches it (the gateway's published port).
 */
final class KeycloakSignIn {

  /** The redirect Studio's public client allows for local tools (keycloak release redirectUri2). */
  static final URI REDIRECT = URI.create("http://localhost:3000/journey-callback");

  private static final Pattern LOGIN_FORM =
      Pattern.compile(
          "<form[^>]*\\bid=\"kc-form-login\"[^>]*\\baction=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);

  private static final Pattern LOGIN_FORM_ACTION_FIRST =
      Pattern.compile(
          "<form[^>]*\\baction=\"([^\"]+)\"[^>]*\\bid=\"kc-form-login\"", Pattern.CASE_INSENSITIVE);

  private static final Pattern FEEDBACK =
      Pattern.compile(
          "<span[^>]*\\bid=\"input-error[^\"]*\"[^>]*>\\s*([^<]+)", Pattern.CASE_INSENSITIVE);

  private static final ObjectMapper JSON = new ObjectMapper();

  private final URI realm;

  private final String clientId;

  private final UnaryOperator<URI> local;

  private final HttpClient http;

  private final SecureRandom random = new SecureRandom();

  KeycloakSignIn(URI realm, String clientId, UnaryOperator<URI> local, SSLContext tls) {
    this.realm = Objects.requireNonNull(realm, "realm");
    this.clientId = Objects.requireNonNull(clientId, "clientId");
    this.local = Objects.requireNonNull(local, "local");
    this.http =
        HttpClient.newBuilder()
            .sslContext(Objects.requireNonNull(tls, "tls"))
            .cookieHandler(new CookieManager())
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(30))
            .build();
  }

  /** A refresh token of {@code username} for {@code scope} (for example openid offline_access). */
  String refreshToken(String username, String password, String scope) {
    byte[] verifierBytes = new byte[48];
    random.nextBytes(verifierBytes);
    String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifierBytes);
    String state = Long.toHexString(random.nextLong());
    URI authorize =
        URI.create(
            realm
                + "/protocol/openid-connect/auth?"
                + form(
                    Map.of(
                        "client_id",
                        clientId,
                        "response_type",
                        "code",
                        "scope",
                        scope,
                        "redirect_uri",
                        REDIRECT.toString(),
                        "state",
                        state,
                        "code_challenge",
                        challenge(verifier),
                        "code_challenge_method",
                        "S256")));
    var page = send(HttpRequest.newBuilder(local.apply(authorize)).GET(), "the sign-in page");
    if (page.statusCode() != 200)
      throw new IllegalStateException(
          "Keycloak answered the sign-in page with " + page.statusCode() + " at " + authorize);
    URI action = URI.create(loginAction(page.body()));
    var posted =
        send(
            HttpRequest.newBuilder(local.apply(action))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        form(
                            Map.of(
                                "username", username, "password", password, "credentialId", "")))),
            "the sign-in form");
    String location = posted.headers().firstValue("Location").orElse("");
    if (posted.statusCode() != 302 || !location.startsWith(REDIRECT.toString()))
      throw new IllegalStateException(
          "Keycloak did not sign "
              + username
              + " in ("
              + posted.statusCode()
              + (feedback(posted.body()).isEmpty() ? "" : ": " + feedback(posted.body()))
              + "): a required action or a refused password stops a sign-in without a browser");
    Map<String, String> answer = query(URI.create(location).getRawQuery());
    if (!state.equals(answer.get("state")))
      throw new IllegalStateException("Keycloak's redirect carries another sign-in's state");
    if (answer.containsKey("error"))
      throw new IllegalStateException("Keycloak refused the sign-in: " + answer.get("error"));
    var tokens =
        send(
            HttpRequest.newBuilder(
                    local.apply(URI.create(realm + "/protocol/openid-connect/token")))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        form(
                            Map.of(
                                "grant_type",
                                "authorization_code",
                                "client_id",
                                clientId,
                                "code",
                                answer.getOrDefault("code", ""),
                                "redirect_uri",
                                REDIRECT.toString(),
                                "code_verifier",
                                verifier)))),
            "the token endpoint");
    try {
      JsonNode body = JSON.readTree(tokens.body());
      if (tokens.statusCode() != 200 || !body.hasNonNull("refresh_token"))
        throw new IllegalStateException(
            "Keycloak issued no refresh token ("
                + tokens.statusCode()
                + " "
                + body.path("error").asText("")
                + ": "
                + body.path("error_description").asText("")
                + ")");
      return body.path("refresh_token").asText();
    } catch (IOException unreadable) {
      throw new IllegalStateException("Keycloak's token answer is not JSON", unreadable);
    }
  }

  /** The login form's action, from Keycloak's sign-in page. */
  static String loginAction(String page) {
    Matcher matcher = LOGIN_FORM.matcher(page);
    if (!matcher.find()) {
      matcher = LOGIN_FORM_ACTION_FIRST.matcher(page);
      if (!matcher.find())
        throw new IllegalStateException(
            "Keycloak's sign-in page has no login form (kc-form-login)");
    }
    return matcher.group(1).replace("&amp;", "&");
  }

  /** The error Keycloak shows on a refused sign-in, if any. */
  static String feedback(String page) {
    Matcher matcher = FEEDBACK.matcher(page == null ? "" : page);
    return matcher.find() ? matcher.group(1).strip() : "";
  }

  static Map<String, String> query(String raw) {
    var values = new LinkedHashMap<String, String>();
    if (raw == null) return values;
    for (String pair : raw.split("&")) {
      int split = pair.indexOf('=');
      if (split < 0) continue;
      values.put(
          URLDecoder.decode(pair.substring(0, split), StandardCharsets.UTF_8),
          URLDecoder.decode(pair.substring(split + 1), StandardCharsets.UTF_8));
    }
    return values;
  }

  private static String form(Map<String, String> values) {
    return values.entrySet().stream()
        .map(
            entry ->
                URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8)
                    + "="
                    + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
        .collect(Collectors.joining("&"));
  }

  private static String challenge(String verifier) {
    try {
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(
              MessageDigest.getInstance("SHA-256")
                  .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("SHA-256 is unavailable", impossible);
    }
  }

  private HttpResponse<String> send(HttpRequest.Builder request, String what) {
    try {
      return http.send(
          request.timeout(Duration.ofSeconds(60)).build(), HttpResponse.BodyHandlers.ofString());
    } catch (IOException failure) {
      throw new IllegalStateException("Keycloak could not be reached for " + what, failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while signing in to Keycloak", interrupted);
    }
  }
}

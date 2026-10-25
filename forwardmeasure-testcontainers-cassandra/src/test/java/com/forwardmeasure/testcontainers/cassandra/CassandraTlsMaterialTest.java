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
package com.forwardmeasure.testcontainers.cassandra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** Real JDK-generated TLS stores, their configuration invariants and their owned-file lifecycle. */
class CassandraTlsMaterialTest {
  @TempDir Path directory;

  // Invalid certificate names must fail validation before invoking keytool or creating stores.
  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "-invalid", "host/name", "host;command"})
  void invalidCertificateHostnamesAreRejected(String name) {
    var failure =
        assertThrows(
            IllegalArgumentException.class, () -> CassandraTlsMaterial.forServerName(name));
    assertEquals("A fixture server DNS name is required", failure.getMessage());
  }

  @Test
  void storePathsMustBeRegularFiles() {
    for (Path path : List.of(directory, directory.resolve("missing.jks"))) {
      var failure =
          assertThrows(
              IllegalArgumentException.class,
              () -> new CassandraTlsConfiguration.Store(path, "test-password"));
      assertEquals("TLS store must be a regular file", failure.getMessage());
    }
  }

  // Verify the generated certificate itself, so a hard-coded localhost SAN cannot satisfy this.
  @Test
  void namedCertificatesContainTheRequestedDnsNameAndCloseDeletesTheirStores() throws Exception {
    var material = CassandraTlsMaterial.forServerName("fixture.example.invalid");
    Path materialDirectory;
    try (material) {
      var tls = material.configuration(false);
      var store = tls.serverKeyStore();
      materialDirectory = store.file().getParent();
      var keys = KeyStore.getInstance("JKS");
      try (var input = Files.newInputStream(store.file())) {
        keys.load(input, store.password().toCharArray());
      }
      var certificate = (X509Certificate) keys.getCertificate("server");
      certificate.checkValidity();
      assertEquals(
          List.of(List.of(2, "fixture.example.invalid")),
          List.copyOf(certificate.getSubjectAlternativeNames()));
      assertEquals("CN=fixture.example.invalid", certificate.getSubjectX500Principal().getName());
      assertFalse(store.toString().contains(store.password()));
      assertTrue(store.toString().contains("password=<redacted>"));

      // A mutual-TLS readiness client without an identity would make every startup time out.
      var failure =
          assertThrows(
              IllegalArgumentException.class,
              () ->
                  new CassandraTlsConfiguration(
                      tls.serverKeyStore(),
                      tls.serverTrustStore(),
                      tls.clientTrustStore(),
                      Optional.empty(),
                      true,
                      true));
      assertEquals(
          "The readiness client requires a certificate for mutual TLS", failure.getMessage());
    }
    assertFalse(Files.exists(materialDirectory));
    material.close();
    assertFalse(Files.exists(materialDirectory));
  }
}

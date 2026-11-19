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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The local domain resolver, against a built-in resolver that records what reaches it. */
class LocalDomainsTest {

  private final List<String> delegated = new ArrayList<>();

  private final InetAddressResolver builtin =
      new InetAddressResolver() {
        @Override
        public Stream<InetAddress> lookupByName(String host, LookupPolicy policy)
            throws UnknownHostException {
          delegated.add(host);
          return Stream.of(InetAddress.getByAddress(host, new byte[] {10, 0, 0, 1}));
        }

        @Override
        public String lookupByAddress(byte[] address) {
          return "builtin";
        }
      };

  @AfterEach
  void forget() {
    LocalDomains.unregister("forwardmeasure.internal");
  }

  @Test
  void namesUnderARegisteredDomainResolveToItsAddressByTheirOwnName() throws Exception {
    LocalDomains.register(
        "forwardmeasure.internal", InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
    var resolver = new LocalDomains.Resolver(builtin);
    for (String host :
        List.of(
            "justice.forwardmeasure.internal",
            "AUTH.forwardmeasure.internal.",
            "forwardmeasure.internal")) {
      InetAddress address = resolver.lookupByName(host, null).findFirst().orElseThrow();
      assertArrayEquals(new byte[] {127, 0, 0, 1}, address.getAddress());
      assertEquals(host, address.getHostName());
    }
    assertEquals(List.of(), delegated);
  }

  @Test
  void everyOtherNameIsTheBuiltInResolversAndNothingResolvesOnceUnregistered() throws Exception {
    LocalDomains.register(
        "forwardmeasure.internal", InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
    var resolver = new LocalDomains.Resolver(builtin);
    resolver.lookupByName("notforwardmeasure.internal", null);
    resolver.lookupByName("api.anthropic.com", null);
    LocalDomains.unregister("forwardmeasure.internal");
    resolver.lookupByName("justice.forwardmeasure.internal", null);
    assertEquals(
        List.of(
            "notforwardmeasure.internal", "api.anthropic.com", "justice.forwardmeasure.internal"),
        delegated);
    assertThrows(
        NullPointerException.class, () -> LocalDomains.register("forwardmeasure.internal", null));
  }
}

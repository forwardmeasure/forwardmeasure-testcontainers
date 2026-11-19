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

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Names under a local platform domain (the k3s environment's {@code forwardmeasure.internal}),
 * resolved in this JVM to the host a {@link PlatformK3sDeployment} publishes its gateway on. No
 * public DNS answers for {@code .internal}, and a test must not edit /etc/hosts; every other name
 * resolves as it would without this.
 *
 * <p>The JDK finds {@link Provider} through {@code META-INF/services} the first time the JVM
 * resolves a name; until a domain is registered it only delegates.
 */
public final class LocalDomains {

  private static final Map<String, InetAddress> DOMAINS = new ConcurrentHashMap<>();

  private LocalDomains() {}

  /** Every name under {@code domain} (and the domain itself) resolves to {@code address}. */
  public static void register(String domain, InetAddress address) {
    DOMAINS.put(normalized(domain), Objects.requireNonNull(address, "address"));
  }

  public static void unregister(String domain) {
    DOMAINS.remove(normalized(domain));
  }

  /** The address registered for {@code host}'s domain, if any. */
  static Optional<InetAddress> lookup(String host) {
    String name = normalized(host);
    for (var entry : DOMAINS.entrySet()) {
      String domain = entry.getKey();
      if (name.equals(domain) || name.endsWith("." + domain)) return Optional.of(entry.getValue());
    }
    return Optional.empty();
  }

  private static String normalized(String name) {
    Objects.requireNonNull(name, "name");
    String lower = name.toLowerCase(Locale.ROOT);
    return lower.endsWith(".") ? lower.substring(0, lower.length() - 1) : lower;
  }

  /** The resolver the JDK loads: registered domains first, everything else as built in. */
  public static final class Provider extends InetAddressResolverProvider {
    @Override
    public InetAddressResolver get(Configuration configuration) {
      return new Resolver(configuration.builtinResolver());
    }

    @Override
    public String name() {
      return "forwardmeasure-local-domains";
    }
  }

  static final class Resolver implements InetAddressResolver {
    private final InetAddressResolver builtin;

    Resolver(InetAddressResolver builtin) {
      this.builtin = Objects.requireNonNull(builtin, "builtin");
    }

    @Override
    public Stream<InetAddress> lookupByName(String host, LookupPolicy policy)
        throws UnknownHostException {
      Optional<InetAddress> local = lookup(host);
      if (local.isEmpty()) return builtin.lookupByName(host, policy);
      InetAddress address = local.get();
      // Named as asked, so TLS checks the certificate against the platform's host name.
      return Stream.of(InetAddress.getByAddress(host, address.getAddress()));
    }

    @Override
    public String lookupByAddress(byte[] address) throws UnknownHostException {
      return builtin.lookupByAddress(address);
    }
  }
}

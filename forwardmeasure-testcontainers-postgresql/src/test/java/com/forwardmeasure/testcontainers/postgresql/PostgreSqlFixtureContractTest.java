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
package com.forwardmeasure.testcontainers.postgresql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;

class PostgreSqlFixtureContractTest {
  @Test
  void realDatabaseSupportsIdempotentSchemaCreationAndRejectsSqlInjection() throws Exception {
    // Startup options must reach PostgreSQL itself, not merely the container command metadata.
    var postgres = new PostgreSqlTestContainer();
    assertSame(
        postgres,
        postgres.withServerParameters(Map.of("max_connections", "23", "shared_buffers", "32MB")));
    try (postgres) {
      assertFalse(postgres.isRunning());
      assertThrows(IllegalStateException.class, postgres::hostJdbcUrl);
      postgres.start();
      assertSame(postgres, postgres.start());
      assertThrows(
          IllegalStateException.class,
          () -> postgres.withServerParameters(Map.of("max_connections", "24")));
      assertTrue(postgres.isRunning());
      assertTrue(postgres.mappedPort() > 0);
      assertFalse(postgres.host().isBlank());
      assertFalse(postgres.containerName().isBlank());
      postgres.createSchema("Contract_Schema");
      postgres.createSchema("Contract_Schema");
      assertThrows(
          IllegalArgumentException.class, () -> postgres.createSchema("x; DROP SCHEMA public"));
      assertThrows(IllegalArgumentException.class, () -> postgres.createSchema("x".repeat(64)));
      // PostgreSQL reserves the pg_ prefix; SQL failures must retain their cause and schema name.
      var schemaFailure =
          assertThrows(
              IllegalStateException.class, () -> postgres.createSchema("pg_fixture_reserved"));
      assertEquals(
          "Failed to create PostgreSQL test schema pg_fixture_reserved",
          schemaFailure.getMessage());
      assertInstanceOf(java.sql.SQLException.class, schemaFailure.getCause());
      try (var connection = postgres.dataSource().getConnection();
          var statement = connection.createStatement()) {
        try (var rows = statement.executeQuery("SHOW max_connections")) {
          assertTrue(rows.next());
          assertEquals("23", rows.getString(1));
        }
        try (var rows = statement.executeQuery("SHOW shared_buffers")) {
          assertTrue(rows.next());
          assertEquals("32MB", rows.getString(1));
        }
        statement.execute("CREATE TABLE \"Contract_Schema\".records (id integer PRIMARY KEY)");
        statement.execute("INSERT INTO \"Contract_Schema\".records VALUES (7)");
        try (var rows =
            statement.executeQuery(
                "SELECT id, current_database(), current_user FROM \"Contract_Schema\".records")) {
          assertTrue(rows.next());
          assertEquals(7, rows.getInt(1));
          assertEquals(postgres.databaseName(), rows.getString(2));
          assertEquals(postgres.username(), rows.getString(3));
        }
      }
      assertThrows(IllegalStateException.class, postgres::networkJdbcUrl);
      assertFalse(postgres.configuration().toString().contains(postgres.password()));
    }
    postgres.close();
    assertFalse(postgres.isRunning());
    assertThrows(IllegalStateException.class, postgres::start);
    assertThrows(IllegalStateException.class, postgres::dataSource);
    assertThrows(
        IllegalStateException.class,
        () -> postgres.withServerParameters(Map.of("max_connections", "24")));
  }

  // Reject malformed command options before Docker; valid input must remain usable afterwards.
  @ParameterizedTest
  @MethodSource("invalidServerParameters")
  void invalidServerParametersAreRejectedBeforeStartup(Map<String, String> parameters) {
    try (var postgres = new PostgreSqlTestContainer()) {
      var failure =
          assertThrows(
              IllegalArgumentException.class, () -> postgres.withServerParameters(parameters));
      assertEquals("Invalid PostgreSQL startup setting", failure.getMessage());
      assertFalse(postgres.isRunning());
      assertSame(postgres, postgres.withServerParameters(Map.of()));
      assertSame(postgres, postgres.withServerParameters(Map.of("max_connections", "23")));
      assertThrows(NullPointerException.class, () -> postgres.withServerParameters(null));
    }
  }

  private static Stream<Arguments> invalidServerParameters() {
    var nullValue = new java.util.HashMap<String, String>();
    nullValue.put("max_connections", null);
    return Stream.of(
            Map.of("max-connections", "23"),
            Map.of("max_connections", ""),
            Map.of("max_connections", " "),
            Map.of("max_connections", "1".repeat(201)),
            nullValue)
        .map(Arguments::of);
  }

  // A real startup failure must release the owned container and make restart impossible.
  @Test
  void aRejectedPostgresqlSettingClosesTheFailedFixture() {
    var postgres =
        new PostgreSqlTestContainer().withServerParameters(Map.of("max_connections", "0"));
    try (postgres) {
      assertThrows(RuntimeException.class, postgres::start);
      assertFalse(postgres.isRunning());
      var failure = assertThrows(IllegalStateException.class, postgres::start);
      assertEquals("PostgreSQL test container has been closed", failure.getMessage());
      assertThrows(IllegalStateException.class, postgres::hostJdbcUrl);
    }
    assertFalse(postgres.isRunning());
  }

  // Resource limits must reach Docker, including a memory cap without an explicit swap cap.
  @ParameterizedTest
  @CsvSource({"536870912, 0", "536870912, 1073741824"})
  void configuredMemoryLimitsReachDocker(long memory, long swap) {
    var defaults = PostgreSqlContainerConfiguration.defaults();
    var config =
        new PostgreSqlContainerConfiguration(
            defaults.image(),
            defaults.databaseName(),
            defaults.username(),
            defaults.password(),
            Optional.empty(),
            List.of(),
            memory,
            swap);
    try (var postgres = new PostgreSqlTestContainer(config).start()) {
      var hostConfig =
          DockerClientFactory.instance()
              .client()
              .inspectContainerCmd(postgres.containerName())
              .exec()
              .getHostConfig();
      assertEquals(memory, hostConfig.getMemory().longValue());
      if (swap > 0) assertEquals(swap, hostConfig.getMemorySwap().longValue());
      assertTrue(postgres.isRunning());
    }
  }

  @Test
  void callerNetworkAllowsSiblingDatabaseAccessAndSurvivesClosure() throws Exception {
    try (var network = Network.newNetwork()) {
      var defaults = PostgreSqlContainerConfiguration.defaults();
      var config =
          new PostgreSqlContainerConfiguration(
                  defaults.image(),
                  "network_contract",
                  defaults.username(),
                  defaults.password(),
                  Optional.empty(),
                  List.of(),
                  0,
                  0)
              .withNetwork(network.getId(), List.of("fixture-postgres"));
      try (var postgres = new PostgreSqlTestContainer(config).start();
          var client =
              new GenericContainer<>(defaults.image())
                  .withNetwork(network)
                  .withEnv("PGPASSWORD", config.password())
                  .withCommand("sleep", "infinity")) {
        client.start();
        assertEquals(
            "jdbc:postgresql://fixture-postgres:5432/network_contract", postgres.networkJdbcUrl());
        var networkSource = (org.postgresql.ds.PGSimpleDataSource) postgres.networkDataSource();
        assertEquals("fixture-postgres", networkSource.getServerNames()[0]);
        var result =
            client.execInContainer(
                "psql",
                "-h",
                networkSource.getServerNames()[0],
                "-U",
                postgres.username(),
                "-d",
                postgres.databaseName(),
                "-Atc",
                "SELECT 42");
        assertEquals(0, result.getExitCode(), result.getStderr());
        assertEquals("42", result.getStdout().trim());
      }
      assertEquals(
          network.getId(),
          DockerClientFactory.instance()
              .client()
              .inspectNetworkCmd()
              .withNetworkId(network.getId())
              .exec()
              .getId());
    }
  }

  @Test
  void invalidConnectionSettingsAndMemoryLimitsCannotReachDocker() {
    var d = PostgreSqlContainerConfiguration.defaults();
    for (long[] limits : new long[][] {{-1, 0}, {0, -1}, {512, 256}}) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              new PostgreSqlContainerConfiguration(
                  d.image(),
                  d.databaseName(),
                  d.username(),
                  d.password(),
                  Optional.empty(),
                  List.of(),
                  limits[0],
                  limits[1]));
    }
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new PostgreSqlContainerConfiguration(
                d.image(), " ", d.username(), d.password(), Optional.empty(), List.of(), 0, 0));
    assertThrows(IllegalArgumentException.class, () -> d.withNetwork(" ", List.of("alias")));
    assertThrows(IllegalArgumentException.class, () -> d.withNetwork("network", List.of(" ")));
    var aliases = new java.util.ArrayList<>(List.of("original"));
    var config = d.withNetwork("network", aliases);
    aliases.clear();
    assertEquals(List.of("original"), config.networkAliases());
  }
}

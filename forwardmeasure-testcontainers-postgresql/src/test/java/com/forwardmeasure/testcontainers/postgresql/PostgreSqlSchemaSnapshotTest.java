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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The property a Liquibase rebase relies on: a schema built by a create and later alterations
 * describes exactly as the same schema created at once, and any real difference is caught.
 */
class PostgreSqlSchemaSnapshotTest {
  private static final PostgreSqlTestContainer POSTGRES = new PostgreSqlTestContainer();

  @BeforeAll
  static void start() {
    POSTGRES.start();
  }

  @AfterAll
  static void stop() {
    POSTGRES.close();
  }

  private static final String SCHEMA_TAIL =
      """
      create type %1$s.colour as enum ('red', 'green');
      create view %1$s.open_case as select id, name from %1$s.case_file where state = 'open';
      create function %1$s.touch() returns trigger language plpgsql as
        'begin new.name := lower(new.name); return new; end';
      create trigger touch_case before insert on %1$s.case_file
        for each row execute function %1$s.touch();
      comment on table %1$s.case_file is 'A case';
      """;

  /** The schema as a rebased changelog writes it: everything in the create. */
  private static void createdAtOnce(DataSource db, String schema) throws Exception {
    run(
        db,
        ("create schema %1$s;"
                    + " create sequence %1$s.case_file_id_seq;"
                    + " create table %1$s.case_file (id bigint not null default"
                    + " nextval('%1$s.case_file_id_seq'), name varchar(80) not null,"
                    + " state varchar(20) not null default 'open',"
                    + " subject_did varchar(512) generated always as ('did:x:' || name) stored,"
                    + " constraint pk_case_file primary key (id),"
                    + " constraint chk_case_file_state check (state in ('open', 'closed')));"
                    + " alter sequence %1$s.case_file_id_seq owned by %1$s.case_file.id;"
                    + " create unique index uk_case_file_subject on %1$s.case_file (subject_did);")
                .formatted(schema)
            + SCHEMA_TAIL.formatted(schema));
  }

  /** The same schema as an unrebased changelog writes it: a create, then alterations. */
  private static void createdThenAltered(DataSource db, String schema) throws Exception {
    run(
        db,
        ("create schema %1$s;"
                    + " create sequence %1$s.case_file_id_seq;"
                    + " create table %1$s.case_file (id bigint not null default"
                    + " nextval('%1$s.case_file_id_seq'), name varchar(80) not null,"
                    + " constraint pk_case_file primary key (id));"
                    + " alter sequence %1$s.case_file_id_seq owned by %1$s.case_file.id;"
                    + " alter table %1$s.case_file add column state varchar(20) not null"
                    + " default 'open';"
                    + " alter table %1$s.case_file add constraint chk_case_file_state"
                    + " check (state in ('open', 'closed', 'stale'));"
                    + " alter table %1$s.case_file drop constraint chk_case_file_state;"
                    + " alter table %1$s.case_file add constraint chk_case_file_state"
                    + " check (state in ('open', 'closed'));"
                    + " alter table %1$s.case_file add column subject_did varchar(512)"
                    + " generated always as ('did:x:' || name) stored;"
                    + " create unique index uk_case_file_subject on %1$s.case_file (subject_did);")
                .formatted(schema)
            + SCHEMA_TAIL.formatted(schema));
  }

  @Test
  void aSchemaCreatedThenAlteredDescribesAsTheSameSchemaCreatedAtOnce() throws Exception {
    // Each in its own database, under the same schema name, as two migration runs would be.
    DataSource rebased = database("rebased");
    DataSource altered = database("altered");
    createdAtOnce(rebased, "casework");
    createdThenAltered(altered, "casework");
    String once = PostgreSqlSchemaSnapshot.describe(rebased, List.of("casework"));
    String twice = PostgreSqlSchemaSnapshot.describe(altered, List.of("casework"));
    assertEquals(once, twice);
    // Everything the description is meant to cover is in it.
    for (String part :
        List.of(
            "table case_file -- A case",
            "column state character varying(20) not null default 'open'",
            "column subject_did character varying(512) generated always as",
            "constraint chk_case_file_state CHECK",
            "index CREATE UNIQUE INDEX uk_case_file_subject",
            "trigger CREATE TRIGGER touch_case",
            "sequence case_file_id_seq bigint start 1 increment 1",
            "owned by case_file.id",
            "view open_case",
            "function CREATE OR REPLACE FUNCTION casework.touch()",
            "enum colour red, green")) assertTrue(once.contains(part), part + " in:\n" + once);
  }

  @Test
  void aRealDifferenceIsCaught() throws Exception {
    DataSource first = database("first");
    DataSource second = database("second");
    createdAtOnce(first, "casework");
    createdAtOnce(second, "casework");
    run(second, "alter table casework.case_file alter column state set default 'closed'");
    assertNotEquals(
        PostgreSqlSchemaSnapshot.describe(first, List.of("casework")),
        PostgreSqlSchemaSnapshot.describe(second, List.of("casework")));
  }

  @Test
  void theSnapshotFileIsComparedOrRecorded(@TempDir Path directory) throws Exception {
    Path file = directory.resolve("schema.txt");
    AssertionError missing =
        assertThrows(
            AssertionError.class, () -> PostgreSqlSchemaSnapshot.assertMatches("a\nb\n", file));
    assertTrue(missing.getMessage().contains(PostgreSqlSchemaSnapshot.UPDATE_PROPERTY));
    System.setProperty(PostgreSqlSchemaSnapshot.UPDATE_PROPERTY, "true");
    try {
      PostgreSqlSchemaSnapshot.assertMatches("a\nb\n", file);
    } finally {
      System.clearProperty(PostgreSqlSchemaSnapshot.UPDATE_PROPERTY);
    }
    assertEquals("a\nb\n", Files.readString(file));
    PostgreSqlSchemaSnapshot.assertMatches("a\nb\n", file);
    AssertionError differs =
        assertThrows(
            AssertionError.class, () -> PostgreSqlSchemaSnapshot.assertMatches("a\nc\n", file));
    assertTrue(differs.getMessage().contains("line 2"), differs.getMessage());
  }

  private static DataSource database(String name) throws Exception {
    run(POSTGRES.dataSource(), "create database " + name);
    var source = new org.postgresql.ds.PGSimpleDataSource();
    source.setUrl(
        "jdbc:postgresql://" + POSTGRES.host() + ":" + POSTGRES.mappedPort() + "/" + name);
    source.setUser(POSTGRES.username());
    source.setPassword(POSTGRES.password());
    return source;
  }

  private static void run(DataSource db, String sql) throws Exception {
    try (var connection = db.getConnection();
        var statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }
}

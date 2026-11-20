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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;

/**
 * A database's schema as deterministic text, read from PostgreSQL's catalogue: every table, view,
 * sequence, function, type and grant a migration created in the schemas named, never their data. A
 * migration test compares it with the snapshot it checked in, so a changelog that changes the
 * schema without updating the snapshot fails, and a changelog rewritten to the same schema (a
 * Liquibase rebase) passes unchanged.
 *
 * <p>Read: schemas and their grants; tables (kind, persistence, partition key, options, comment,
 * grants) with their columns in position order (type, nullability, default, identity, generation,
 * collation, comment), constraints, indexes, triggers and row-level security policies; sequences
 * with their parameters and owning column; views and materialized views; functions and procedures;
 * enum, domain and composite types. Objects an extension owns are left out, as are Liquibase's own
 * DATABASECHANGELOG and DATABASECHANGELOGLOCK tables.
 *
 * <p>{@link #assertMatches} writes the snapshot instead of comparing it when the system property
 * {@value #UPDATE_PROPERTY} is {@code true}: the way to record a deliberate schema change.
 */
public final class PostgreSqlSchemaSnapshot {

  /** Set to {@code true} to write the snapshot file instead of comparing with it. */
  public static final String UPDATE_PROPERTY = "schema.snapshot.update";

  private static final String LIQUIBASE_TABLES = "('databasechangelog', 'databasechangeloglock')";

  private PostgreSqlSchemaSnapshot() {}

  /** The schema of every named schema in {@code dataSource}'s database. */
  public static String describe(DataSource dataSource, List<String> schemas) {
    Objects.requireNonNull(dataSource, "dataSource");
    try (Connection connection = dataSource.getConnection()) {
      return describe(connection, schemas);
    } catch (SQLException failure) {
      throw new IllegalStateException("Could not read the database schema", failure);
    }
  }

  /** The schema of every named schema, read on {@code connection}. */
  public static String describe(Connection connection, List<String> schemas) throws SQLException {
    Objects.requireNonNull(connection, "connection");
    if (schemas == null || schemas.isEmpty())
      throw new IllegalArgumentException("Name at least one schema to describe");
    var out = new StringBuilder();
    for (String schema : schemas.stream().sorted().toList())
      describeSchema(connection, schema, out);
    return out.toString();
  }

  /**
   * Fails unless {@code actual} equals the snapshot in {@code expected}, naming the first line that
   * differs; with {@value #UPDATE_PROPERTY}=true, writes {@code actual} there instead.
   */
  public static void assertMatches(String actual, Path expected) {
    Objects.requireNonNull(actual, "actual");
    Objects.requireNonNull(expected, "expected");
    try {
      if (Boolean.getBoolean(UPDATE_PROPERTY)) {
        Files.createDirectories(expected.toAbsolutePath().getParent());
        Files.writeString(expected, actual, StandardCharsets.UTF_8);
        return;
      }
      if (!Files.exists(expected))
        throw new AssertionError(
            "No schema snapshot at "
                + expected.toAbsolutePath()
                + "; record it with -D"
                + UPDATE_PROPERTY
                + "=true");
      String recorded = Files.readString(expected, StandardCharsets.UTF_8);
      if (recorded.equals(actual)) return;
      String[] want = recorded.split("\n", -1);
      String[] got = actual.split("\n", -1);
      int line = 0;
      while (line < want.length && line < got.length && want[line].equals(got[line])) line++;
      throw new AssertionError(
          "The schema differs from "
              + expected
              + " at line "
              + (line + 1)
              + ":\n  snapshot: "
              + (line < want.length ? want[line] : "<end>")
              + "\n  database: "
              + (line < got.length ? got[line] : "<end>")
              + "\nIf the change is deliberate, record it with -D"
              + UPDATE_PROPERTY
              + "=true");
    } catch (IOException failure) {
      throw new UncheckedIOException("Could not read or write " + expected, failure);
    }
  }

  private static void describeSchema(Connection c, String schema, StringBuilder out)
      throws SQLException {
    List<String> exists = rows(c, "select nspname from pg_namespace where nspname = ?", schema);
    if (exists.isEmpty()) {
      out.append("schema ").append(schema).append(": absent\n");
      return;
    }
    out.append("schema ").append(schema).append('\n');
    for (String grant :
        rows(
            c,
            "select a.grantee::regrole::text || ' ' || a.privilege_type"
                + " from pg_namespace n, aclexplode(n.nspacl) a where n.nspname = ?"
                + " order by 1",
            schema)) out.append("  grant ").append(grant).append('\n');

    String userRelations =
        "from pg_class c join pg_namespace n on n.oid = c.relnamespace"
            + " where n.nspname = ? and c.relname not in "
            + LIQUIBASE_TABLES
            + " and not exists (select 1 from pg_depend d where d.classid = 'pg_class'::regclass"
            + " and d.objid = c.oid and d.deptype = 'e')";

    for (String table :
        rows(
            c,
            "select c.relname " + userRelations + " and c.relkind in ('r', 'p', 'f') order by 1",
            schema)) describeTable(c, schema, table, out);

    for (String line :
        rows(
            c,
            "select 'sequence ' || s.sequencename || ' ' || s.data_type || ' start ' ||"
                + " s.start_value || ' increment ' || s.increment_by || ' min ' || s.min_value || '"
                + " max ' || s.max_value || ' cache ' || s.cache_size || case when s.cycle then '"
                + " cycle' else '' end || coalesce(' owned by ' || (select t.relname || '.' ||"
                + " a.attname from pg_depend d join pg_class t on t.oid = d.refobjid join"
                + " pg_attribute a on a.attrelid = d.refobjid and a.attnum = d.refobjsubid where"
                + " d.classid = 'pg_class'::regclass and d.objid = (quote_ident(s.schemaname) ||"
                + " '.' || quote_ident(s.sequencename))::regclass and d.deptype in ('a', 'i') limit"
                + " 1), '') from pg_sequences s where s.schemaname = ? and not exists (select 1"
                + " from pg_depend d where d.classid = 'pg_class'::regclass and d.objid ="
                + " (quote_ident(s.schemaname) || '.' || quote_ident(s.sequencename))::regclass and"
                + " d.deptype = 'e') order by s.sequencename",
            schema)) out.append("  ").append(line).append('\n');

    for (String line :
        rows(
            c,
            "select case c.relkind when 'v' then 'view ' else 'materialized view ' end"
                + " || c.relname || E'\\n' || pg_get_viewdef(c.oid, true) "
                + userRelations
                + " and c.relkind in ('v', 'm') order by c.relname",
            schema)) out.append("  ").append(indent(line)).append('\n');

    for (String line :
        rows(
            c,
            "select pg_get_functiondef(p.oid) from pg_proc p"
                + " join pg_namespace n on n.oid = p.pronamespace"
                + " where n.nspname = ? and p.prokind in ('f', 'p')"
                + " and not exists (select 1 from pg_depend d where d.classid = 'pg_proc'::regclass"
                + " and d.objid = p.oid and d.deptype = 'e')"
                + " order by p.proname, pg_get_function_identity_arguments(p.oid)",
            schema)) out.append("  function ").append(indent(line.strip())).append('\n');

    for (String line :
        rows(
            c,
            "select 'enum ' || t.typname || ' ' || ("
                + "select string_agg(e.enumlabel, ', ' order by e.enumsortorder)"
                + " from pg_enum e where e.enumtypid = t.oid)"
                + " from pg_type t join pg_namespace n on n.oid = t.typnamespace"
                + " where n.nspname = ? and t.typtype = 'e'"
                + " union all select 'domain ' || t.typname || ' ' || format_type(t.typbasetype,"
                + " t.typtypmod) || case when t.typnotnull then ' not null' else '' end"
                + " || coalesce(' default ' || t.typdefault, '') || coalesce(' ' || ("
                + "select string_agg(pg_get_constraintdef(k.oid), ' ' order by k.conname)"
                + " from pg_constraint k where k.contypid = t.oid), '')"
                + " from pg_type t join pg_namespace n on n.oid = t.typnamespace"
                + " where n.nspname = ? and t.typtype = 'd'"
                + " union all select 'type ' || t.typname || ' (' || ("
                + "select string_agg(a.attname || ' ' || format_type(a.atttypid, a.atttypmod),"
                + " ', ' order by a.attnum) from pg_attribute a"
                + " where a.attrelid = t.typrelid and a.attnum > 0 and not a.attisdropped) || ')'"
                + " from pg_type t join pg_namespace n on n.oid = t.typnamespace"
                + " join pg_class r on r.oid = t.typrelid"
                + " where n.nspname = ? and t.typtype = 'c' and r.relkind = 'c'"
                + " order by 1",
            schema,
            schema,
            schema)) out.append("  ").append(line).append('\n');
  }

  private static void describeTable(Connection c, String schema, String table, StringBuilder out)
      throws SQLException {
    String relation = "(quote_ident(?) || '.' || quote_ident(?))::regclass";
    out.append("  table ")
        .append(table)
        .append(
            one(
                c,
                "select case c.relkind when 'p' then ' partitioned' when 'f' then ' foreign'"
                    + " else '' end || case c.relpersistence when 'u' then ' unlogged' else '' end"
                    + " || coalesce(' ' || pg_get_partkeydef(c.oid), '')"
                    + " || coalesce(' with (' || array_to_string(c.reloptions, ', ') || ')', '')"
                    + " || case when c.relrowsecurity then ' row-level-security' else '' end"
                    + " || case when c.relforcerowsecurity then ' forced' else '' end"
                    + " || coalesce(' -- ' || obj_description(c.oid, 'pg_class'), '')"
                    + " from pg_class c where c.oid = "
                    + relation,
                schema,
                table))
        .append('\n');
    for (String column :
        rows(
            c,
            "select a.attname || ' ' || format_type(a.atttypid, a.atttypmod)"
                + " || case when a.attnotnull then ' not null' else '' end"
                + " || case a.attidentity when 'a' then ' generated always as identity'"
                + " when 'd' then ' generated by default as identity' else '' end"
                + " || case when a.attgenerated = 's'"
                + " then ' generated always as (' || pg_get_expr(d.adbin, d.adrelid) || ') stored'"
                + " when d.adbin is not null then ' default ' || pg_get_expr(d.adbin, d.adrelid)"
                + " else '' end"
                + " || case when a.attcollation <> 0 and a.attcollation <> t.typcollation"
                + " then ' collate ' || (select collname from pg_collation"
                + " where oid = a.attcollation) else '' end"
                + " || coalesce(' -- ' || col_description(a.attrelid, a.attnum), '')"
                + " from pg_attribute a join pg_type t on t.oid = a.atttypid"
                + " left join pg_attrdef d on d.adrelid = a.attrelid and d.adnum = a.attnum"
                + " where a.attrelid = "
                + relation
                + " and a.attnum > 0 and not a.attisdropped order by a.attnum",
            schema,
            table)) out.append("    column ").append(column).append('\n');
    for (String constraint :
        rows(
            c,
            "select conname || ' ' || pg_get_constraintdef(oid) from pg_constraint"
                + " where conrelid = "
                + relation
                + " order by conname",
            schema,
            table)) out.append("    constraint ").append(constraint).append('\n');
    for (String index :
        rows(
            c,
            "select pg_get_indexdef(i.indexrelid) from pg_index i join pg_class x"
                + " on x.oid = i.indexrelid where i.indrelid = "
                + relation
                + " order by x.relname",
            schema,
            table)) out.append("    index ").append(index).append('\n');
    for (String trigger :
        rows(
            c,
            "select pg_get_triggerdef(oid) from pg_trigger where tgrelid = "
                + relation
                + " and not tgisinternal order by tgname",
            schema,
            table)) out.append("    trigger ").append(trigger).append('\n');
    for (String policy :
        rows(
            c,
            "select policyname || ' ' || permissive || ' ' || cmd || ' to '"
                + " || array_to_string(roles, ',') || coalesce(' using ' || qual, '')"
                + " || coalesce(' check ' || with_check, '') from pg_policies"
                + " where schemaname = ? and tablename = ? order by policyname",
            schema,
            table)) out.append("    policy ").append(policy).append('\n');
    for (String grant :
        rows(
            c,
            "select a.grantee::regrole::text || ' ' || a.privilege_type"
                + " from pg_class c, aclexplode(c.relacl) a where c.oid = "
                + relation
                + " order by 1",
            schema,
            table)) out.append("    grant ").append(grant).append('\n');
  }

  private static String indent(String text) {
    return text.replace("\n", "\n    ");
  }

  private static String one(Connection c, String sql, String... parameters) throws SQLException {
    List<String> values = rows(c, sql, parameters);
    return values.isEmpty() || values.get(0) == null ? "" : values.get(0);
  }

  private static List<String> rows(Connection c, String sql, String... parameters)
      throws SQLException {
    try (PreparedStatement statement = c.prepareStatement(sql)) {
      for (int i = 0; i < parameters.length; i++) statement.setString(i + 1, parameters[i]);
      try (ResultSet result = statement.executeQuery()) {
        List<String> values = new ArrayList<>();
        while (result.next()) values.add(result.getString(1));
        return values;
      }
    }
  }
}

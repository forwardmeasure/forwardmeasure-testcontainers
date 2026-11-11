# ForwardMeasure Testcontainers

Reusable, framework-neutral Testcontainers fixtures with small framework-specific lifecycle adapters.

The PostgreSQL foundation is split into three responsibilities:

- `forwardmeasure-testcontainers-postgresql` owns configuration and explicit container lifecycle.
- `forwardmeasure-testcontainers-junit-jupiter` owns per-test-class JUnit lifecycle and parameter injection.
- `forwardmeasure-testcontainers-quarkus` maps the same running fixture into Quarkus default and named datasource properties.

Fixtures never log credentials. Consumers can use the core lifecycle without JUnit or Quarkus, and every owner must close what it starts.

See [the architecture](docs/architecture.md).

## Cassandra and OpenSearch for large suites

`forwardmeasure-testcontainers-cassandra` configures Cassandra through an
immutable `CassandraContainerConfiguration` (image, heap, memory, password
authentication, a caller-supplied `cassandra.yaml`, startup timeout, network)
and creates and drops unique keyspaces through the Cassandra driver.
`CassandraTestContainers.shared(configuration)` and
`OpenSearchTestContainers.shared(configuration)` start one container per
configuration per JVM; a shared container ignores `close()` and is stopped by a
shutdown hook. One shared Cassandra with a fresh keyspace per test class keeps
classes isolated without paying a container start for each:

```java
@WithCassandraContainer(shared = true, keyspacePerClass = true)
class GraphStoreTest {
  @Test
  void writes(CassandraTestContainer cassandra, CassandraKeyspace keyspace) { ... }
}
```

`CassandraContainerExtension.containerFor(Class)` / `keyspaceFor(Class)` and
`OpenSearchContainerExtension.containerFor(Class)` serve Spring and Micronaut
property hooks. In Quarkus, `@WithCassandraTestContainer` and
`@WithOpenSearchTestContainer` emit exactly the configuration properties they
name, for example
`@WithCassandraTestContainer(shared = true, keyspaceProperty = "app.keyspace")`.

The staged replacement for Data Fabric's existing Quarkus utility is documented in [Data Fabric migration](docs/data-fabric-migration.md).

## Keycloak

`forwardmeasure-testcontainers-keycloak` runs a real Keycloak distribution and
imports a caller-owned realm document. It exposes password-grant and
client-credentials token helpers so application tests exercise actual issuer,
signature, audience, authorized-party, role and service-account behaviour
instead of manufacturing JWTs or mocking the identity provider.

## Local image revisions

`forwardmeasure-testcontainers-images` refuses a locally built ForwardMeasure
image that was not built from the current state of the checkout that builds
it. The platform's `container-image` profile labels every image with
`org.opencontainers.image.revision` (the repository's HEAD commit, with
`-dirty` appended when tracked files had uncommitted changes) and
`org.opencontainers.image.source` (the repository's name). A fixture calls
`LocalImageRevision.requireBuiltFrom(checkoutProperty, ImageModule.of(image, artifactId), ...)`
before it starts any container; the call fails with each mismatching image,
its recorded revision (or that it has none), the checkout's HEAD and the
`forwardmeasure-platform/build.sh --module :<artifactId>` command that
rebuilds it. An image built with uncommitted changes is accepted only while
the checkout has uncommitted changes at the same HEAD, with a warning that
the changes may differ. The checkout property is required and names a
sibling checkout; the consuming POM sets it from `${project.basedir}`. There
is no way to turn the check off.

`@WithLocalImageRevisions` (JUnit Jupiter) runs the same check for a test
class. Declare it above the class's container annotations: JUnit runs
class-level extensions in declaration order.

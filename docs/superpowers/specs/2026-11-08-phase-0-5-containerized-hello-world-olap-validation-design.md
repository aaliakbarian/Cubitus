# Cubitus Phase 0.5 Containerized Hello-World OLAP Validation Design

**Date:** 2026-11-08

**Branch:** `main`

**Base:** `ebec9fc8587f456b8c1e27e61275399a6ce71185`

**Status:** Approved architecture; written specification awaiting approval; implementation not started

**GitHub milestone:** `#1 Phase 0.5 — Containerized Hello-World OLAP Validation Gate`

**Phase-tracking issue:** `#2 Phase 0.5 — Containerized Hello-World OLAP Validation Gate`

**Deliverable issue:** `#1 Containerized Hello-World OLAP Validation`

## Intent

Phase 0.5 is a mandatory validation gate before broader Cubitus product development. It proves that the existing containerized Cubitus server still performs inherited Mondrian ROLAP behavior end to end through its deployed XMLA endpoint.

The validation uses a tiny disposable PostgreSQL warehouse with manually known results. It exercises the real server WAR, Tomcat application, guarded XMLA servlet, Mondrian datasource and catalog loading, pgJDBC, relational SQL execution, XMLA DISCOVER, MDX EXECUTE, multidimensional serialization, and exact cell assertions.

PostgreSQL is only a test warehouse in this phase. It is not the future Cubitus metadata store.

## Approved Approach

The selected approach is raw SOAP/XMLA against the actual deployed Cubitus container, using the committed default `compose.yaml` together with a dedicated committed `compose.hello-world.yaml` test override.

The configured OLAP validation remains separate from the existing degraded-mode `verify-container.sh` acceptance. A small Python standard-library validator performs structural XML assertions. Credential-free deterministic fixtures are committed; credentials and the credential-bearing datasource document are generated under a temporary directory outside the repository.

Alternatives considered and rejected:

- A Java/Testcontainers harness would add dependencies, lifecycle code, and a parallel integration-test framework without improving fidelity to the deployed `/xmla` boundary.
- Direct `docker run` orchestration would replace declarative Compose topology with more imperative network, volume, mount, readiness, and cleanup code.
- Generating the complete Compose override dynamically would hide a meaningful two-service topology in shell quoting and make review and CI diagnosis harder.

## Permanent Development Isolation Rule

Cubitus development follows these rules beyond Phase 0.5:

- Prefer Docker and Docker Compose for project-specific infrastructure, databases, services, and auxiliary development dependencies.
- Avoid installing project-specific infrastructure directly into WSL when a practical containerized alternative exists.
- Use project-scoped containers, networks, volumes, and disposable configuration.
- Internal services such as PostgreSQL and Redis do not publish host ports unless direct host access is explicitly required.
- APIs, web applications, UIs, and other developer-facing services that require manual inspection publish only the necessary ports for access from the Windows 11 host.
- Prefer localhost-only publication such as `127.0.0.1:<host-port>:<container-port>`.
- Do not default to LAN-wide `0.0.0.0` exposure.
- Checked teardown removes disposable infrastructure and temporary credentials and configuration.

For Phase 0.5 specifically:

- Default Compose keeps `127.0.0.1:8080:8080`. Configured acceptance replaces that mapping with `127.0.0.1:${CUBITUS_HOST_PORT}:8080` using `ports: !override`; PostgreSQL stays internal and unrelated products are never modified to free a port.
- `CUBITUS_HOST_PORT` is caller-overridable. When unset, the verifier selects the first free localhost port in the bounded range 18080–18089; an explicitly occupied port fails clearly. After startup, authoritative Compose port output must be exactly `127.0.0.1:<selected-port>`; every request URL derives from it and the verifier prints `Cubitus verification endpoint: http://localhost:<port>`.
- PostgreSQL remains internal to the Compose network and has no host-published port.

## 1. Goal and Acceptance Boundary

The required validation chain is:

```text
PostgreSQL test warehouse starts and is seeded
        ↓
pgJDBC is present in the Cubitus server runtime
        ↓
Cubitus starts with external datasource and catalog configuration
        ↓
GET /health returns 200 and OK
        ↓
POST /xmla is not in controlled degraded 503 mode
        ↓
MDSCHEMA_MEMBERS discovers the Product leaves
        ↓
Multidimensional EXECUTE runs the approved MDX
        ↓
Mondrian generates and PostgreSQL executes relational SQL
        ↓
XMLA axes and cells exactly match manually known aggregates
```

Acceptance requires all of the following:

- PostgreSQL becomes healthy with the deterministic schema and seed rows.
- Cubitus `/health` returns HTTP 200 and body `OK`.
- Configured `/xmla` does not return the degraded HTTP 503 response.
- DISCOVER returns exactly the two Product leaf members.
- EXECUTE returns the All member and both Product leaves.
- All six measure/member coordinates contain the exact expected values.
- Neither XMLA response contains a SOAP Fault, including faults carried with HTTP 200.
- pgJDBC is positively present in the Maven runtime inventory, WAR, and exploded application.
- All disposable infrastructure and temporary sensitive files are removed after success, failure, or interruption.

`/health` remains an application-liveness endpoint. It does not become database or OLAP readiness.

## 2. Architecture and Component Boundaries

```text
compose.yaml                         unchanged product topology
        +
compose.hello-world.yaml             committed test-only override
        ↓
Cubitus/Tomcat container ── JDBC ── PostgreSQL container
        ↑
raw SOAP/XMLA over localhost:<selected-port>
        ↑
verify-hello-world.sh
        ↓
Python standard-library XML validator
```

Component ownership is:

- `mondrian`: unchanged inherited OLAP engine and XMLA implementation.
- `server`: owns the PostgreSQL runtime JDBC dependency and WAR packaging.
- `compose.yaml`: remains the default one-service Cubitus topology.
- `compose.hello-world.yaml`: owns only the disposable PostgreSQL service and configured-test mounts and dependencies.
- configured acceptance script: owns test orchestration, bounded waits, HTTP calls, diagnostics, and teardown.
- Python validator: owns structural XMLA assertions and exact expected-result comparison.
- existing `verify-container.sh`: continues to own unconfigured/degraded runtime acceptance.

Configured servlet state is not treated as OLAP readiness. Datasource XML parsing, catalog loading, driver loading, JDBC connectivity, and schema loading remain lazy and must be proven through successful XMLA operations.

## 3. PostgreSQL Warehouse Schema and Exact Seed Rows

The committed credential-free initialization SQL defines only the model needed by this gate:

```sql
CREATE TABLE dim_product (
    product_id   INTEGER PRIMARY KEY,
    product_name VARCHAR(64) NOT NULL UNIQUE
);

CREATE TABLE fact_sales (
    product_id INTEGER NOT NULL REFERENCES dim_product(product_id),
    quantity   INTEGER NOT NULL,
    amount     NUMERIC(12, 2) NOT NULL
);

INSERT INTO dim_product (product_id, product_name) VALUES
    (1, 'Widget'),
    (2, 'Gadget');

INSERT INTO fact_sales (product_id, quantity, amount) VALUES
    (1, 2, 10.00),
    (1, 3, 15.00),
    (2, 4, 40.00),
    (2, 3, 20.00);
```

There is no fact-row surrogate key because it contributes nothing to this validation. Multiple fact rows per Product force relational aggregation rather than returning one precomputed row per result member.

## 4. Exact Manually Calculated Expected Totals

| Product member | Quantity arithmetic | Quantity | Amount arithmetic | Sales Amount |
| --- | --- | ---: | --- | ---: |
| Widget | `2 + 3` | 5 | `10.00 + 15.00` | 25.00 |
| Gadget | `4 + 3` | 7 | `40.00 + 20.00` | 60.00 |
| All Products | `5 + 7` | 12 | `25.00 + 60.00` | 85.00 |

The exact EXECUTE coordinate contract is:

```text
([Measures].[Sales Amount], [Product].[All Products]) = 85.00
([Measures].[Quantity],     [Product].[All Products]) = 12
([Measures].[Sales Amount], [Product].[Widget])       = 25.00
([Measures].[Quantity],     [Product].[Widget])       = 5
([Measures].[Sales Amount], [Product].[Gadget])       = 60.00
([Measures].[Quantity],     [Product].[Gadget])       = 7
```

## 5. HelloWorld Mondrian Schema Design

The committed external catalog uses these semantic names:

| Concept | Name |
| --- | --- |
| Datasource | `HelloWorld` |
| Catalog | `HelloWorld` |
| Mondrian schema | `HelloWorld` |
| Cube | `Sales` |
| Private dimension | `Product` |
| Hierarchy | `Product` |
| Level | `Product` |
| All member | `All Products` |
| Measures | `Sales Amount`, `Quantity` |

The catalog design is:

```xml
<Schema name="HelloWorld">
  <Cube name="Sales">
    <Table name="fact_sales"/>

    <Dimension name="Product" foreignKey="product_id">
      <Hierarchy
          hasAll="true"
          allMemberName="All Products"
          primaryKey="product_id">
        <Table name="dim_product"/>
        <Level
            name="Product"
            column="product_id"
            nameColumn="product_name"
            type="Integer"
            uniqueMembers="true"/>
      </Hierarchy>
    </Dimension>

    <Measure
        name="Sales Amount"
        column="amount"
        aggregator="sum"
        datatype="Numeric"/>

    <Measure
        name="Quantity"
        column="quantity"
        aggregator="sum"
        datatype="Integer"/>
  </Cube>
</Schema>
```

Expected unique names are:

```text
[Product]
[Product].[Product]
[Product].[All Products]
[Product].[Widget]
[Product].[Gadget]
[Measures].[Sales Amount]
[Measures].[Quantity]
```

Leaf-member ordering is not part of the acceptance contract.

## 6. Datasource Configuration Design

The credential-bearing `datasources.xml` is generated outside the repository for each acceptance run. Its logical content is:

```xml
<DataSources>
  <DataSource>
    <DataSourceName>HelloWorld</DataSourceName>
    <DataSourceDescription>Cubitus Hello-World OLAP validation</DataSourceDescription>
    <URL>http://localhost:8080/xmla</URL>
    <DataSourceInfo>Provider=mondrian;Jdbc=jdbc:postgresql://postgres:5432/hello_world;JdbcUser=cubitus_test;JdbcPassword=GENERATED;JdbcDrivers=org.postgresql.Driver</DataSourceInfo>
    <ProviderName>Mondrian</ProviderName>
    <ProviderType>MDP</ProviderType>
    <AuthenticationMode>Unauthenticated</AuthenticationMode>
    <Catalogs>
      <Catalog name="HelloWorld">
        <Definition>file:/opt/cubitus/config/HelloWorld.xml</Definition>
      </Catalog>
    </Catalogs>
  </DataSource>
</DataSources>
```

The generator uses Python `xml.etree.ElementTree` rather than string interpolation so credentials are correctly escaped.

`DataSourceName` is the repository database key and XMLA `DataSourceInfo=HelloWorld` selects it. The catalog definition deliberately uses a `file:` URI. A bare external path beginning `/` is not used because the existing servlet locator can interpret it as a web-application resource.

## 7. PostgreSQL JDBC Dependency Strategy

The approved dependency is:

```text
org.postgresql:postgresql:42.7.14
```

The root POM receives a `postgresql.version` property, following the reactor's existing centralized version convention. `server/pom.xml` receives the dependency with runtime scope:

```xml
<dependency>
  <groupId>org.postgresql</groupId>
  <artifactId>postgresql</artifactId>
  <version>${postgresql.version}</version>
  <scope>runtime</scope>
</dependency>
```

The driver belongs only to the server runtime boundary because Mondrian loads it through JDBC at runtime. It is not added to `mondrian/pom.xml`, copied manually in the Dockerfile, or installed into Tomcat's global libraries.

Normal Maven WAR dependency packaging places it in `WEB-INF/lib`, after which the existing Docker build carries the exploded WAR into the runtime image.

## 8. Test Credential Strategy

Fixed disposable identifiers are:

```text
database: hello_world
user:     cubitus_test
```

The password is randomly generated for each run with Python's `secrets` module. The same Python standard library used for XML validation is therefore sufficient; no credential-generation dependency is added.

Rules:

- No `.env` file is created.
- No password or credential-bearing datasource document is committed.
- Credentials are not printed in command output, captured diagnostics, JVM arguments, or application logs.
- Temporary environment variables exist only for the acceptance process and test containers.
- `datasources.xml` is generated beneath a validated `mktemp -d` directory outside the repository.
- The generated datasource and copied catalog are mounted read-only.
- Teardown removes the entire temporary directory on success, failure, or interruption.

## 9. Docker and Compose Topology

The acceptance command composes the committed files:

```text
docker compose
  -f compose.yaml
  -f compose.hello-world.yaml
  --project-name <unique-project>
```

The committed override:

- adds a test-only `postgres` service using exact image `postgres:17.11-alpine3.24`;
- gives PostgreSQL no host-published port;
- declares one project-scoped named data volume;
- mounts committed initialization SQL read-only under `/docker-entrypoint-initdb.d/`;
- receives database, user, and generated password through required environment substitutions;
- defines the bounded PostgreSQL healthcheck;
- gives Cubitus `depends_on.postgres.condition: service_healthy`;
- mounts the temporary configuration directory read-only at `/opt/cubitus/config`;
- sets `CUBITUS_DATASOURCES=/opt/cubitus/config/datasources.xml`;
- replaces the base host mapping using `ports: !override` with only `127.0.0.1:${CUBITUS_HOST_PORT}:8080`, preserving container port 8080 and default Compose behavior.

The override does not turn PostgreSQL into a product service and does not alter default Compose behavior.

## 10. PostgreSQL Readiness Strategy

The PostgreSQL healthcheck performs both:

```text
pg_isready
    &&
psql assertion that dim_product contains exactly 2 rows
```

The seed assertion prevents the temporary initialization server from being mistaken for a fully initialized warehouse.

The approved bounds are:

```text
start_period: 5s
interval:     2s
timeout:      3s
retries:      30
```

Cubitus starts only after PostgreSQL is healthy. The acceptance script then uses a separately bounded `/health` polling loop with a fixed attempt count and fixed curl connection and total timeouts. DISCOVER and EXECUTE calls also have explicit connection and total timeouts.

No arbitrary long sleep or unbounded retry is permitted.

## 11. XMLA DISCOVER Request Contract

The primary metadata proof is `MDSCHEMA_MEMBERS`, not `DISCOVER_DATASOURCES`.

Properties:

```text
DataSourceInfo = HelloWorld
Catalog        = HelloWorld
Format         = Tabular
Content        = SchemaData
```

Restrictions:

```text
CATALOG_NAME          = HelloWorld
CUBE_NAME             = Sales
DIMENSION_UNIQUE_NAME = [Product]
HIERARCHY_UNIQUE_NAME = [Product]
LEVEL_UNIQUE_NAME     = [Product].[Product]
```

The committed SOAP 1.1 request uses XMLA namespace `urn:schemas-microsoft-com:xml-analysis` and HTTP content type `text/xml; charset=UTF-8`.

Its request structure is:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<soapenv:Envelope
    xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
  <soapenv:Body>
    <Discover xmlns="urn:schemas-microsoft-com:xml-analysis">
      <RequestType>MDSCHEMA_MEMBERS</RequestType>
      <Restrictions>
        <RestrictionList>
          <CATALOG_NAME>HelloWorld</CATALOG_NAME>
          <CUBE_NAME>Sales</CUBE_NAME>
          <DIMENSION_UNIQUE_NAME>[Product]</DIMENSION_UNIQUE_NAME>
          <HIERARCHY_UNIQUE_NAME>[Product]</HIERARCHY_UNIQUE_NAME>
          <LEVEL_UNIQUE_NAME>[Product].[Product]</LEVEL_UNIQUE_NAME>
        </RestrictionList>
      </Restrictions>
      <Properties>
        <PropertyList>
          <DataSourceInfo>HelloWorld</DataSourceInfo>
          <Catalog>HelloWorld</Catalog>
          <Format>Tabular</Format>
          <Content>SchemaData</Content>
        </PropertyList>
      </Properties>
    </Discover>
  </soapenv:Body>
</soapenv:Envelope>
```

The validator requires:

- HTTP 200;
- no SOAP Fault;
- the expected `DiscoverResponse` and XMLA rowset structure;
- exactly two result rows;
- exactly `[Product].[Widget]` and `[Product].[Gadget]` as a set;
- expected captions, hierarchy, and leaf-level unique name for both rows;
- no additional members.

The level restriction excludes the All member from this leaf-member proof. EXECUTE separately proves `[Product].[All Products]`.

## 12. XMLA EXECUTE Request Contract

Properties:

```text
DataSourceInfo = HelloWorld
Catalog        = HelloWorld
Format         = Multidimensional
AxisFormat     = TupleFormat
Content        = Data
```

The committed SOAP 1.1 request posts to the actual `/xmla` servlet with content type `text/xml; charset=UTF-8`.

Its request structure is:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<soapenv:Envelope
    xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
  <soapenv:Body>
    <Execute xmlns="urn:schemas-microsoft-com:xml-analysis">
      <Command>
        <Statement>
          SELECT
            {[Measures].[Sales Amount], [Measures].[Quantity]} ON COLUMNS,
            Union(
              {[Product].[All Products]},
              [Product].[Product].Members
            ) ON ROWS
          FROM [Sales]
        </Statement>
      </Command>
      <Properties>
        <PropertyList>
          <DataSourceInfo>HelloWorld</DataSourceInfo>
          <Catalog>HelloWorld</Catalog>
          <Format>Multidimensional</Format>
          <AxisFormat>TupleFormat</AxisFormat>
          <Content>Data</Content>
        </PropertyList>
      </Properties>
    </Execute>
  </soapenv:Body>
</soapenv:Envelope>
```

The validator requires:

- HTTP 200;
- no SOAP Fault;
- the expected `ExecuteResponse` and multidimensional dataset structure;
- exactly two expected measure tuples on Axis0;
- exactly the All member and two leaf members on Axis1;
- exactly six nonempty cells;
- the exact coordinate values defined in this specification.

HTTP 200 alone never counts as XMLA success.

## 13. Exact MDX Query

```mdx
SELECT
  {
    [Measures].[Sales Amount],
    [Measures].[Quantity]
  } ON COLUMNS,
  Union(
    {
      [Product].[All Products]
    },
    [Product].[Product].Members
  ) ON ROWS
FROM [Sales]
```

This uses repository-proven Mondrian syntax for measures on columns, level `.Members`, an explicit All member, `Union`, and detail plus grand-total rows.

The query does not add `ORDER`. Result-member order is not an assertion.

## 14. XMLA Parsing and Assertion Strategy

One small Python 3 validator uses only:

```text
xml.etree.ElementTree
decimal.Decimal
json
argparse
```

The acceptance script preflights `python3` before creating infrastructure and fails with a clear message if it is unavailable.

Shared processing:

1. Parse XML and fail on malformed input.
2. Locate the SOAP 1.1 Body structurally.
3. Reject any SOAP Fault, including faults returned with HTTP 200.
4. Require the expected XMLA response element.
5. Require the appropriate rowset or multidimensional namespace.

DISCOVER processing:

- converts each row to a field map;
- indexes rows by `MEMBER_UNIQUE_NAME`;
- compares member sets rather than document order;
- asserts caption, hierarchy, and level;
- rejects duplicates, missing fields, and extra rows.

EXECUTE processing:

- reads Axis0 and Axis1 tuples and their `UName` elements;
- permits only the expected Axis0, Axis1, and optional SlicerAxis structure;
- identifies measures and Product rows by unique name rather than tuple position;
- maps `CellOrdinal` using returned axis positions, with Axis0 varying fastest:

```text
ordinal = axis0_index + axis0_count * axis1_index
```

- reads raw `Value`, not presentation-only `FmtValue`;
- parses values with `Decimal`;
- requires exactly six nonempty expected cells;
- rejects missing, duplicate, unknown, or out-of-range tuples, ordinals, and values;
- compares the coordinate/value map with committed expected JSON.

The expected JSON represents numeric values as strings:

```json
{
  "[Product].[All Products]": {
    "[Measures].[Sales Amount]": "85.00",
    "[Measures].[Quantity]": "12"
  },
  "[Product].[Widget]": {
    "[Measures].[Sales Amount]": "25.00",
    "[Measures].[Quantity]": "5"
  },
  "[Product].[Gadget]": {
    "[Measures].[Sales Amount]": "60.00",
    "[Measures].[Quantity]": "7"
  }
}
```

The validator includes a small runnable self-test for SOAP-Fault rejection and cell-coordinate mapping. No XML or testing dependency is added.

## 15. Generated SQL Evidence Strategy

Primary evidence is the correct result through the configured PostgreSQL-backed path:

- PostgreSQL is the only source for the model.
- Each Product has multiple relational fact rows.
- No source contains precomputed Product or grand totals.
- Exact detail and grand-total cells return through Mondrian's XMLA endpoint.

These facts prove relational aggregation through the inherited JDBC path without turning incidental log formatting into a contract.

Cubitus and PostgreSQL logs are captured only for failure diagnostics. Phase 0.5 does not enable statement auditing, install PostgreSQL extensions, or assert SQL log text. If future troubleshooting reveals a genuine ambiguity, stronger SQL tracing requires separate approval.

## 16. Degraded-Mode Regression Strategy

The two acceptance concerns remain independent:

```text
verify-container.sh
  → no datasource
  → /health returns 200 and OK
  → /xmla returns the controlled 503 response
```

```text
verify-hello-world.sh
  → configured external datasource and catalog
  → /health returns 200 and OK
  → DISCOVER and EXECUTE succeed
```

The existing degraded verifier is not replaced, called internally by the configured verifier, or weakened. Final verification invokes both independently. Passing configured mode cannot mask a degraded-mode regression.

## 17. WAR and Runtime Driver Verification

Existing `verify-war.sh` behavior remains intact, including:

- exact Maven runtime inventory to `WEB-INF/lib` comparison;
- CUP runtime closure checks;
- JavaCC, Servlet, JSP, and generator exclusions;
- license checks;
- exactly one Mondrian JAR;
- HealthServlet bytecode independence from Mondrian, olap4j, JDBC, and datasource resolution.

Positive pgJDBC assertions are added:

- Maven runtime dependency inventory contains exactly one `postgresql-42.7.14.jar`;
- extracted `WEB-INF/lib` contains exactly one matching JAR;
- the inventory and WAR library sets continue to match exactly.

Configured container acceptance also requires exactly one:

```text
/usr/local/tomcat/webapps/ROOT/WEB-INF/lib/postgresql-42.7.14.jar
```

No allow/deny exception weakens the existing packaging verification.

## 18. Teardown and Failure Cleanup

The configured acceptance script reuses the existing verifier's lifecycle conventions:

- unique Compose project name;
- one validated `mktemp -d` root outside the repository;
- traps for `EXIT`, `INT`, and `TERM`;
- primary failure status preserved;
- diagnostics captured and emitted before removal;
- cleanup failure causes or reinforces test failure.

Teardown runs the project-scoped equivalent of:

```text
docker compose down --volumes --remove-orphans
```

It then verifies the absence of:

- project containers;
- project network;
- project-labelled volume;
- generated password and datasource configuration;
- copied catalog;
- XMLA responses and HTTP metadata;
- captured logs;
- temporary directory.

Cleanup targets derive only from the validated unique project name and `mktemp` path. The committed override remains in the repository; no generated override is required.

## 19. Candidate Repository Files to Add or Modify

Modify during implementation:

```text
pom.xml
server/pom.xml
server/src/test/scripts/verify-war.sh
docs/docker-xmla-server.md
```

Add during implementation:

```text
compose.hello-world.yaml
server/src/test/scripts/verify-hello-world.sh
server/src/test/scripts/verify-hello-world-response.py
server/src/test/resources/hello-world/init.sql
server/src/test/resources/hello-world/HelloWorld.xml
server/src/test/resources/hello-world/discover-members.xml
server/src/test/resources/hello-world/execute-sales.xml
server/src/test/resources/hello-world/expected-results.json
```

The later implementation plan may divide these changes into independently reviewable tasks, but it must not change the approved boundaries without returning for architecture approval.

## 20. Files Explicitly Not to Modify

```text
compose.yaml
Dockerfile
mondrian/pom.xml
mondrian/src/main/**
server/src/main/java/org/cubitus/server/DatasourceConfigResolver.java
server/src/main/java/org/cubitus/server/ResolvedServletConfig.java
server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java
server/src/main/java/org/cubitus/server/HealthServlet.java
server/src/main/webapp/WEB-INF/web.xml
server/src/main/resources/log4j2.xml
.vscode/**
master
```

If implementation produces repository evidence of a genuine engine or server defect, work stops for separate diagnosis and architecture review rather than broadening this milestone.

Maven user configuration and historical bootstrap paths remain out of scope.

## 21. GitHub Issue Structure After Implementation Planning

GitHub milestone `#1 Phase 0.5 — Containerized Hello-World OLAP Validation Gate` and phase-tracking issue `#2` contain deliverable issue `#1 Containerized Hello-World OLAP Validation`.

No implementation child issues are created during specification work. After this specification is approved and `superpowers:writing-plans` produces the task breakdown, child issues may cover:

1. pgJDBC runtime packaging and positive WAR verification;
2. deterministic warehouse, catalog, XMLA fixtures, and Compose topology;
3. configured XMLA orchestration, structural parser, assertions, and teardown;
4. final degraded/configured verification, operator documentation, and review.

The approved implementation plan, not this provisional grouping, determines the final child-issue boundaries.

## 22. Acceptance Checklist

Build and packaging:

- Host Maven commands use the established isolated Maven configuration and do not touch prohibited user Maven paths.
- Unit tests pass.
- WAR verification passes.
- pgJDBC 42.7.14 appears exactly once in the Maven runtime inventory, WAR, and exploded container.
- Existing CUP, JavaCC, Servlet/JSP, license, and dependency-inventory checks continue to pass.

Degraded mode:

- Existing `verify-container.sh` passes independently.
- `/health` is HTTP 200 with body `OK`.
- `/xmla` is the exact controlled HTTP 503 response.

Configured mode:

- PostgreSQL reaches healthy within the configured bound.
- The healthcheck confirms exactly two Product rows after initialization.
- Cubitus starts only after PostgreSQL is healthy.
- `/health` is HTTP 200 with body `OK`.
- `/xmla` does not return the degraded response.
- DISCOVER returns HTTP 200 with no SOAP Fault.
- DISCOVER returns exactly Widget and Gadget at `[Product].[Product]`.
- EXECUTE returns HTTP 200 with no SOAP Fault.
- Axis0 contains exactly Sales Amount and Quantity.
- Axis1 contains exactly All Products, Widget, and Gadget.
- Six cell coordinates equal 85/12, 25/5, and 60/7 as specified.
- Assertions do not depend on leaf-member ordering or formatted numeric strings.
- Checked teardown removes every disposable container, network, volume, credential, response, log, and temporary directory.

## 23. Risks and Mitigations

| Risk | Mitigation |
| --- | --- |
| `configured=true` is mistaken for OLAP readiness | Require successful structural DISCOVER and EXECUTE assertions. |
| SOAP Fault is returned with HTTP 200 | Detect SOAP Fault elements before processing results. |
| PostgreSQL accepts connections before initialization completes | Healthcheck combines `pg_isready` with an exact seed-data query. |
| Member ordering differs | Compare DISCOVER sets and map EXECUTE cells through returned tuple coordinates. |
| Numeric presentation differs | Parse raw `Value` with `Decimal`; do not assert `FmtValue`. |
| External catalog path is interpreted as a WAR resource | Use `file:/opt/cubitus/config/HelloWorld.xml`. |
| Credentials leak | Generate under `mktemp`, build XML structurally, suppress sensitive output, and remove on every exit path. |
| Driver is placed in the engine or globally in Tomcat | Declare it only as a server runtime dependency and assert its exact WAR/runtime location. |
| Configured validation replaces degraded coverage | Keep and run both acceptance scripts independently. |
| Cleanup misses a named volume or failed-start artifact | Use a unique Compose project, `down --volumes`, and explicit post-cleanup label checks. |
| Test becomes coupled to SQL-log formatting | Use exact query results as primary SQL evidence; logs are diagnostics only. |
| Floating database image changes behavior | Pin `postgres:17.11-alpine3.24`. |
| Parser accepts partial or unrelated XML | Fail closed on namespaces, response type, axes, tuple sets, cell count, ordinals, and expected values. |
| Test infrastructure is exposed beyond the host | Publish only Cubitus on `127.0.0.1`; leave PostgreSQL internal. |

## 24. Explicit Out-of-Scope List

Phase 0.5 does not add or redesign:

- Keycloak;
- Redis;
- OpenResty;
- a REST API;
- PostgreSQL metadata storage;
- OLAP Studio;
- Account dimensions;
- FoodMart migration;
- authentication or authorization;
- TLS termination;
- general production secret management;
- `/health` readiness semantics;
- new MDX behavior;
- new XMLA protocol behavior;
- MOLAP provider SPI;
- StarRocks;
- ClickHouse;
- Citus;
- Mondrian package renaming;
- speculative Mondrian-core changes;
- a general Java integration-test framework;
- Testcontainers;
- production PostgreSQL deployment topology;
- direct PostgreSQL installation into WSL.

Implementation, implementation planning, child issues, worktree creation, Maven or Docker execution, and product-code changes begin only after this written specification is approved.

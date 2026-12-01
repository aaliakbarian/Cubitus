# Phase 3 XMLA DDL and Metadata Foundation Design

**Status:** Draft for user approval

**Date:** 2026-11-23

**Repository baseline:** `main` at `3a405957a361b728863c636a2f370be199c9b4bd`

## 1. Intent

Phase 3 establishes the managed-model foundation for Cubitus. It adds a
deliberately bounded, SSAS-compatible XMLA/ASSL management surface; makes
PostgreSQL authoritative for managed metadata; maps that metadata into the
existing Mondrian runtime; adds operational administration permissions; and
publishes versioned runtime schema generations transactionally.

The central constraint is:

> Phase 3 must not add an OLAP or data-warehouse runtime concept to Mondrian
> merely because SSAS exposes that concept.

The supported ASSL subset is therefore a compatibility and management model.
Concepts with direct Mondrian equivalents compile to those equivalents.
Concepts that are useful only for management remain Cubitus-owned wrappers.
Concepts without a useful Phase 3 runtime mapping are deferred or rejected.

Phase 3 does not make Mondrian query PostgreSQL metadata tables. The runtime
path remains:

```text
PostgreSQL managed metadata
    -> Cubitus metadata repository
    -> Cubitus model compiler / adapter
    -> versioned Mondrian CatalogContent
    -> existing Mondrian parser and runtime
```

## 2. Current Repository Context

The active Maven reactor remains `mondrian` plus `server` (`pom.xml`). Java 17
is the active release. The Jakarta Servlet WAR, PostgreSQL JDBC 42.7.14, Nimbus
OIDC validation, Phase 2 bearer filter, exact subject membership resolution,
and secured XMLA handler are already owned by the `server` module
(`server/pom.xml`, `server/src/main/java/org/cubitus/server`).

Today, `GuardedMondrianXmlaServlet` initializes the inherited Mondrian XMLA
connection factory from `datasources.xml` and returns controlled `503` when
that legacy configuration is absent. Managed mode must introduce a separate
configured runtime source backed by PostgreSQL metadata; it must not disguise
managed mode as a generated external file.

Mondrian already accepts in-memory schema XML through the `CatalogContent`
connection property and keys its schema pool through `SchemaContentKey`
(`mondrian/src/main/java/mondrian/rolap/RolapConnectionProperties.java`,
`SchemaContentKey.java`, and `RolapSchemaPool.java`). That is the existing
runtime seam for generated managed schemas. The generated content and/or its
managed catalog identity must be version-sensitive so a new connection cannot
reuse an earlier published generation.

The existing default Compose topology starts Cubitus and keeps Keycloak behind
the `security` profile (`compose.yaml`). Phase 3 changes the normal managed
runtime to Cubitus plus an internal metadata PostgreSQL service. Managed mode
is the product default; an explicit `CUBITUS_METADATA_MODE=external`
compatibility setting selects the existing external-catalog path for regression
and migration. The Phase 0.5 PostgreSQL service remains a disposable ROLAP test
warehouse and is not the metadata database.

## 3. Goals

1. Accept standard XMLA `Execute` envelopes containing the supported
   `Create`, `Alter`, and `Delete` ASSL commands.
2. Persist managed models, operational permissions, secrets, versions, and
   structured change records in PostgreSQL.
3. Compile the supported managed model into ordinary Mondrian schema
   structures without adding new Mondrian runtime concepts.
4. Model one managed Database as one XMLA catalog and one generated Mondrian
   Schema.
5. Represent a public ASSL Cube as a Mondrian VirtualCube and each MeasureGroup
   as a private backing regular Cube.
6. Support JDBC DataSources and a constrained DataSourceView relational model.
7. Keep exactly one executable ROLAP DataSource per queryable managed Database.
8. Store JDBC credentials with AES-GCM under an externally delivered master
   key; never persist plaintext credentials.
9. Add server- and database-scoped operational permissions without modifying
   `mondrian.olap.Role` or query-grant semantics.
10. Publish validated schema generations transactionally and keep existing
    sessions pinned to their acquired generation.
11. Return the supported managed ASSL model through
    `DISCOVER_XML_METADATA` and related managed discovery projections.
12. Preserve Phase 0.5 through Phase 2 compatibility and security contracts.

## 4. Non-Goals and Explicit Exclusions

Phase 3 does not implement:

- full SSAS or ASSL compatibility;
- new Mondrian OLAP runtime types;
- cross-source JDBC federation;
- dynamic MDX security expressions;
- managed-model Mondrian `HIDDEN` rollup exposure;
- arbitrary DSV Named Queries or free-form Named Calculations;
- direct LDAP authentication or an identity-provider abstraction;
- partitions or aggregation designs;
- `Process` execution or processing-impact planning;
- `Batch`;
- MiningModel, MiningStructure, or Assembly support;
- MOLAP storage, ingestion, indexing, or processing;
- Redis query caching;
- OpenResty, REST, OLAP Studio, or a metadata history UI;
- an OpenBao requirement, production secret manager, or SecretStore SPI;
- backup/restore, model diff, or rollback user interfaces;
- changes to the MDX parser/evaluator, ROLAP SQL semantics, Mondrian query
  grants, or `/health` liveness semantics; or
- DDL against external catalog compatibility file/URL catalogs.

`MiningModel`, `MiningStructure`, and `Assembly` are permanently unsupported.
`Partition` and `AggregationDesign` are deferred to provider/MOLAP phases.
`Process` is deferred to Phase 16. `Batch` is deferred.

## 5. Approaches Considered

### A. Introduce a temporary file metadata store, then migrate to PostgreSQL

Rejected. It would create a short-lived persistence contract, duplicate
transaction/version work, and make migration to the already-approved
authoritative store harder.

### B. PostgreSQL-owned management model compiled into Mondrian

Selected. PostgreSQL owns stable management identities, definitions,
operational permissions, secrets, and versions. A server-owned compiler emits
ordinary versioned Mondrian `CatalogContent`, allowing the inherited runtime to
remain the query engine.

This separates management compatibility from query execution and creates the
minimum durable foundation required by later phases.

### C. Make Mondrian read Cubitus PostgreSQL metadata directly

Rejected. It would couple the inherited engine to Cubitus persistence, add a
second object model inside Mondrian, and make cache/version correctness harder.

### D. Implement the complete SSAS object model

Rejected. Many SSAS objects have no useful Mondrian or Phase 3 runtime
equivalent. Supporting them would falsely claim compatibility and prematurely
introduce processing and MOLAP concepts.

## 6. Wire Compatibility and Namespace Policy

DDL uses the standard XMLA `Execute` SOAP envelope and the Analysis Services
engine namespace. The canonical emitted namespace is:

```text
http://schemas.microsoft.com/analysisservices/2003/engine
```

The parser may accept documented Microsoft engine namespace variants needed by
supported clients, but only through an explicit allowlist. It must not accept
arbitrary namespaces merely because local element names match. Managed output
uses the canonical namespace above deterministically.

Supported command vocabulary is:

- `Create`, including `ObjectDefinition`, `ParentObject`, and
  `AllowOverwrite`;
- `Alter`, including `Object`, `ObjectDefinition`, `AllowCreate`, and the
  supported `ObjectExpansion` values; and
- `Delete`, including `Object`.

`Statement`, `Cancel`, `Discover`, SOAP sessions, and Phase 2 security continue
through their existing inherited paths. Unsupported command elements and
unsupported ASSL object types produce explicit client/unsupported-object XMLA
faults rather than generic server faults or silent omission.

The one supported server-scoped security mutation is standard XMLA `Alter` of
the fixed ASSL Role whose ID and Name are both `Administrators`. That command
may change membership only. Creating another server Role, deleting the fixed
Role, or changing its fixed permissions is unsupported or forbidden as
appropriate; Section 20 defines the immutable bootstrap-member invariant.

The namespace-aware parser must disable DTDs and external entities, enforce
bounded document size/depth, reject duplicate/conflicting identifiers, and
reject unsupported properties inside otherwise supported objects. Ignoring an
unknown definition is not compatibility.

Microsoft's documented `Create` examples and ASSL description use this engine
namespace. Relevant protocol references include:

- `Create Element (XMLA)`, Microsoft Learn;
- `Defining and Identifying Objects (XMLA)`, Microsoft Learn; and
- `Developing with XMLA in Analysis Services`, Microsoft Learn.

## 7. Supported Management Object Model

The Phase 3 public management subset is:

- Database;
- DataSource;
- DataSourceView;
- Cube;
- MeasureGroup;
- Measure;
- Dimension;
- DimensionAttribute;
- Hierarchy;
- Level;
- Role;
- RoleMember;
- DatabasePermission;
- CubePermission;
- DimensionPermission;
- CubeDimensionPermission; and
- AttributePermission.

Major managed objects have immutable stable IDs and mutable names. PostgreSQL
owns IDs and parent relationships. Generated Mondrian structures use ordinary
names and unique names. Renaming a managed object regenerates every affected
name-based runtime reference in one validated publication; no stable ID is
added to Mondrian core.

The implementation may assign IDs to additional child objects where references
or XMLA identity require them, but it must not expose database row keys as
Mondrian runtime concepts.

## 8. ASSL-to-Mondrian Mapping

| ASSL concept | Managed/runtime mapping | Quality and constraints |
|---|---|---|
| Database | Cubitus managed database -> one XMLA catalog -> one generated `MondrianDef.Schema` | Management wrapper; no Mondrian Database type |
| DataSource | Managed JDBC connection metadata and encrypted credential -> one executable connection context | Adapter required; one executable ROLAP source per queryable Database |
| DataSourceView | Cubitus relational-design records -> Mondrian `Table`, `Join`, `Relation`, and restricted column/expression bindings | Restricted adapter; physical database views are relation names, not inline SQL |
| Cube | Public managed object -> Mondrian `VirtualCube` | Adapter required |
| MeasureGroup | Private generated regular Cube owning a fact relation, measures, grain, and usages | Management wrapper plus adapter |
| Measure | Managed measure -> regular backing-cube `Measure`, exposed through the public VirtualCube | Direct after adapter |
| Dimension | Managed dimension -> shared/private Mondrian dimension plus generated usages | Direct with relationship adapter |
| DimensionAttribute | ASSL attribute metadata -> relevant Mondrian Level and hierarchy-level metadata | Adapter required; no new Mondrian runtime concept |
| Hierarchy | Managed hierarchy -> Mondrian hierarchy | Direct within supported relation model |
| Level | Managed level -> Mondrian level and supported expressions | Direct within supported DSV bindings |
| Role | Managed role -> Mondrian role | Direct projection |
| RoleMember | Exact durable `(issuer, sub)` membership -> generated subject membership for the configured issuer | Adapter required; operational identity remains issuer-qualified |
| DatabasePermission | `Administer`, `ReadDefinition`, and persisted `Process` -> Cubitus operational permissions | Management mapping; `Process` execution deferred |
| CubePermission | supported `Read` -> Mondrian CubeGrant semantics | Adapter required for public VirtualCube/backing-cube projection |
| DimensionPermission / CubeDimensionPermission | supported `Read` -> Mondrian DimensionGrant semantics | Direct where lossless |
| AttributePermission | supported static read/member subset -> Mondrian HierarchyGrant and MemberGrant semantics | Adapter required; dynamic MDX rejected |

The compiler is responsible for detecting name collisions, invalid references,
unsupported mappings, and grant targets that cannot be projected safely.

For the supported DimensionAttribute adapter, an optional NameColumn
`DataType` is retained independently from the key type and may be String,
Numeric, Integer, Boolean, Date, Time, or Timestamp. Other explicit types and
NameColumn bindings to a different relation than the key are rejected. A
present NameColumn with omitted type remains distinct from an absent
NameColumn. Metadata written before this field was retained has an unknown
authored type; discovery omits it rather than inventing a value.

## 9. Database Invariant and Catalog Identity

The mapping is fixed:

```text
ASSL Database
    -> one Cubitus managed database
    -> one XMLA catalog identity
    -> one generated Mondrian Schema
```

The Database stable ID is its management identity. Its ASSL ID is stable and
its Name is presentation metadata and the public XMLA Catalog name. Normal
clients select a managed database by its current Database Name; DDL Object
paths use the stable ASSL ID. Database names are unique within the managed
server namespace. After rename, new connections use the new Catalog name and
the old name no longer resolves, while an already-open session may retain its
pinned generation. The generated Mondrian Schema name follows the validated
managed name, while version-sensitive content identity prevents stale
schema-pool reuse after rename or publication.

There is no new Mondrian `Database` runtime class. A managed Database is
published through the existing repository/connection abstractions as generated
`CatalogContent`, not written to a physical schema file.

External `datasources.xml` catalog identities remain available only in explicit
compatibility deployments. A managed and external compatibility catalog must
never compete for the same logical namespace in one runtime mode.

## 10. Cube and MeasureGroup Compilation

Each public managed Cube compiles to one Mondrian VirtualCube. Each managed
MeasureGroup compiles to one regular backing Cube that owns:

- exactly one supported fact relation;
- the group's measures;
- the group's grain;
- its dimension usages and relationships; and
- its source binding.

The VirtualCube exposes the union of the supported dimensions and measures
from its backing cubes. A measure belongs to exactly one MeasureGroup. A
MeasureGroup belongs to exactly one public Cube.

Backing cube identifiers are deterministic, collision-safe, derived from
stable managed identities, and reserved for Cubitus. They are not public ASSL
identities. Managed discovery and authorization projection must expose the
public Cube, MeasureGroups, and Measures while suppressing backing cubes.

Backing cubes are not an external MDX query surface merely because Mondrian
requires them internally. External statements may select only a public managed
Cube/VirtualCube. The managed query/XMLA boundary validates the resolved cube
against the public-cube registry before execution and rejects reserved backing
cube identities. Reserved naming or `visible=false` alone is insufficient.
Internal compiler, validation, processing, and future provider code may address
backing cubes. If targeted tests prove that server-layer enforcement cannot
reliably guard every execution path, a narrowly scoped Mondrian runtime change
is authorized solely to mark managed backing cubes externally non-addressable;
it must not otherwise alter MDX lookup or execution semantics. Compiler and
XMLA integration tests must prove that clients cannot discover or directly
query a backing cube as another public managed Cube.

This mapping does not add MeasureGroup support to Mondrian's schema parser. It
generates the VirtualCube and regular Cubes that Mondrian already understands.

Phase 3 does not support partitions, aggregation designs, processing commands,
materialized MOLAP state, or SSAS calculations that lack a supported Mondrian
mapping. Those properties are rejected or deferred explicitly.

## 11. Managed JDBC DataSources

Managed DataSource metadata contains at least:

- immutable stable ID and database parent ID;
- ASSL ID and mutable name;
- JDBC URL;
- JDBC driver class;
- supported non-secret connection properties;
- lifecycle state and definition version; and
- optional connection-test status/result metadata that contains no secret.

Credential material is stored separately as described in Section 18.
Credential-bearing URL parameters and public properties are rejected or
normalized into encrypted credential storage; they are never treated as safe
metadata merely because JDBC permits them.

At publication time a queryable Phase 3 ROLAP model has exactly one DataSource
selected as the executable runtime source. All table/view/join bindings in that
queryable model resolve to it. An empty or partially authored Database may have
zero executable DataSources and remain valid managed metadata; it is simply not
queryable. Additional DataSource records may be managed for future
processing/source-binding work, but they cannot make a Phase 3 ROLAP model
executable across physical connections.

`DataSourceConnectionTester` is an internal Cubitus management service, not an
XMLA DDL command. Live testing is explicit and opt-in, with bounded timeouts and
redacted errors. It decrypts credentials only in memory for the duration of the
test and grants no query access. Create/Alter/Database deployment validates
only local metadata, supported driver/configuration shape, reasonably checkable
JDBC URL syntax, encrypted-credential readability, references, and model/DSV
consistency. It never requires the source warehouse to be online. Acceptance,
future Phase 4 REST, and future Studio may invoke the service; Phase 3 does not
invent a proprietary `<TestConnection>` XMLA command.

Consequently, source outage does not block metadata DDL commit. A later ROLAP
query reports the normal runtime JDBC/SQL connection failure. In future MOLAP
phases, an explicit processing job reports the source failure instead.

## 12. Multiple-Source Boundary

Mondrian's current `RolapConnection` and schema operate against one JDBC
connection context. Relations do not carry independently executable
DataSources. Phase 3 therefore supports multiple DataSource records as managed
metadata only when the published ROLAP model still has one executable source.

It does not claim cross-source joins or federation. Phase 7's generic JDBC work
remains a single-runtime-source ROLAP architecture.

The metadata model preserves stable source bindings so future MOLAP processing
can ingest different dimensions or MeasureGroups from different sources into
Cubitus-owned provider storage:

```text
Dimension Customer -> DataSource A -> process -> MOLAP dimension storage/index
Dimension Product  -> DataSource B -> process -> MOLAP dimension storage/index
MeasureGroup Sales -> DataSource C -> process -> MOLAP fact/measure storage/index
query -> Cubitus/provider MOLAP state, not cross-source JDBC joins
```

Phase 12 defines processing/source contracts, Phases 13-15 implement providers,
and Phase 16 orchestrates processing. None of that processing executes in
Phase 3.

## 13. DataSourceView Subset

DataSourceView is a Cubitus management abstraction. It compiles to the existing
Mondrian relational model.

Supported initially:

- physical tables with schema, name, and alias;
- physical database views referenced by schema/name like tables;
- logical single-column primary keys;
- single-key inner relationships/joins;
- aliases required to disambiguate relations; and
- restricted column/expression bindings required by supported Mondrian Level
  and Measure mappings.

Supported-with-restriction means:

- a relationship must form a binary inner join representable by Mondrian's
  `Join` left/right key model;
- a physical database view is referenced as an existing relation and does not
  embed its SQL definition in managed metadata;
- restricted bindings select known columns or the explicitly supported
  Mondrian Level/Measure expression forms, not arbitrary free-form SQL; and
- the published relation graph must be reducible to the tree/joins expected by
  the target Mondrian hierarchy or fact relation.

Deferred:

- composite keys and composite joins;
- arbitrary join types or general relational graphs;
- cross-source ROLAP relationships;
- arbitrary SQL Named Queries;
- arbitrary/free-form SQL Named Calculations;
- partition bindings; and
- unconsumed or provider-specific DSV features.

Complex relational transformations are implemented as physical database views
in Phase 3. Named Queries/calculations may be reconsidered in Phase 7 together
with dialect capability handling, source read-only policy, safe SQL-expression
rules, and least-privileged DataSource credentials. JDBC `setReadOnly` is not a
sufficient security boundary by itself.

DSV validation is semantic, not merely XML shape validation: every level,
measure, fact, key, and relationship reference must resolve to a stable managed
object and compile to valid Mondrian XML.

## 14. PostgreSQL Metadata Ownership

PostgreSQL is authoritative for managed metadata from Phase 3 onward. The
initial implementation stays in `server`; the two-module Maven reactor remains
unchanged unless implementation evidence later justifies a separate module.

The high-level schema contains these groups:

### 14.1 Infrastructure

- `schema_history`: ordered migration version, description, checksum, applied
  timestamp, and runner identity;
- managed database/catalog records with `model_version`, `security_version`,
  queryability state, and current lifecycle;
- published-generation metadata sufficient to identify the current compiled
  model; and
- structured metadata-change records.

### 14.2 Source and relational design

- DataSource metadata;
- separately encrypted DataSource credentials;
- DataSourceView metadata;
- physical table/view references, key, relationship, alias, and restricted
  binding records; and
- stable source bindings.

### 14.3 Multidimensional model

- Cube;
- MeasureGroup and fact/grain/source bindings;
- Measure;
- Dimension;
- DimensionAttribute;
- Hierarchy;
- Level;
- dimension-usage/relationship records; and
- definition versions on major objects.

### 14.4 Security and operations

- server administrators keyed by `(issuer, sub)` with immutable bootstrap flag;
- database Roles and exact `(issuer, sub)` RoleMembers;
- operational permissions;
- query-grant records targeting stable managed object IDs; and
- actor identity on DDL/change records.

### 14.5 Change tracking

- database ID and old/new model/security versions;
- affected object ID/type and old/new definition versions;
- structured change kind;
- stable references/dependencies sufficient for future impact calculation;
- authenticated actor `(issuer, sub)`;
- transaction/correlation identity; and
- committed timestamp.

This is a normalized ownership model, not a promise that every child requires
an independently public table or endpoint. The implementation plan may group
value objects where referential integrity, querying, and migrations remain
clear. Definitions must not be stored only as an opaque ASSL document because
stable targets, permissions, validation, and change classification require
structured records.

## 15. Ordered SQL Migrations

Phase 3 uses ordered SQL migrations plus a small Cubitus JDBC runner. No Flyway
or Liquibase dependency is added initially.

Four version/history concepts remain distinct:

```text
metadata DB schema version -> PostgreSQL structure required by Cubitus software
Database.model_version     -> semantic customer-model revision
object.definition_version  -> semantic major-object revision
metadata history/audit     -> optional future product feature
```

Ordered SQL migrations are permanent product upgrade infrastructure, used for
local development, CI clean installs, CI upgrade paths, and production
upgrades. They are not OLAP model-version history.

Migration invariants are:

1. migrations are immutable, ordered resources;
2. a PostgreSQL advisory lock serializes concurrent runners for the metadata
   database;
3. `schema_history` records the migration version and checksum only after a
   successful transaction;
4. an applied-version checksum mismatch fails startup rather than silently
   accepting drift;
5. each transactional migration rolls back on failure;
6. migrations complete before metadata repository, bootstrap, compilation, or
   managed XMLA availability; and
7. database schema migration versions are distinct from OLAP model versions.

If a PostgreSQL operation cannot be transactional, the migration must declare
and safely handle that fact; Phase 3 migrations should remain transactional
where practical. The runner logs version/status, never SQL parameters or
secrets.

## 16. Compose Runtime Topology

The normal managed topology becomes:

```text
Cubitus
metadata PostgreSQL
```

Metadata PostgreSQL uses the repository-established exact image
`postgres:17.11-alpine3.24`, an internal Compose network, no host-published
database port by default,
`pg_isready`, a durable project-scoped named volume, externally delivered
credentials, and an initial development memory budget of 512 MiB. Cubitus
starts managed services only after the database healthcheck succeeds, while
`/health` remains process liveness rather than a new readiness contract. A CPU
limit is not invented without workload evidence; later deployment profiles may
set an evidence-based service-specific budget.

Keycloak remains controlled by the `security` profile. Its durable development
database may use the same PostgreSQL server process only with a separate
database and database user. Separate ownership, credentials, migrations,
backup concerns, and failure diagnosis preserve the architectural independence
between Keycloak storage and Cubitus metadata.

External catalog compatibility mode remains available for regression and
operator migration through `CUBITUS_METADATA_MODE=external`. It uses the
existing datasource property/environment/path resolver and current controlled
degraded behavior. Managed mode is the default in the product Compose topology
and must not fall back silently to external catalog files when metadata startup
fails. In managed mode, an empty repository can serve authenticated
administration/provider metadata but has no catalog to query; metadata database
or migration unavailability fails managed XMLA closed without changing
`/health` into readiness.

All developer-facing HTTP ports remain localhost-only and configurable.
PostgreSQL remains internal. Compose resources remain project-scoped; no global
container name or global network is introduced. Checked acceptance teardown
must not remove the durable product volume except in explicitly disposable
test projects.

## 17. Stable IDs, Names, and Versions

PostgreSQL owns immutable management IDs. Names and generated Mondrian unique
names remain mutable runtime/presentation identities.

At minimum these major objects have stable IDs and definition versions:

- Database;
- DataSource;
- DataSourceView;
- Cube;
- MeasureGroup;
- Dimension; and
- Role.

Other objects receive stable IDs where references, grants, XMLA Object paths,
or change records require them. Public ASSL IDs are unique within the
appropriate parent and remain stable across rename. Parent-child foreign keys
and uniqueness constraints enforce the object hierarchy.

Every Database has a monotonically increasing `model_version`. Every changed
major object has a monotonically increasing `definition_version`. A successful
DDL publication increments the database version once and the versions of the
major objects whose definitions changed. Failed or validation-only operations
increment nothing.

Every Database also has a monotonically increasing `security_version`. A
transaction that changes Role membership, query grants, or database
operational permissions increments it. Security versioning is separate from
ordinary model-generation pinning because revocations must take effect no
later than the subject's next authenticated request.

MetadataChange kinds include at least:

- `PRESENTATION`;
- `SEMANTIC`;
- `BINDING`;
- `SECURITY`;
- `SOURCE`; and
- `PHYSICAL` or `STRUCTURAL` where applicable.

One change can carry multiple structured impacts. Phase 3 records facts; it
does not decide future processing dependency graphs.

## 18. DataSource Secret Storage

Plaintext JDBC credentials are never persisted in PostgreSQL, ASSL output,
Compose files, committed `.env` files, logs, faults, or generated Mondrian
schema content.

Each encrypted credential record stores:

- ciphertext and authentication tag;
- a unique 96-bit AES-GCM nonce;
- algorithm/format version;
- encryption-key version;
- credential type/reference metadata; and
- the stable DataSource/credential identity required to reconstruct associated
  data.

Authenticated associated data binds at least the managed Database ID,
DataSource ID, credential type, and encryption format version. Moving
ciphertext to another DataSource therefore fails authentication.

The AES master key is delivered through a Docker secret or read-only mounted
secret file with restrictive permissions. It is not stored in PostgreSQL or a
JVM argument and is not committed. The key version allows later rotation, but
the rotation lifecycle and SecretStore SPI belong to Phase 6.

Encryption and decryption are server-owned services. Plaintext exists only in
bounded memory during create/update, connection testing, or runtime connection
construction and is cleared/released as practical. Authentication-tag failure,
missing key, or unknown key version fails closed.

## 19. Identity and Operational Authorization

The durable authenticated principal key is `(issuer, sub)`. Phase 2 remains the
authentication authority: every management request requires its validated
bearer `SecurityContext`. XMLA sessions never authenticate a request and do not
freeze authorization; the current bearer identity and current operational
permissions are evaluated on every request.

LDAP/Active Directory federation remains Keycloak-owned, so Cubitus continues
to receive a Keycloak-issued OIDC `(iss, sub)`. Phase 3 and Phase 6 do not add a
generic direct-LDAP identity-provider abstraction. Any future direct external
or hybrid provider generalization belongs to Phase 18.

Operational authorization is separate from `mondrian.olap.Role`.

Server scope:

- Server Administrator.

Database role operational permissions:

- `Administer`;
- `ReadDefinition`; and
- `Process`, stored/reserved for ASSL compatibility but not executable in
  Phase 3.

Server Administrator authorizes management across databases. Database
`Administer` authorizes supported DDL and implies `ReadDefinition` for that
database. `ReadDefinition` permits managed definition discovery but not
mutation. `Process` grants no executable operation until the later processing
phase.

On each bearer-authenticated catalog request, Cubitus compares the session's
security generation with the current database `security_version`. A mismatch
re-resolves current `(issuer, sub)` memberships, grants, and operational
permissions before execution. If the user has no applicable roles, the request
returns `403`. If an existing Mondrian/XMLA session cannot be rebound safely to
the current security generation, Cubitus invalidates it and requires a new
BeginSession/reconnection. An old SessionId or pinned model generation never
preserves revoked permission.

Mondrian Roles continue to control query/data visibility. Token roles,
Keycloak groups, and Keycloak realm/client roles do not become Cubitus
operational permissions.

## 20. Bootstrap Server Administrator

Bootstrap runs after metadata migrations and before managed administration is
declared available:

```text
migrations complete
    -> read persisted bootstrap Server Administrator
    -> if present: use it; do not regrant from configuration
    -> if absent: use temporary Keycloak bootstrap credentials
    -> ensure permanent cubitus-realm user
    -> obtain stable Keycloak issuer + subject
    -> persist bootstrap Server Administrator
```

The permanent username is configurable and defaults to `cubitus-admin`. Its
password is supplied by Docker secret/read-only mounted secret and remains
owned by Keycloak. Cubitus stores no password or password hash.

The temporary Keycloak bootstrap administrator is only a provisioning
credential. It is never a Cubitus authorization identity. The bootstrap flow
is idempotent: it can recover if the Keycloak user was created but PostgreSQL
commit failed, and a database uniqueness constraint permits exactly one
bootstrap administrator record.

First bootstrap requires a reachable configured Keycloak: either the local
`security` profile or an external Keycloak deployment. There is no alternate
local-password or unauthenticated trust path. Without Keycloak, process
`/health` remains liveness-only, but first managed administration remains
unavailable and fails closed. After the persistent administrator identity
exists, temporary Keycloak bootstrap credentials are no longer consulted.

Once persisted, configuration changes must not silently replace or regrant the
bootstrap administrator. The bootstrap record has `bootstrap=true` and cannot
be removed or demoted through Cubitus DDL. That administrator may manage other
Server Administrators.

Server Administrator management uses the fixed standard ASSL server Role:

```text
ID:   Administrators
Name: Administrators
```

The Role and its permissions are fixed; only membership is mutable. A current
Server Administrator may issue standard XMLA `Alter` against this server-scoped
Role to add or remove other administrator members. Creating another server
Role is unsupported/forbidden. Deleting `Administrators` or altering its
permissions is forbidden. An Alter that would remove or demote the persisted
`bootstrap=true` member is rejected atomically. Future REST/Studio
administration must call this same server-administration service rather than
maintaining another permission system.

If Keycloak returns an existing username during first bootstrap, Cubitus binds
only to the exact returned stable subject in the configured realm and records
that identity once. Any later issuer/subject inconsistency fails closed rather
than transferring authority.

Durable Keycloak development storage is required for this permanent identity.
Keycloak database lifecycle remains independent from Cubitus metadata even if
both databases share one PostgreSQL process in development.

## 21. Role and Grant DDL

Phase 3 accepts standard ASSL Role/Members, DatabasePermission,
CubePermission, DimensionPermission, CubeDimensionPermission, and
AttributePermission as its public managed-security model. It compiles the
losslessly supported subset into existing Mondrian SchemaGrant, CubeGrant,
DimensionGrant, HierarchyGrant, and MemberGrant behavior plus Cubitus
operational permissions.

RoleMember persists exact `(issuer, sub)` membership. The compiler projects
members for the configured trusted issuer into the existing Mondrian role
membership representation used by the Phase 2 resolver. No groups, usernames,
emails, display names, or token role claims participate.

The wire subset uses standard ASSL Role and Members/Member/Name structures.
The durable issuer is supplied by the server's validated identity domain while
the standard Member Name carries the exact subject; PostgreSQL still stores and
compares the full `(issuer, sub)` tuple. Database operational permissions use
the standard ASSL DatabasePermission fields `Administer`, `ReadDefinition`, and
`Process`. `Process` is persisted but non-executable. Bootstrap provisioning is
a startup operation, and `DataSourceConnectionTester` is an internal service;
neither introduces a proprietary XMLA command.

Query/data permission mapping is:

- `CubePermission.Read` compiles to Mondrian CubeGrant semantics;
- `DimensionPermission.Read` and `CubeDimensionPermission.Read` compile to
  Mondrian DimensionGrant semantics; and
- standard `AttributePermission` compiles through the managed
  DimensionAttribute adapter to Mondrian HierarchyGrant/MemberGrant semantics
  only when the mapping is lossless.

The compiler synthesizes the minimal Mondrian SchemaGrant container needed to
hold those generated grants; SchemaGrant is not a proprietary public ASSL
element. DimensionAttribute maps to the relevant existing Mondrian Level and
hierarchy-level metadata and does not add a Mondrian runtime concept.

Phase 3 supports static explicit member restrictions that compile
deterministically to Mondrian MemberGrants. Standard ASSL `AllowedSet` and
`DeniedSet` are accepted only when the expression belongs to that supported
static subset. Arbitrary or dynamic MDX security expressions are rejected with
an explicit unsupported-feature XMLA fault; dynamic security is not
implemented.

Static member references are unverified warehouse references, not mandatory
existence constraints on DDL. Create/Alter Role and full Database deployment
accept structurally valid AllowedSet/DeniedSet definitions while the warehouse
is offline or members are absent, deleted, or not yet created. Persist their
original definitions; warehouse row deletion never cascade-deletes grants.
Optional member-existence checks may later be offered by REST/Studio, not
required by XMLA DDL. Supported syntax, stable metadata targets, hierarchy and
attribute identity, grant combinations/order, and mapping remain mandatory.

A database DimensionPermission uses the current database Dimension name in
static member paths and may be authored before any cube uses that Dimension.
It projects into every cube usage alias; a CubeDimensionPermission instead
uses its targeted usage's current name and overrides the global permission for
that usage within the same role. Distinct roles retain native additive union.
Persist a validated author-time structural binding to stable target identities
without replacing the original member strings. Supported target renames retain
the binding; runtime grants and public ASSL use current names. Newly authored
or changed definitions must match current names and targets, never guessed
historical aliases or replacement identities. Upgrade backfill proves the
binding for each legacy literal and fails closed on ambiguity or inconsistency.
The current supported subset also rejects distinct CubeDimension ASSL IDs that
collapse to the same runtime usage name in one cube. A logical usage may occur
in multiple measure groups when its ASSL ID, target dimension, and name agree;
if a permission's selected usage occurrence is removed, the binding is rejected
rather than redirected to another occurrence or replacement identity. An
AttributePermission whose attribute also occurs in an alternate multi-level
hierarchy is rejected because the grant cannot be projected losslessly. Composite
member keys are unsupported for the single-column managed attribute key.

Separate offline structural compilation from native runtime member resolution.
Reuse Mondrian member resolution and Role/Grant enforcement without a member
dictionary, preliminary unrestricted validation schema, or parallel permission
engine. An absent AllowedSet, an explicitly empty AllowedSet, and a nonempty
AllowedSet with no currently matching members remain distinct. Missing allowed
members confer no access; an all-missing set must never become unrestricted.
Missing denied members remain persisted and must not be silently discarded
from future authorization. Resolve restrictions with relevant runtime
authorization refresh; if a denial cannot safely be enforced, conservatively
deny the affected role/request without unnecessarily blocking unrelated roles
or databases. JDBC failure or indeterminate lookup is not proof of absence.
Do not globally enable permissive IgnoreInvalidMembers as a substitute for
these guarantees. Native schema/member caching must not expose a denied member
when it later appears. Restoration plus safe authorization refresh restores
the intended native grant behavior. Security-version revocation remains
effective by the next authenticated request; multi-role union remains additive.

Visual totals mapping is exact for the supported subset:

- `VisualTotals=false`/disabled -> Mondrian `FULL` rollup;
- `VisualTotals=true`/enabled -> Mondrian `PARTIAL` rollup.

Mondrian `HIDDEN` rollup has no lossless supported ASSL equivalent and is not
exposed by PostgreSQL-managed Phase 3 models. External catalog compatibility
mode may retain inherited Mondrian-only role features. Any standard ASSL
permission that cannot map losslessly into this subset is rejected explicitly;
Cubitus does not invent proprietary security XML.

Grant targets are stable managed IDs in PostgreSQL. Compilation resolves those
targets to current Mondrian names/unique names and rejects dangling,
ambiguous, or unsupported targets. Renames update the generated references
without changing the grant target identity.

Mondrian continues to enforce SchemaGrant, CubeGrant, DimensionGrant,
HierarchyGrant, MemberGrant, and multi-role union semantics. Phase 3 does not
add or reinterpret query-grant behavior.

Internal backing cubes require compiler-owned grant projection so public Cube
permissions produce the intended VirtualCube behavior without exposing direct
access to backing cubes. This projection must be verified against existing
role/member filtering and must not create a root/default fallback.

## 22. XMLA Parser and Dispatch Boundary

The preferred server-owned dispatch seam is
`GuardedMondrianXmlaServlet.handleSoapBody()`:

```text
authenticated SOAP request
    -> GuardedMondrianXmlaServlet
    -> inspect namespace-qualified Execute/Command child
       -> Create / Alter / Delete
          -> ASSL parser
          -> immutable command DTO
          -> operational authorization
          -> DDL application service
          -> XMLA response/fault
       -> Discover / Statement / Cancel
          -> existing inherited servlet/request/handler path
```

The override reuses the inherited SOAP envelope, Phase 2 bearer filter,
session-header handling, callbacks, and fault construction. It must not broaden
`DefaultXmlaRequest` just to carry commands that the inherited handler cannot
execute.

The immutable DTO records command kind, namespace, target Object path,
ParentObject path, ObjectDefinition, flags, and supported ObjectExpansion. It
contains no DOM nodes tied to the request lifecycle and no database handle.

Authorization occurs after syntactic/protocol validation sufficient to
identify the command and target, but before managed definitions or secrets are
returned or mutated. Malformed XMLA remains a client/protocol fault; lack of
operational permission remains an authorization fault.

## 23. Create, Alter, and Delete Semantics

### 23.1 Authoring styles and validity

Phase 3 supports both incremental authoring and atomic full-subtree deployment.
An empty Database is valid managed metadata. A partially authored Database is
valid when every currently persisted reference resolves and its present
objects satisfy local structural rules; it need not yet be queryable.

```text
Create Database
    -> Create DataSource
    -> Create DataSourceView
    -> Create Dimension
    -> Create Cube / MeasureGroups
    -> Create Roles / Permissions
```

Database-only, Database-plus-DataSource, and
Database-plus-DataSource-plus-DSV states are valid. A Cube referencing a missing
DSV, or a MeasureGroup referencing a missing source/DSV binding, is invalid and
the transaction is rejected. A model becomes queryable only when the complete
ROLAP compilation invariants are satisfied, including exactly one executable
runtime DataSource.

A Create Database may alternatively carry the complete supported Database
subtree—DataSources, DSVs, Dimensions, Cube/MeasureGroups/Measures, Roles, and
Permissions. The whole subtree validates and commits atomically. This supports
deployment/CI scripting while incremental authoring supports future Studio.

### 23.2 Create

```text
AllowOverwrite=false or omitted
    existing target -> already-exists client fault
    missing target  -> create

AllowOverwrite=true
    existing target -> replace complete supported target definition
    missing target  -> create
```

### 23.3 Alter

```text
AllowCreate=false or omitted
    missing target  -> not-found client fault
    existing target -> alter according to supported ObjectExpansion

AllowCreate=true
    missing target  -> create
    existing target -> alter
```

Create and Alter may share a replacement/mutation engine, but remain distinct
public XMLA commands. Responses, flags, target requirements, and fault
categories remain command-correct. Phase 3 Alter supports `AllowCreate` and the
`ObjectExpansion` values `ObjectProperties` and `ExpandFull`; unsupported
partial-update combinations are rejected explicitly.

At server scope, Alter supports only membership replacement for the fixed
ASSL `Administrators` Role. The caller must already be a current Server
Administrator. `AllowCreate` cannot create that Role or any other server Role,
permission fields are immutable, and a candidate membership that omits the
persisted `bootstrap=true` member is rejected before mutation.

### 23.4 Delete

Delete resolves the complete SSAS-style Object hierarchy using stable IDs.
Contained children are deleted with their parent major object. References from
outside the deleted subtree are validated first. A delete that would leave an
invalid model is rejected atomically.

### 23.5 Object expansion

Discovery supports `ReferenceOnly`, `ObjectProperties`, `ExpandObject`, and
`ExpandFull`. Alter supports `ObjectProperties` and `ExpandFull`; the parser
rejects other mutation combinations whose semantics Cubitus does not
implement. For discovery, Section 27 defines the returned depth.

Each non-Batch command is one atomic model mutation. `Batch`, session-scoped
temporary ASSL objects, and `Process` are not accepted in Phase 3.

## 24. Validation and Compilation

DDL validation has four layers:

1. **Wire validation:** namespace, command shape, required IDs/parents, flags,
   supported properties, and bounded XML.
2. **Management validation:** stable identity, uniqueness, parentage,
   permissions, lifecycle, fixed-role invariants, and present-reference
   integrity. An incremental model may be non-queryable but cannot contain a
   dangling reference.
3. **Mapping validation:** every DSV, multidimensional object, grant, and
   backing-cube projection maps losslessly to the supported Mondrian subset.
   This rejects arbitrary DSV SQL, dynamic security expressions, unsupported
   `AllowedSet`/`DeniedSet` forms, and permission shapes without an exact
   adapter mapping.
4. **Runtime validation:** when the candidate is queryable, its generated
   Mondrian schema parses and initializes against a validation connection
   context without publishing it. This is local compilation validation, not a
   mandatory live warehouse connection test. A valid non-queryable candidate
   publishes management metadata without a queryable RolapSchema generation.

The compiler is deterministic: the same managed model/version produces
byte-stable generated schema content apart from explicitly excluded volatile
diagnostics. Determinism supports checksums, debugging, and cache identity.
Generated content never includes JDBC passwords or master-key material.

Validation errors identify the public managed object/field, not an internal
backing-cube name or SQL secret.

## 25. Transactional Publication

Publication follows this sequence:

```text
load database at model_version N
    -> apply command to immutable candidate model
    -> validate structurally complete present references
    -> if queryable: compile/validate deterministic Mondrian representation
       else: mark candidate non-queryable without a runtime schema generation
    -> begin PostgreSQL transaction
       -> lock/compare current model_version == N
       -> persist normalized mutation
       -> increment affected definition versions
       -> increment database model_version to N+1
       -> append structured MetadataChange
       -> record generation metadata
    -> commit
    -> atomically publish queryable generation N+1, or non-queryable state,
       in the runtime registry
```

If the optimistic version comparison fails, the command returns a conflict and
does not overwrite concurrent work. The implementation may serialize
same-database mutations in-process for efficiency, but PostgreSQL version
comparison is the correctness boundary.

Phase 3 is single-node for publication correctness. A per-database publication
lock serializes commit and registry advancement in that process. Registry
update is compare-and-advance only: it may move from N to the committed N+1,
never backward or over an unseen committed version. A new connection validates
the registry version against PostgreSQL's authoritative current
`model_version`; during a post-commit gap it rebuilds/waits or fails closed, but
never serves N as current after N+1 committed. Phase 6 extends this invariant to
multi-node notification/coherence.

New connections select the current Database/Catalog Name and resolve the
current committed queryable generation automatically. Existing
connections/sessions keep the model generation they already acquired for
ordinary non-security changes. Clients do not put a model version in connection
strings. A current non-queryable Database remains visible to authorized
management discovery, while query/catalog-data operations receive an explicit
not-queryable client fault rather than a stale generation.

The managed schema identity and `CatalogContent` key include the database ID
and model version (or content checksum with equivalent uniqueness). Therefore
new connections cannot reacquire generation N through `RolapSchemaPool` after
N+1 commits. Eviction is cleanup/acceleration, never the correctness mechanism.

If in-memory registration fails after PostgreSQL commit, managed connections
fail closed or rebuild generation N+1 from authoritative metadata. They must
not silently serve N. Process restart rebuilds the current committed generation
from PostgreSQL. Old generations are retired only after their references are
released. Security changes additionally follow the immediate next-request rule
in Section 19 and are not deferred with an old model generation.

## 26. MetadataChange and Future Cache/Processing Use

Every successful DDL command records enough structured information for later
cache and processing decisions: affected stable objects, old/new versions,
change kinds, source/binding relationships, actor, and correlation identity.

Phase 3 uses versions for correctness. Future Redis query-cache keys include
database/model version, relevant Dimension/MeasureGroup/object versions, MDX,
security version/context, session-relevant context, and other semantic context.
New-version queries cannot address old-version entries. Old entries may remain
until TTL expiry, while proactive delete/unlink may accelerate cleanup.
Correctness never depends on a Studio user manually invalidating a cache.
Presentation-only changes need not invalidate numeric/physical cache entries
unless the cached representation contains the changed presentation metadata.

Future processing classifies caption/format changes as no physical processing,
security changes as no physical MOLAP processing, dimension key/binding changes
as affecting the Dimension and dependent MeasureGroups, MeasureGroup source or
fact binding changes as affecting that MeasureGroup, future Partition changes
as affecting that Partition, and broader structural changes as potentially
requiring a wider rebuild. Phase 12 defines processable
source/storage/dependency contracts; Phase 16 builds the planner and
dependency-aware orchestration. Phase 3 records enough stable references and
change facts but does not calculate or execute those plans.

## 27. Managed Metadata Discovery

For managed catalogs, `DISCOVER_XML_METADATA` is served from PostgreSQL-managed
objects through the ASSL serializer, never by exposing generated Mondrian XML.
Authorization requires any one of:

- Server Administrator;
- database `Administer`; or
- database `ReadDefinition`.

Expansion semantics for the supported model are:

- `ReferenceOnly`: stable object and ancestor identifiers needed to reference
  the target;
- `ObjectProperties`: the target's supported scalar properties without child
  definitions;
- `ExpandObject`: the target plus its directly contained supported objects;
  and
- `ExpandFull`: the complete supported subtree.

Serialization is deterministic, namespace-correct, and omits secrets,
encrypted secret bytes, internal backing cube identities, migration records,
and implementation-only columns. Unsupported requested objects return an
explicit unsupported/not-found client fault as appropriate.

Authorized managed definition discovery serializes the public standard ASSL
security model: Role/Members, DatabasePermission, CubePermission,
DimensionPermission, CubeDimensionPermission, AttributePermission, and the
DimensionAttribute metadata required to identify attribute-level targets. It
does not expose generated Mondrian grant containers or a proprietary Cubitus
security vocabulary. Server-scoped discovery exposes the fixed
`Administrators` Role without making its permissions mutable.

Managed projections of Cube, MeasureGroup, and Measure discovery must expose
the public ASSL model. Internal backing cubes are suppressed from
`MDSCHEMA_CUBES` and corresponding measure/measure-group discovery. Existing
query/member discovery remains backed by the compiled Mondrian generation and
Phase 2 authorization.

Legacy external compatibility mode may retain inherited raw-catalog behavior;
it is never presented as managed ASSL metadata and remains read-only.

## 28. Runtime and Cache Lifecycle

A managed runtime registry resolves `(database_id, model_version)` to validated
compiled catalog content and controls generation reference lifetimes. The
current pointer is versioned and updated only after authoritative commit.

Required behavior:

- new connection -> current committed generation;
- existing connection/session -> pinned acquired generation;
- deleted/renamed model -> unavailable under the old public identity for new
  connections while existing references may finish;
- schema-pool key -> version-sensitive;
- explicit eviction -> optional acceleration;
- restart -> rebuild current generation from PostgreSQL; and
- publication failure -> fail closed/rebuild current, never serve stale state.

Ordinary model changes may leave existing sessions on their pinned model
generation. A security-version mismatch is different: the next authenticated
request re-resolves current authorization or invalidates the session, so
revoked access never survives via an old generation.

Phase 6, renamed **Metadata Runtime & Cache Management**, completes compiled
model caching, selective reload/eviction, warm-up, diagnostics/metrics,
multi-node coherence, change notification, dependency graphs, SecretStore SPI,
optional OpenBao, and credential rotation. PostgreSQL persistence and minimum
single-node publication correctness remain Phase 3 responsibilities.
Phase 3 may require a fresh native schema when static member restrictions are
resolved, with corresponding request-time cost. Performance measurement,
safe caching and selective refresh optimizations belong to Phase 6; they must
preserve missing-denial safety and next-request security revocation.
Phase 6 must define cached compiled-schema and native-member lifetimes,
selective invalidation and reload, and independently refreshed authorization
with explicit model/security versions and multi-node coherence. A cached member
or schema must never turn an unresolved denial into an allow after warehouse
changes. Phase 8 distributed query-cache keys and invalidation must carry the
relevant versions and authorization context so cached results cannot outlive
revocation or expose data outside the current role union.

## 29. External Catalog Compatibility Mode

Managed mode and external catalog compatibility mode are separate source
authorities:

```text
managed mode:                    PostgreSQL -> compiler -> CatalogContent
external catalog compatibility: datasources.xml -> external file/URL schema
```

No command mutates external files or URLs. No managed command targets an
external compatibility catalog. No automatic fallback changes authority after
a managed startup or publication failure. Phase 0.5 and inherited-Mondrian
regression fixtures continue through external catalog compatibility mode.

The operator documentation must make mode selection, degraded behavior, and
data migration boundaries explicit. Mixed administration is not a Phase 3
feature.

## 30. Security and Audit Invariants

- Every DDL and managed-definition discovery request requires Phase 2 bearer
  authentication.
- Operational authorization uses the current `(issuer, sub)` and never SOAP
  credentials, a token role/group claim, or XMLA SessionId.
- Server/database permissions fail closed.
- Query authorization remains Mondrian Role/Grant authorization.
- The fixed ASSL `Administrators` Role permits membership changes only; other
  server Roles cannot be created, and its permissions cannot be altered.
- The persisted `bootstrap=true` administrator member is immutable through
  Cubitus management.
- Standard ASSL permission objects compile only through the documented
  lossless subset; dynamic MDX security and managed `HIDDEN` rollup are never
  accepted implicitly.
- Mutation and discovery faults do not reveal JDBC credentials, encrypted
  secret fields, keys, internal SQL, or backing-cube identifiers.
- MetadataChange records the authenticated actor and target without bearer
  tokens or secrets.
- DDL requests are bounded and XML parsing is hardened.
- A connection test cannot publish a model or grant authorization.

## 31. Error and Fault Model

The server returns stable client fault categories for:

- malformed XMLA/ASSL;
- unsupported command or object type;
- unsupported ASSL feature or permission mapping;
- missing/invalid Object or ParentObject identifiers;
- object already exists / object not found;
- dependency violation;
- unsupported DSV/runtime mapping;
- optimistic model-version conflict;
- permission denied; and
- structurally invalid metadata or a non-compilable queryable model.

Infrastructure failures, database unavailability, migration failure, secret
decryption failure, and unexpected compiler/runtime failures remain server-side
failures. Logs carry a correlation ID and safe object IDs, but no secrets.

Fault mapping must preserve existing Phase 2 `401`/`403` contracts and standard
SOAP/XMLA fault structure. Unsupported behavior is never reported as success.

## 32. Verification Strategy

Implementation is test-driven at these layers:

### 32.1 Parser and protocol tests

- namespace-qualified Create/Alter/Delete;
- accepted namespace variants and canonical serializer output;
- AllowOverwrite/AllowCreate/ObjectExpansion behavior;
- unsupported objects/commands;
- malformed, XXE, oversized, and ambiguous inputs;
- inherited Statement/Cancel/session behavior unchanged; and
- standard XMLA faults.

### 32.2 Migration and repository tests

- clean migration;
- ordered upgrade;
- checksum mismatch;
- advisory-lock/concurrent startup;
- rollback on migration failure;
- referential/uniqueness constraints;
- optimistic DDL conflict; and
- metadata/change/version atomicity.

### 32.3 Secret tests

- AES-GCM round trip;
- unique nonce and AAD binding;
- tamper/wrong-key/wrong-key-version failure;
- no plaintext persistence/log/fault/ASSL output; and
- optional, explicitly invoked connection testing without DDL coupling.

### 32.4 Compiler tests

- every supported ASSL-to-Mondrian mapping;
- one Database/catalog/schema invariant;
- Cube -> VirtualCube and MeasureGroup -> backing Cube;
- multiple MeasureGroups;
- DSV supported subset and rejection boundaries;
- physical database views accepted as relations while arbitrary Named Queries
  and free-form Named Calculations are rejected;
- stable grant targets across rename;
- DimensionAttribute-to-Level/hierarchy mapping;
- standard Cube/Dimension/CubeDimension/Attribute permission projection;
- static `AllowedSet`/`DeniedSet` acceptance and dynamic-expression rejection;
- `VisualTotals=false` to `FULL` and `VisualTotals=true` to `PARTIAL`, with
  managed `HIDDEN` rejected;
- hidden/non-addressable backing cubes;
- incremental structurally valid/non-queryable states;
- atomic full-subtree Database creation;
- exactly one executable DataSource for a queryable model; and
- deterministic, parseable generated content without secrets.

### 32.5 Security/bootstrap tests

- first bootstrap and retry after partial failure;
- existing bootstrap record prevents regrant;
- bootstrap cannot be demoted/deleted;
- the fixed `Administrators` Role accepts membership-only Alter by a current
  Server Administrator;
- creating another server Role, deleting `Administrators`, changing its
  permissions, or removing the bootstrap member is rejected;
- Server Administrator/Administer/ReadDefinition matrix;
- reserved Process permission has no executable action;
- issuer-qualified exact role membership;
- security-version re-resolution/invalidation on the next request; and
- Phase 2 bearer/session/SOAP rules remain enforced.

### 32.6 Publication tests

- new connections see N+1;
- existing sessions remain on N;
- security revocation affects the next authenticated request despite model
  generation pinning;
- schema-pool identity never returns N to a new N+1 connection;
- concurrent DDL conflict;
- post-commit registry failure fails closed/rebuilds N+1;
- restart rebuild; and
- safe retirement of old generations.

### 32.7 Container acceptance

- metadata PostgreSQL internal-only, healthy, persistent, and resource-bounded;
- migrations on clean and existing volumes;
- managed Create/Alter/Delete and discovery end to end;
- standard ASSL managed-security round trips without proprietary security XML;
- static member restriction and visual-totals mappings, plus explicit dynamic
  security rejection;
- membership-only administration of the fixed `Administrators` Role with
  bootstrap-member protection;
- rejection of arbitrary DSV Named Queries and free-form Named Calculations;
- encrypted DataSource plus explicitly invoked connection test;
- Cube/MeasureGroup query path through generated Mondrian content;
- role/grant and operational permission enforcement;
- restart persistence and generation behavior;
- no secret leakage;
- checked teardown of disposable test projects; and
- Phase 0.5, Phase 1, and Phase 2 regression suites.

Host Maven isolation and clean container-build conventions remain mandatory.
Acceptance must never stop or reconfigure unrelated products.

## 33. Expected Implementation Boundaries

Likely new `server` packages include:

- `org.cubitus.server.metadata` for records, repository, and migrations;
- `org.cubitus.server.metadata.jdbc` for PostgreSQL persistence;
- `org.cubitus.server.metadata.crypto` for credential protection;
- `org.cubitus.server.model` or a similarly narrow package for the supported
  managed model and compiler;
- `org.cubitus.server.ddl` for command DTOs, parser, validation, and service;
- `org.cubitus.server.authorization` for operational permissions/bootstrap;
  and
- `org.cubitus.server.xmla` for managed dispatch/discovery integration.

Exact package names are implementation choices. The boundaries—not a package
count—matter: protocol parsing, authorization, transaction service,
persistence, cryptography, compilation, publication, and serialization must be
independently testable.

Expected modified surfaces include `GuardedMondrianXmlaServlet`, secured XMLA
integration, `server/pom.xml` only if test/runtime needs prove it, Compose and
operator documentation, and focused verification scripts. A new Maven module
is not expected. Changes to Mondrian core require separate evidence and
approval; the approved design relies on existing `CatalogContent`, schema pool,
VirtualCube, regular Cube, relation, role, and grant capabilities.

## 34. Files and Behaviors Expected to Remain Unchanged

The implementation should not need to change:

- MDX parser/evaluator behavior;
- ROLAP SQL generation semantics;
- Mondrian Role/Grant semantics;
- XMLA bearer authentication and session authentication rules;
- `/health` liveness semantics;
- Phase 0.5 deterministic warehouse/catalog fixtures;
- Phase 1 localhost/project-isolation rules;
- Keycloak token-role/group non-authority;
- `.vscode/**` or `docs/architecture/**`; or
- `master`.

The default Compose service list and Phase 1 static verifier will require an
intentional Phase 3 update because metadata PostgreSQL becomes part of normal
managed runtime. That is a product-topology evolution, not permission to add
Keycloak or other later-phase services to the default stack.

## 35. GitHub Issue Mapping and Dependency Order

The current direct Phase 3 child issues map as follows:

| Issue | Deliverable | Design responsibility | Dependencies |
|---|---|---|---|
| #42 `Phase 3: establish PostgreSQL metadata foundation` | migrations, schema, repository, transactions, versions/change records, metadata Compose service | Sections 14-17, 25-26 | first |
| #43 `Phase 3: bootstrap Cubitus Server Administrator` | Keycloak provisioning, durable `(issuer, sub)`, immutable bootstrap admin | Sections 19-20 | #42; may proceed alongside #44/#45/#46 after repository contracts stabilize |
| #44 `Phase 3: add server and database administration permissions` | Server Administrator, Administer, ReadDefinition, reserved Process | Sections 19, 21, 30 | #42; needed by mutation/discovery integration |
| #45 `Phase 3: add SSAS-compatible XMLA Create Alter Delete` | parser, immutable DTOs, dispatch, protocol/fault semantics | Sections 6, 22-24, 31 | parser work can start after contracts; integration needs #44 and DDL service |
| #46 `Phase 3: add managed JDBC DataSource metadata and encrypted secrets` | DataSource records, AES-GCM, external key, connection test | Sections 11-12, 18 | #42; can proceed alongside #43-#45 |
| #47 `Phase 3: add DataSourceView metadata and Mondrian relational mapping` | DSV records and restricted relation compiler | Section 13 | #42 and #46 |
| #48 `Phase 3: add Mondrian-compatible multidimensional ASSL mapping` | Database/Cube/MeasureGroup/dimension/measure compiler | Sections 7-10, 24 | #42, #46, #47 |
| #49 `Phase 3: add role membership grant and permission DDL` | roles, exact members, grants, stable targets, compiler projection | Sections 19, 21 | #42, #44, #45, #48 |
| #50 `Phase 3: add transactional publication and schema invalidation` | N/N+1 publication, runtime generations, schema-pool correctness | Sections 17, 25-28 | #42 and #48; includes security projection from #49 |
| #51 `Phase 3: add SSAS-compatible metadata discovery` | managed ASSL serialization and public discovery projection | Sections 6, 10, 27 | #44, #48, #49; publication contract from #50 |
| #52 `Phase 3: verify end-to-end XMLA DDL administration` | managed Compose acceptance and all regressions | Section 32 | all prior deliverables |

Recommended dependency graph:

```text
#42 metadata foundation
    +-> #43 bootstrap administrator -----+
    +-> #44 operational permissions -----+
    +-> #45 XMLA parser/DTO --------------+-> integration chain
    +-> #46 DataSource/secrets -> #47 DSV -> #48 multidimensional mapping
                                                -> #49 role/grant DDL
                                                -> #50 publication/versioning
                                                -> #51 metadata discovery
                                                -> #52 end-to-end acceptance
```

After #42 defines stable repository/transaction contracts, #43, #44, #45, and
#46 contain substantial parallelizable work. #47 depends on DataSource
bindings; #48 depends on the DSV relation model; #49 depends on stable public
objects and operational authorization; #50 integrates compiled/security state;
#51 serializes the resulting public model; #52 is the final integration gate.

## 36. Delivery and Documentation

Operator documentation must distinguish:

- normal managed mode and its required metadata PostgreSQL;
- optional Keycloak/security profile and durable identity storage;
- external catalog compatibility mode;
- internal versus Windows-facing ports;
- master-key and credential delivery;
- migration/upgrade behavior;
- database/model/definition versions;
- publication/session-generation semantics; and
- backup responsibility for durable metadata and Keycloak databases.

Documentation must not imply that the metadata PostgreSQL is a ROLAP warehouse,
that multiple DataSources provide query-time federation, or that Phase 3
supports processing/MOLAP.

## 37. Acceptance Criteria

Phase 3 is complete only when:

1. PostgreSQL migrations are deterministic, locked, checked, and upgrade-safe.
2. Managed metadata survives restart and remains authoritative.
3. Create/Alter/Delete work through standard XMLA/ASSL for every supported
   object and fail explicitly for unsupported objects.
4. Stable IDs survive rename while generated Mondrian references change
   correctly.
5. Managed DataSource credentials are AES-GCM encrypted and never leak.
6. A managed Database may be structurally valid but non-queryable during
   incremental authoring; a queryable generation uses exactly one executable
   ROLAP DataSource.
7. DSV validation enforces the physical-table/view relational subset and
   rejects arbitrary Named Queries and free-form Named Calculations.
8. Public Cube/MeasureGroup/Measure discovery matches the ASSL model while
   backing cubes remain internal.
9. The generated VirtualCube executes through its backing regular Cubes.
10. Standard ASSL permissions map losslessly to the supported Mondrian grants,
    static member restrictions, and visual-total rollups; unsupported dynamic
    security fails explicitly.
11. Role/query grants and operational permissions remain distinct and correct.
12. Bootstrap Server Administrator is idempotent, durable, non-demotable, and
    protected during membership-only Alter of the fixed `Administrators` Role.
13. DDL commits metadata, versions, and MetadataChange atomically.
14. New connections see the new generation; existing sessions remain pinned;
    stale pool reuse is impossible.
15. Security changes take effect by the next authenticated request through
    `security_version` re-resolution or session invalidation.
16. `DISCOVER_XML_METADATA` returns authorized, canonical ASSL without secrets
    or generated Mondrian XML.
17. Managed startup and Compose topology meet internal-network, persistence,
    health, resource, isolation, and cleanup rules.
18. Phase 0.5 through Phase 2 regressions pass without weakening their
    assertions.

## 38. Review Checklist

Before implementation planning, review must confirm:

- the supported wire vocabulary is standard XMLA/ASSL, not proprietary;
- unsupported SSAS objects are rejected/deferred explicitly;
- standard ASSL security objects map losslessly to the approved Mondrian and
  Cubitus permission subset, with no proprietary security XML;
- the fixed `Administrators` Role and immutable bootstrap member cannot be
  deleted, demoted, or have permissions altered;
- arbitrary DSV Named Queries/free-form Named Calculations and dynamic MDX
  security remain deferred rather than being accepted heuristically;
- no new Mondrian runtime concept is introduced;
- Cube/MeasureGroup mapping keeps backing cubes internal;
- PostgreSQL transactions, optimistic versions, and publication order cannot
  produce a partially visible model;
- bootstrap and operational authorization fail closed;
- no plaintext secret crosses a persistence, discovery, fault, or log boundary;
- schema-pool identity is version-sensitive;
- future cache and processing phases receive structured version/change facts
  without Phase 3 implementing their behavior;
- migrations are upgrade-safe and distinct from model versions;
- normal managed, optional security, and external catalog compatibility modes
  are clear;
  and
- the issue dependency order matches the actual data/control dependencies.

## 39. Authoritative Boundaries for Later Phases

- Phase 6 completes metadata runtime/cache management and secret lifecycle;
- Phase 7 broadens single-source JDBC support, not federation;
- Phase 8 adds distributed query cache using versioned keys;
- Phase 12 defines provider/source processing contracts;
- Phases 13-15 implement provider ingestion/storage/indexing;
- Phase 16 implements processing orchestration and impact planning; and
- Phase 18 owns any future direct external/hybrid identity-provider model.

These future boundaries do not weaken Phase 3 correctness. Managed persistence,
secure credentials, transactionality, current-generation publication, and
operational authorization are complete Phase 3 responsibilities.

## 40. Final Architecture Decisions and Planning Status

The former builder questions are resolved as follows:

1. Database authoring supports both structurally valid incremental states and
   atomic full-subtree Create Database deployment. Queryability is distinct
   from management validity.
2. DataSource live connection testing is an optional internal service seam,
   never an implicit DDL prerequisite or proprietary XMLA command.
3. Public ASSL Cubes compile to VirtualCubes; MeasureGroups compile to internal
   regular backing Cubes. Managed discovery exposes only the public model.
4. Direct external MDX access to backing Cubes is rejected at the managed
   query/XMLA boundary. A narrow Mondrian non-addressability change is allowed
   only if tests prove the server boundary insufficient.
5. Phase 3/7 ROLAP uses one executable DataSource per queryable Database;
   future multi-source behavior is processing into MOLAP/provider storage, not
   JDBC federation.
6. Durable identity remains `(issuer, sub)` with LDAP/AD federation owned by
   Keycloak and broader providers deferred to Phase 18.
7. Ordered metadata-schema migrations are permanent upgrade infrastructure and
   are distinct from model/object versions and future audit history.
8. PostgreSQL managed mode is authoritative. External catalog compatibility
   mode is separate, read-only from Phase 3 DDL, and primarily retained for
   inherited/regression coverage.
9. Managed mode compiles PostgreSQL metadata to in-memory `CatalogContent`; no
   physical schema file or Mondrian-to-PostgreSQL coupling is introduced.
10. Database/Catalog Name selects the current generation automatically. A
    per-database single-node publication lock, PostgreSQL version check, and
    compare-and-advance registry prevent stale or backward publication.
11. Model and major-object versions plus structured MetadataChange records
    provide future cache and processing-impact identity without implementing a
    Phase 3 planner.
12. Redis correctness later uses relevant model/object/security/session
    versions; automatic invalidation/versioning never depends on a manual
    Studio action.
13. `DataSourceConnectionTester` remains testable and reusable by acceptance,
    REST, and Studio while live testing stays opt-in.
14. Database `security_version` makes membership/grant revocation effective no
    later than the next bearer-authenticated request through re-resolution or
    session invalidation.
15. First bootstrap requires configured Keycloak; no alternate unauthenticated
    trust path exists. Standard ASSL Role/Members and DatabasePermission shapes
    carry the supported security metadata.
16. Managed security uses standard ASSL Role/Members and permission objects.
    DatabasePermission maps operational flags; CubePermission,
    DimensionPermission/CubeDimensionPermission, and the losslessly supported
    AttributePermission subset compile to existing Mondrian grants through the
    DimensionAttribute adapter. Static member sets are supported, dynamic MDX
    security is rejected, and VisualTotals maps `false` to `FULL` and `true` to
    `PARTIAL`; managed `HIDDEN` is not exposed.
17. Server administration uses the fixed standard ASSL Role
    `Administrators`. Only membership is mutable by a current Server
    Administrator through XMLA Alter. Other server Roles cannot be created,
    the fixed Role cannot be deleted or have its permissions changed, and the
    persisted bootstrap member cannot be removed or demoted. REST/Studio must
    reuse the same service.
18. Phase 3 DSVs support physical tables/views and restricted relational
    bindings, not arbitrary Named Queries or free-form Named Calculations.
    Complex transformations use database views. Reconsideration belongs to
    Phase 7 with explicit dialect, safe-expression, read-only, and
    least-privilege policies; JDBC `setReadOnly` alone is insufficient.

**Status:** All material architecture decisions required before implementation
planning are resolved. The completed design has no remaining architecture
question. The fresh builder review found nothing important left, so the design
is ready for user review and the later implementation-planning phase.

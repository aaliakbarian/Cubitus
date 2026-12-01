# Phase 3 XMLA DDL and Metadata Foundation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the approved SSAS-compatible XMLA/ASSL management subset, authoritative PostgreSQL metadata, secure managed DataSources, operational administration, versioned Mondrian publication, and managed metadata discovery without adding new Mondrian runtime concepts.

**Architecture:** The `server` module owns a normalized PostgreSQL repository, ordered SQL migration runner, immutable managed-model records, ASSL parser/serializer, model compiler, operational authorization, and a version-aware runtime registry. Managed definitions compile into deterministic in-memory Mondrian `CatalogContent`; the existing Mondrian parser, query engine, Role/Grant enforcement, and XMLA session/authentication behavior remain intact. External `datasources.xml` catalogs remain a separate read-only compatibility mode.

**Tech Stack:** Java 17, Jakarta Servlet 6, JDBC/pgJDBC 42.7.14, PostgreSQL `17.11-alpine3.24`, Java AES-GCM, JUnit 4.13.2, Mockito 5.10.0, inherited Mondrian XMLA/olap4j, Maven, Tomcat 10.1.59, Docker Compose, Keycloak 26.8.2, Bash, and Python 3 standard library.

**Spec:** `docs/superpowers/specs/2026-11-23-phase-3-xmla-ddl-metadata-foundation-design.md`

**GitHub child issues (resolved read-only on 2026-11-23):**

1. `#42 Phase 3: establish PostgreSQL metadata foundation`
2. `#43 Phase 3: bootstrap Cubitus Server Administrator`
3. `#44 Phase 3: add server and database administration permissions`
4. `#45 Phase 3: add SSAS-compatible XMLA Create Alter Delete`
5. `#46 Phase 3: add managed JDBC DataSource metadata and encrypted secrets`
6. `#47 Phase 3: add DataSourceView metadata and Mondrian relational mapping`
7. `#48 Phase 3: add Mondrian-compatible multidimensional ASSL mapping`
8. `#49 Phase 3: add role membership grant and permission DDL`
9. `#50 Phase 3: add transactional publication and schema invalidation`
10. `#51 Phase 3: add SSAS-compatible metadata discovery`
11. `#52 Phase 3: verify end-to-end XMLA DDL administration`

## Global Constraints

- Keep the active reactor exactly `mondrian` plus `server`; Phase 3 implementation stays in `server` unless concrete evidence requires escalation.
- Do not modify Mondrian MDX parsing/evaluation, ROLAP SQL generation, or Role/Grant semantics. A narrow Mondrian backing-cube non-addressability change requires a red test proving every server-layer seam insufficient and explicit review before implementation.
- Use standard XMLA `Execute` with the approved ASSL `Create`, `Alter`, and `Delete` subset. Do not add proprietary Cubitus DDL XML, `Batch`, `Process` execution, MiningModel, MiningStructure, Assembly, Partition, or AggregationDesign.
- PostgreSQL is authoritative for managed mode. Do not add a file metadata store, physical generated schema file, Flyway, Liquibase, or direct PostgreSQL awareness to Mondrian.
- Keep metadata DB schema versions, `Database.model_version`, major-object `definition_version`, and `Database.security_version` distinct.
- A managed Database may be structurally valid but non-queryable. A queryable Phase 3 model has exactly one executable ROLAP DataSource; never implement cross-source JDBC federation.
- Compile public ASSL Cube to Mondrian VirtualCube and MeasureGroup to private regular backing Cube. Backing Cubes are not public discovery or external MDX targets.
- DSV support is limited to physical tables/views, aliases, logical single-column keys, single-key inner joins, and restricted Level/Measure bindings. Reject arbitrary Named Queries, free-form Named Calculations, composite/general joins, and cross-source relations.
- Store JDBC credentials only as AES-GCM ciphertext with unique 96-bit nonce, versioned format/key, and DataSource-bound AAD. Master keys and all runtime database/bootstrap passwords come from Docker secrets or read-only mounted secret files and never enter Git, JVM arguments, ASSL output, generated schemas, logs, or faults.
- Phase 2 bearer authentication remains authoritative on every `/xmla` request. XMLA SessionId never authenticates. Operational permission checks use exact `(issuer, sub)` and remain outside `mondrian.olap.Role`.
- The fixed server ASSL Role is `Administrators`; only membership is mutable. The persisted `bootstrap=true` member cannot be removed or demoted.
- Standard ASSL security mapping is limited to the lossless subset: DatabasePermission operational flags, CubePermission/DimensionPermission/CubeDimensionPermission read grants, static AttributePermission member restrictions, and VisualTotals `false -> FULL`, `true -> PARTIAL`. Reject dynamic MDX security and managed `HIDDEN` rollup.
- Security changes take effect no later than the next bearer-authenticated request through `security_version` re-resolution or session invalidation.
- Default managed Compose topology is Cubitus plus internal metadata PostgreSQL. PostgreSQL has no host port, uses exact image `postgres:17.11-alpine3.24`, a project-scoped durable volume, `pg_isready`, and `mem_limit: 512m`. Cubitus and Keycloak remain localhost-only; `/health` remains process liveness.
- Preserve external catalog compatibility mode and every Phase 0.5–2 regression contract. Never stop, restart, pause, or reconfigure unrelated containers.
- Do not install PostgreSQL, Keycloak, or project infrastructure on WSL. Add no new host-tool prerequisite beyond current Bash, Docker/Compose, curl, Python 3, JDK, Maven, and standard utilities.
- Host Maven commands must not read, stat, or use `~/.m2/settings.xml`, `~/.m2/settings-cubitus-bootstrap.xml`, or `~/.m2/repository-cubitus-bootstrap`. Before the first Maven step create disposable state:

  ```bash
  PHASE3_MAVEN_HOME="$(mktemp -d /tmp/cubitus-phase3-maven-home.XXXXXXXX)"
  PHASE3_MAVEN_REPO="$(mktemp -d /tmp/cubitus-phase3-maven-repo.XXXXXXXX)"
  phase3_mvn() {
    env -u MAVEN_ARGS \
      MAVEN_OPTS="-Duser.home=$PHASE3_MAVEN_HOME" \
      mvn -Dmaven.repo.local="$PHASE3_MAVEN_REPO" "$@"
  }
  ```

- Use `superpowers:systematic-debugging` for unexpected Java, Maven, JDBC, migration, XMLA, ASSL, encryption, Keycloak, Docker, or Compose failures. Do not weaken assertions to get green.
- Each task ends with requirements, security, code-quality, and verification review before its focused commit. Stop for architectural approval if implementation evidence requires a new module, a Mondrian-core change beyond the approved backing-cube contingency, or broader ASSL/runtime scope.

## Review Focus

1. **Two same-database mutations race or publication completes out of order:** Task 9 tests PostgreSQL row locking, optimistic version comparison, compare-and-advance publication, and lazy rebuild so a new connection never falls back from N+1 to N.
2. **A credential, key, token, internal backing name, or generated Mondrian XML leaks through faults/discovery/logs:** Tasks 5, 7, 8, 10, and 11 assert redaction and public-model-only output at every boundary.
3. **A partially authored Database is mistaken for a queryable model:** Tasks 1, 7, 9, and 11 prove structural validity is independent from queryability and that data requests fail with an explicit not-queryable client fault rather than stale schema reuse.
4. **A security revocation is hidden by an old XMLA SessionId or model generation:** Tasks 3, 8, 9, and 11 increment and compare `security_version`, re-resolve on the next request, and return `403` or invalidate the session.
5. **A backing MeasureGroup Cube becomes discoverable or directly queryable:** Tasks 7, 8, 10, and 11 prove public VirtualCube-only discovery/MDX and require escalation before any narrow Mondrian change.

## Dependency Graph

```text
#42 metadata foundation
    +-> #43 bootstrap administrator --------+
    +-> #44 operational permissions --------+
    +-> #45 XMLA parser/DTO -----------------+-> command integration
    +-> #46 DataSource/secrets -> #47 DSV -> #48 ASSL/Mondrian model
                                                 -> #49 role/grant DDL
                                                 -> #50 publication/runtime
                                                 -> #51 discovery
                                                 -> #52 end-to-end acceptance
```

After Task 1 stabilizes migration, transaction, identity, and repository contracts, Tasks 2–5 are parallel-safe. Task 6 requires Task 5's source binding. Task 7 requires Tasks 5–6. Task 8 requires Tasks 3–4 and Task 7's stable targets. Task 9 integrates Tasks 1 and 7–8. Task 10 requires the public model, permissions, and publication contracts. Task 11 is the final integration and regression gate.

## File Map

### Task 1 / #42 — metadata and migration foundation

- Create `server/src/main/java/org/cubitus/server/metadata/{MetadataMode,MetadataConfiguration,ManagedDatabase,MetadataChange,MetadataChangeKind,MetadataReference}.java`.
- Create `server/src/main/java/org/cubitus/server/metadata/jdbc/{DriverManagerDataSource,MetadataMigration,MetadataMigrationSource,MetadataMigrationRunner,MetadataTransactionManager,JdbcManagedDatabaseRepository}.java`.
- Create `server/src/main/resources/org/cubitus/server/metadata/migrations/V001__metadata_foundation.sql`.
- Create focused tests under `server/src/test/java/org/cubitus/server/metadata/` and `.../metadata/jdbc/` plus rollback/checksum fixtures under `server/src/test/resources/org/cubitus/server/metadata/migrations/`.
- Modify `compose.yaml` and `server/src/test/scripts/verify-compose-config.sh`.

### Task 2 / #43 — durable bootstrap administrator

- Create `server/src/main/java/org/cubitus/server/authorization/{PrincipalIdentity,ServerAdministrator,BootstrapConfiguration,KeycloakAdminClient,HttpKeycloakAdminClient,ServerAdministratorRepository,BootstrapAdministratorService}.java`.
- Create `server/src/main/java/org/cubitus/server/authorization/jdbc/JdbcServerAdministratorRepository.java` and migration `V002__server_administrators.sql`.
- Create focused authorization/bootstrap tests.
- Modify `compose.yaml`, `verify-compose-config.sh`, and the Keycloak development configuration only as required for durable profile storage and mounted secrets.

### Task 3 / #44 — operational permissions

- Create `server/src/main/java/org/cubitus/server/authorization/{OperationalPermission,OperationalPermissionRepository,OperationalAuthorizationService,ServerAdministrationService}.java`.
- Create `server/src/main/java/org/cubitus/server/authorization/jdbc/JdbcOperationalPermissionRepository.java` and migration `V003__operational_permissions.sql`.
- Create focused authorization/service tests.

### Task 4 / #45 — ASSL commands and XMLA dispatch

- Create `server/src/main/java/org/cubitus/server/ddl/{AsslCommand,AsslCommandParser,AsslElement,AsslObjectPath,AsslObjectType,AsslParseException,AsslCommandDispatcher,AsslXmlaResponseWriter}.java`.
- Create parser/dispatcher tests and XML fixtures under `server/src/test/resources/ddl/`.
- Modify `server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java` and its test.

### Task 5 / #46 — DataSources and encrypted credentials

- Create `server/src/main/java/org/cubitus/server/metadata/source/{ManagedDataSource,DataSourceCredential,DataSourceRepository,DataSourceDefinitionMapper,DataSourceConnectionTester,ConnectionTestResult}.java`.
- Create `server/src/main/java/org/cubitus/server/metadata/crypto/{CredentialCipher,EncryptedCredential,MasterKeyProvider,FileMasterKeyProvider,AesGcmCredentialCipher}.java`.
- Create JDBC repository implementation, migration `V004__managed_datasources.sql`, and focused tests.

### Task 6 / #47 — DSV and relation compiler

- Create `server/src/main/java/org/cubitus/server/model/relational/{ManagedDataSourceView,ManagedRelation,PhysicalTable,PhysicalView,LogicalPrimaryKey,InnerRelationship,ColumnBinding,DataSourceViewRepository,DataSourceViewDefinitionMapper,DataSourceViewValidator,MondrianRelationCompiler}.java`.
- Create JDBC repository implementation, migration `V005__datasource_views.sql`, and focused tests.

### Task 7 / #48 — multidimensional managed model and compiler

- Create `server/src/main/java/org/cubitus/server/model/{ManagedModel,ManagedCube,ManagedMeasureGroup,ManagedMeasure,ManagedDimension,ManagedDimensionAttribute,ManagedHierarchy,ManagedLevel,ManagedDimensionUsage,ManagedModelRepository,CompiledModel,MondrianModelCompiler,ManagedCubeAccessPolicy}.java`.
- Create JDBC repository implementation, migration `V006__multidimensional_model.sql`, and compiler/access-policy tests.

### Task 8 / #49 — roles, permissions, and grant compilation

- Create `server/src/main/java/org/cubitus/server/model/security/{ManagedRole,ManagedRoleMember,ManagedDatabasePermission,ManagedCubePermission,ManagedDimensionPermission,ManagedAttributePermission,ManagedSecurityRepository,AsslSecurityMapper,StaticMemberSetParser,MondrianSecurityCompiler}.java`.
- Create JDBC repository implementation, migration `V007__managed_security.sql`, and focused security-compiler tests.
- Modify the managed compiler and authorization integration produced by Tasks 3 and 7.

### Task 9 / #50 — transactional publication and managed runtime

- Create `server/src/main/java/org/cubitus/server/metadata/{MetadataMutationService,MutationRequest,MutationResult,ModelValidator}.java`.
- Create `server/src/main/java/org/cubitus/server/runtime/{ManagedGeneration,ManagedSchemaRegistry,ManagedConnectionFactory,ManagedRuntime}.java`.
- Create focused transaction/publication/runtime tests.
- Modify `GuardedMondrianXmlaServlet.java`, `SecuredConnectionFactory.java`, and their tests for managed/external mode selection and current-generation resolution.

### Task 10 / #51 — managed ASSL discovery

- Create `server/src/main/java/org/cubitus/server/xmla/{AsslMetadataSerializer,ManagedDiscoveryRequest,ManagedDiscoveryService,ManagedDiscoveryXmlaWriter}.java` and focused tests.
- Modify `SecuredXmlaHandler.java`, `XmlaRequestAuthorization.java`, and their tests to intercept authorized managed discovery while preserving external behavior.

### Task 11 / #52 — end-to-end acceptance and documentation

- Create `compose.managed-acceptance.yaml`.
- Create deterministic fixtures under `server/src/test/resources/managed/`.
- Create `server/src/test/scripts/{verify-managed-ddl.sh,verify-managed-ddl-response.py}`.
- Modify compatibility/regression scripts only where managed-default topology requires explicit external mode.
- Modify `docs/docker-xmla-server.md` and `README.md`.

---

### Task 1: Establish PostgreSQL Metadata Foundation (#42)

**Files:**

- Create the Task 1 files listed in the File Map.
- Modify: `compose.yaml`
- Modify: `server/src/test/scripts/verify-compose-config.sh`

**Interfaces:**

- Produces `MetadataConfiguration.runtime()` with JVM-property-over-environment resolution for `CUBITUS_METADATA_MODE`, JDBC URL/user, and password-file path; mode is exactly `MANAGED` or `EXTERNAL`.
- Produces `MetadataMigrationRunner.migrate(DataSource)` and immutable `MetadataMigration(version, description, checksum, resourceName)` loaded from ordered classpath resources.
- Produces `MetadataTransactionManager.read(SqlWork<T>)` and `write(SqlWork<T>)`; `write` commits once on success and rolls back on every checked/runtime failure.
- Produces `JdbcManagedDatabaseRepository` methods `create`, `findById`, `findByAsslId`, `findByName`, `lockById`, and `updateVersions`, all accepting the transaction's JDBC `Connection`.
- Produces stable records `ManagedDatabase`, `MetadataChange`, `MetadataReference`, and enum `MetadataChangeKind` for later tasks.

**Acceptance criteria:**

- V001 creates `cubitus_schema_history`, `cubitus_database`, `cubitus_published_generation`, `cubitus_metadata_change`, and `cubitus_metadata_change_reference` with UUID identities, uniqueness, nonnegative monotonic versions, referential integrity, and no credential columns.
- Migrations are ordered, checksummed, transaction-scoped, and protected by a PostgreSQL advisory lock; an applied checksum mismatch fails before application code starts.
- Managed Database ID is immutable; ASSL ID is stable; Name is mutable and unique; `model_version` and `security_version` begin at zero.
- Default Compose resolves to exactly `cubitus` plus `metadata-postgres`; PostgreSQL is internal-only, exact-tagged, healthy, resource-bounded, project-scoped, and durable. No global name or host port appears.

- [ ] **Step 1: Write red migration, transaction, repository, configuration, and static Compose tests**

Create named tests for ordered migration discovery, duplicate/gapped versions, checksum mismatch, successful commit, rollback, Database identity/name uniqueness, version monotonicity, property precedence, invalid mode/configuration, and absence of secrets from record `toString()` values. Update the static Compose verifier first to expect `cubitus` and `metadata-postgres`, exact image `postgres:17.11-alpine3.24`, `pg_isready`, `mem_limit` 512 MiB, no published PostgreSQL ports, one project-scoped named volume, a read-only password secret, and Cubitus `condition: service_healthy`.

- [ ] **Step 2: Run focused checks and prove red**

```bash
phase3_mvn -pl server -am \
  -Dtest=MetadataConfigurationTest,MetadataMigrationSourceTest,MetadataMigrationRunnerTest,MetadataTransactionManagerTest,JdbcManagedDatabaseRepositoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
server/src/test/scripts/verify-compose-config.sh
```

Expected: Java test compilation fails because Task 1 contracts do not exist; the static verifier fails because `metadata-postgres` is absent.

- [ ] **Step 3: Implement the migration and transaction boundary**

Use only JDBC and JDK APIs. `MetadataMigrationSource` accepts filenames matching `V[0-9]{3}__<description>.sql`, calculates SHA-256 over exact resource bytes, rejects duplicates/gaps, and returns ascending immutable migrations. `MetadataMigrationRunner` acquires one fixed advisory lock, creates/validates history, executes each unapplied migration and inserts its history row in the same transaction, and always releases the lock/connection.

The transaction interface is:

```java
public interface MetadataTransactionManager {
    <T> T read(SqlWork<T> work);
    <T> T write(SqlWork<T> work);
    interface SqlWork<T> { T execute(Connection connection) throws SQLException; }
}
```

- [ ] **Step 4: Add V001 and implement Database repository records**

Define exact UUID/ASSL ID/Name/version/queryability/current-generation columns and constraints. Keep migration version separate from semantic versions. Repository methods must use prepared statements, map every column explicitly, return immutable records, and use `SELECT ... FOR UPDATE` only in `lockById`.

- [ ] **Step 5: Add the default managed Compose foundation**

Add `metadata-postgres` with the exact image, internal port only, project-scoped named volume, `pg_isready`, 512 MiB memory, and password-file delivery. Add Cubitus managed-mode JDBC configuration and healthy dependency without changing its localhost-only HTTP publication. Update static checks for unset/empty/alternate `CUBITUS_HOST_PORT`, default/security profiles, no global names/networks, and no unexpected services/ports.

- [ ] **Step 6: Turn focused tests green and run wider verification**

```bash
phase3_mvn -pl server -am \
  -Dtest=MetadataConfigurationTest,MetadataMigrationSourceTest,MetadataMigrationRunnerTest,MetadataTransactionManagerTest,JdbcManagedDatabaseRepositoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
phase3_mvn -pl server -am test
server/src/test/scripts/verify-compose-config.sh
```

Expected: focused and reactor tests pass; static Compose output proves the new managed foundation without starting services.

- [ ] **Step 7: Review and commit Task 1**

Review migration atomicity, SQL constraints, secret boundaries, Compose isolation, issue #42 scope, and rollback/checksum evidence. Then commit only Task 1 files:

```bash
git add -- compose.yaml server/src/main/java/org/cubitus/server/metadata \
  server/src/main/resources/org/cubitus/server/metadata \
  server/src/test/java/org/cubitus/server/metadata \
  server/src/test/resources/org/cubitus/server/metadata \
  server/src/test/scripts/verify-compose-config.sh
git commit -m "feat: establish PostgreSQL metadata foundation (#42)"
```

### Task 2: Bootstrap the Cubitus Server Administrator (#43)

**Files:**

- Create the Task 2 files listed in the File Map.
- Modify: `compose.yaml`
- Modify: `server/src/test/scripts/verify-compose-config.sh`
- Modify only the committed Keycloak development configuration needed for persistent DB configuration; do not commit a password or generated realm.

**Interfaces:**

- Produces `PrincipalIdentity(String issuer, String subject)` with nonblank exact values.
- Produces `KeycloakAdminClient.ensureUser(String username, char[] password) -> PrincipalIdentity`; the HTTP implementation uses bounded JDK `HttpClient`, coarse/redacted failures, and stable Keycloak user ID as `sub`.
- Produces `ServerAdministratorRepository.findBootstrap`, `isAdministrator`, `list`, and atomic `insertBootstrapIfAbsent`.
- Produces `BootstrapAdministratorService.ensureBootstrapAdministrator() -> ServerAdministrator`; an existing bootstrap row causes zero Keycloak/bootstrap-secret access.

**Acceptance criteria:**

- First bootstrap occurs only after migrations, creates/ensures `cubitus-admin` (or configured username), obtains `(issuer, sub)`, and persists exactly one `bootstrap=true` administrator.
- Retry after Keycloak success/PostgreSQL failure binds the same Keycloak subject and succeeds idempotently.
- Once persisted, changed bootstrap configuration cannot transfer authority and temporary bootstrap credentials are not read.
- The development security profile uses durable Keycloak database storage with independent DB/user/credential ownership. It remains optional; default managed topology does not start Keycloak.
- The profile's Keycloak database uses exact image `postgres:17.11-alpine3.24`, an internal-only port, a project-scoped durable volume, `pg_isready`, and an explicit 512 MiB memory budget; it never shares credentials or schema ownership with Cubitus metadata.

- [ ] **Step 1: Write red repository, client, bootstrap, and Compose tests**

Use JDK `HttpServer` to cover existing-user lookup, create-then-fetch, duplicate/retry, wrong realm, unavailable Keycloak, malformed responses, and redacted failures. Repository tests cover unique bootstrap enforcement and exact issuer/subject comparison. Service tests cover first bootstrap, existing-row short circuit, partial failure retry, and configuration-change non-regrant. Extend static Compose tests to require durable Keycloak DB wiring, internal DB port, read-only secret mounts, health dependency, no global names, and no secret values in resolved environment.

- [ ] **Step 2: Run focused tests and prove red**

```bash
phase3_mvn -pl server -am \
  -Dtest=HttpKeycloakAdminClientTest,JdbcServerAdministratorRepositoryTest,BootstrapAdministratorServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
server/src/test/scripts/verify-compose-config.sh
```

Expected: missing bootstrap classes/migration and nondurable Keycloak topology cause red.

- [ ] **Step 3: Add V002 and implement immutable administrator persistence**

Create the server-administrator table keyed by `(issuer, subject)`, a `bootstrap` flag, timestamps, and a partial unique constraint allowing exactly one bootstrap row. Do not store username, password, token, or Keycloak admin credential as authorization identity.

- [ ] **Step 4: Implement bounded Keycloak provisioning and bootstrap orchestration**

Read permanent-user and temporary-admin passwords from mounted files into short-lived `char[]` values, clear arrays in `finally`, use the configured realm/issuer, and never log HTTP bodies containing credentials/tokens. Treat the temporary Keycloak admin only as provisioning authority. Persist only after the stable user ID is confirmed.

- [ ] **Step 5: Make the development security profile durable**

Configure Keycloak to use persistent PostgreSQL storage with a separate `keycloak-postgres` service, database, user, credentials, and project-scoped volume boundary from Cubitus metadata. Use exact image `postgres:17.11-alpine3.24`, internal-only PostgreSQL port, `pg_isready`, and a 512 MiB limit. Keep Keycloak `start-dev --import-realm`, localhost-only developer port, internal management port, exact image, healthcheck, and existing 1 GiB limit. Default `docker compose up` remains `cubitus + metadata-postgres`; the `security` profile adds only Keycloak and its required durable DB service.

- [ ] **Step 6: Turn focused tests green and run static/server verification**

```bash
phase3_mvn -pl server -am \
  -Dtest=HttpKeycloakAdminClientTest,JdbcServerAdministratorRepositoryTest,BootstrapAdministratorServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
phase3_mvn -pl server -am test
server/src/test/scripts/verify-compose-config.sh
```

- [ ] **Step 7: Review and commit Task 2**

Review idempotency, authority-transfer resistance, Keycloak subject stability, secret handling, durable-profile isolation, and issue #43 scope.

```bash
git add -- compose.yaml server/src/main/java/org/cubitus/server/authorization \
  server/src/main/resources/org/cubitus/server/metadata/migrations/V002__server_administrators.sql \
  server/src/test/java/org/cubitus/server/authorization \
  server/src/test/scripts/verify-compose-config.sh \
  server/src/test/resources/security/keycloak
git commit -m "feat: bootstrap Cubitus server administrator (#43)"
```

### Task 3: Add Server and Database Operational Permissions (#44)

**Files:**

- Create the Task 3 files listed in the File Map.
- Test: `server/src/test/java/org/cubitus/server/authorization/OperationalAuthorizationServiceTest.java`
- Test: `server/src/test/java/org/cubitus/server/authorization/ServerAdministrationServiceTest.java`
- Test: `server/src/test/java/org/cubitus/server/authorization/jdbc/JdbcOperationalPermissionRepositoryTest.java`

**Interfaces:**

- Produces enum `OperationalPermission { ADMINISTER, READ_DEFINITION, PROCESS }`.
- Produces `OperationalAuthorizationService.requireServerAdministrator`, `requireDatabasePermission`, and `canReadDefinition`; `ADMINISTER` implies `READ_DEFINITION`, while `PROCESS` has no executable method.
- Produces `ServerAdministrationService.replaceMembers(SecurityContext actor, List<PrincipalIdentity> members)` for the fixed `Administrators` Role only.
- Produces repository query `permissionsFor(PrincipalIdentity, UUID databaseId)` used by later DDL/discovery code.

**Acceptance criteria:**

- Current exact `(issuer, sub)` is required; Keycloak groups/roles, username, email, SOAP credentials, and SessionId never grant an operational permission.
- Server Administrator spans databases. Database Administer permits DDL and implies ReadDefinition. ReadDefinition permits discovery only. Process is persisted but non-executable.
- Only a current Server Administrator can replace `Administrators` membership; creating/deleting server Roles, altering fixed permissions, or removing the bootstrap member fails atomically.

- [ ] **Step 1: Write the failing authorization matrix and fixed-role tests**

Cover exact issuer+subject, wrong issuer, server admin, Administer implication, ReadDefinition-only denial of mutation, stored Process without action, no permission, immutable bootstrap member, self-removal rules, duplicate members, and transaction rollback when any proposed member is invalid.

- [ ] **Step 2: Run focused tests and prove red**

```bash
phase3_mvn -pl server -am \
  -Dtest=OperationalAuthorizationServiceTest,ServerAdministrationServiceTest,JdbcOperationalPermissionRepositoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

- [ ] **Step 3: Add V003 and implement fail-closed permission queries**

Persist managed database Roles/members needed to attach DatabasePermission, plus permission rows keyed by stable database/role IDs. Enforce uniqueness and allowed values in SQL. Do not add methods to `mondrian.olap.Role` or derive operational permissions from token claims.

- [ ] **Step 4: Implement operational and server-administration services**

All mutation methods take the current `SecurityContext`, convert it to exact `PrincipalIdentity`, authorize before write, lock affected rows, preserve the bootstrap member, and commit replacement membership atomically. Expose no separate REST-specific authorization path.

- [ ] **Step 5: Turn focused tests green and run server tests**

```bash
phase3_mvn -pl server -am \
  -Dtest=OperationalAuthorizationServiceTest,ServerAdministrationServiceTest,JdbcOperationalPermissionRepositoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
phase3_mvn -pl server -am test
```

- [ ] **Step 6: Review and commit Task 3**

Review fail-closed behavior, exact identity, privilege implication, bootstrap preservation, no Mondrian-role coupling, and issue #44 scope.

```bash
git add -- server/src/main/java/org/cubitus/server/authorization \
  server/src/main/resources/org/cubitus/server/metadata/migrations/V003__operational_permissions.sql \
  server/src/test/java/org/cubitus/server/authorization
git commit -m "feat: add Cubitus operational permissions (#44)"
```

### Task 4: Add SSAS-Compatible XMLA Create, Alter, and Delete (#45)

**Files:**

- Create the Task 4 files listed in the File Map.
- Create: `server/src/test/java/org/cubitus/server/ddl/{AsslCommandParserTest,AsslCommandDispatcherTest,AsslXmlaResponseWriterTest}.java`
- Modify: `server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java`
- Modify: `server/src/test/java/org/cubitus/server/GuardedMondrianXmlaServletTest.java`

**Interfaces:**

- Produces sealed `AsslCommand` variants `Create`, `Alter`, and `Delete`, with immutable `AsslObjectPath`, optional `ParentObject`, flags, `ObjectExpansion`, and DOM-free `AsslElement` definition tree.
- Produces `AsslCommandParser.parse(Element executeElement) -> AsslCommand`; it accepts only allowlisted Analysis Services engine namespaces and approved command shapes.
- Produces `AsslCommandDispatcher.execute(AsslCommand, SecurityContext) -> AsslExecutionResult` and response writer for the standard XMLA Execute response/fault path.
- `GuardedMondrianXmlaServlet.handleSoapBody` intercepts only supported DDL and delegates Discover/Statement/Cancel unchanged to `super.handleSoapBody`.

**Acceptance criteria:**

- Namespace, size, depth, element count, text length, duplicate/conflicting IDs, Object/ParentObject, ObjectDefinition, AllowOverwrite, AllowCreate, and ObjectExpansion are validated before authorization/mutation.
- Create/Alter/Delete remain distinct commands even if their service implementations later share replacement code.
- Batch, Process, MiningModel, MiningStructure, Assembly, Partition, AggregationDesign, unknown properties, and nonallowlisted namespaces receive explicit client/unsupported-feature faults.
- Existing Phase 2 bearer, SOAP credential rejection, Begin/Session/EndSession, Statement, Cancel, and fault/status behavior remains unchanged.

- [ ] **Step 1: Add namespace-correct red parser and servlet fixtures**

Create minimal Create Database, full-subtree Create, Alter ObjectProperties, Alter ExpandFull, Delete, and the unsupported/malformed cases. Tests assert exact DTO fields and fault categories, secure XML parser settings, no retained DOM node, and exactly one management command per Execute.

- [ ] **Step 2: Run focused tests and prove red**

```bash
phase3_mvn -pl server -am \
  -Dtest=AsslCommandParserTest,AsslCommandDispatcherTest,AsslXmlaResponseWriterTest,GuardedMondrianXmlaServletTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

- [ ] **Step 3: Implement bounded immutable command parsing**

Represent names with namespace URI plus local name, preserve child order required by ASSL, and copy scalar text/attributes into immutable collections. Reject external entities/DTDs and enforce explicit constants for maximum request bytes, element depth/count, and scalar length. Do not silently discard an unsupported child.

- [ ] **Step 4: Implement server-owned dispatch without broadening inherited requests**

Override `handleSoapBody` in `GuardedMondrianXmlaServlet`: identify a single XMLA Execute; inspect its Command child; route Create/Alter/Delete to the parser/dispatcher; otherwise delegate the original SOAP parts/context to the inherited implementation. Use `RequestSecurityContext.require()` and `OperationalAuthorizationService` at dispatch. Keep inherited SOAP marshalling/fault handling and do not modify `DefaultXmlaRequest` or `XmlaHandler.execute`.

- [ ] **Step 5: Add failing command-semantics tests, then implement the minimum dispatcher contract**

Test Create existing/missing with AllowOverwrite, Alter missing/existing with AllowCreate, supported expansion values, Delete dependency failure, and one-transaction result classification. At this task boundary, inject a fake mutation service; Task 9 supplies durable execution.

- [ ] **Step 6: Run focused and server-wide tests**

```bash
phase3_mvn -pl server -am \
  -Dtest=AsslCommandParserTest,AsslCommandDispatcherTest,AsslXmlaResponseWriterTest,GuardedMondrianXmlaServletTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
phase3_mvn -pl server -am test
```

- [ ] **Step 7: Review and commit Task 4**

Review SSAS wire shape, parser hardening, inherited-path delegation, fault stability, no proprietary XML, and issue #45 scope.

```bash
git add -- server/src/main/java/org/cubitus/server/ddl \
  server/src/test/java/org/cubitus/server/ddl server/src/test/resources/ddl \
  server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java \
  server/src/test/java/org/cubitus/server/GuardedMondrianXmlaServletTest.java
git commit -m "feat: add SSAS-compatible XMLA DDL commands (#45)"
```

### Task 5: Add Managed JDBC DataSources and Encrypted Secrets (#46)

**Files:**

- Create the Task 5 files listed in the File Map.
- Create: `server/src/main/java/org/cubitus/server/metadata/source/jdbc/JdbcDataSourceRepository.java`
- Create focused tests under `server/src/test/java/org/cubitus/server/metadata/{crypto,source}/`.
- Modify: `compose.yaml` and static Compose verification for master-key and metadata-credential secret mounts.

**Interfaces:**

- Produces immutable `ManagedDataSource(UUID id, UUID databaseId, String asslId, String name, String jdbcUrl, String driverClass, Map<String,String> properties, long definitionVersion, boolean executable)`.
- Produces `CredentialCipher.encrypt(char[] plaintext, CredentialIdentity identity) -> EncryptedCredential` and `decrypt(EncryptedCredential, CredentialIdentity) -> char[]`.
- Produces `DataSourceRepository` CRUD methods scoped to an existing metadata transaction and stable Database/DataSource IDs.
- Produces `DataSourceConnectionTester.test(ManagedDataSource, char[] password) -> ConnectionTestResult`; it is explicit, bounded, and never called by DDL persistence.

**Acceptance criteria:**

- V004 stores nonsecret DataSource metadata separately from ciphertext/tag, 96-bit nonce, algorithm/format version, key version, and credential type.
- AAD includes Database ID, DataSource ID, credential type, and format version. Row movement, tampering, wrong key, unknown version, or authentication failure fails closed.
- DDL validates required fields, driver shape, reasonably checkable JDBC URL syntax, readable encrypted credentials, and references without contacting the warehouse.
- A queryable managed Database has exactly one executable source; additional source records cannot enable cross-source ROLAP.

- [ ] **Step 1: Write AES-GCM, repository, definition-mapping, and offline-DDL red tests**

Cover unique nonces, round trip, AAD binding, tamper/wrong key/version, cleared plaintext arrays, no secret `toString`, credential-bearing URL/property rejection, stable rename, source outage not blocking create/alter, multiple sources with only one executable, and no cross-source binding.

- [ ] **Step 2: Run focused tests and prove red**

```bash
phase3_mvn -pl server -am \
  -Dtest=AesGcmCredentialCipherTest,FileMasterKeyProviderTest,JdbcDataSourceRepositoryTest,DataSourceDefinitionMapperTest,DataSourceConnectionTesterTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

- [ ] **Step 3: Implement external master-key loading and AES-GCM**

Accept exactly one versioned 256-bit key encoding from a restrictive read-only file. Generate a fresh 12-byte nonce from `SecureRandom` for every encryption, use `AES/GCM/NoPadding` with 128-bit tag, build deterministic AAD from stable identities, clone stored byte arrays, and clear temporary plaintext/key material where practical. Never put the master key or password in JVM arguments.

- [ ] **Step 4: Add V004 and DataSource persistence/mapping**

Enforce database/ASSL ID/name uniqueness, definition version, executable-source constraint, property allowlist, credential foreign key, and cascade rules. The ASSL mapper extracts supported metadata and secret input, but serializer-facing records never contain plaintext.

- [ ] **Step 5: Implement explicit connection testing**

Load the configured driver, open through `DriverManager` with bounded login/network timeouts where supported, execute only validation (`Connection.isValid`), close deterministically, and return a redacted result. Do not invoke it from Create/Alter or invent XMLA TestConnection syntax.

- [ ] **Step 6: Add read-only secret mounts and turn tests green**

Mount metadata DB credentials and the AES master key read-only at fixed container paths supplied by operator file variables. Extend static Compose assertions to prove no secret value in environment/command, no host DB port, and no committed `.env`.

```bash
phase3_mvn -pl server -am \
  -Dtest=AesGcmCredentialCipherTest,FileMasterKeyProviderTest,JdbcDataSourceRepositoryTest,DataSourceDefinitionMapperTest,DataSourceConnectionTesterTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
phase3_mvn -pl server -am test
server/src/test/scripts/verify-compose-config.sh
```

- [ ] **Step 7: Review and commit Task 5**

Review cryptographic invariants, zero plaintext persistence/output, offline DDL, optional testing, one-runtime-source rule, and issue #46 scope.

```bash
git add -- compose.yaml server/src/main/java/org/cubitus/server/metadata/crypto \
  server/src/main/java/org/cubitus/server/metadata/source \
  server/src/main/resources/org/cubitus/server/metadata/migrations/V004__managed_datasources.sql \
  server/src/test/java/org/cubitus/server/metadata/crypto \
  server/src/test/java/org/cubitus/server/metadata/source \
  server/src/test/scripts/verify-compose-config.sh
git commit -m "feat: add encrypted managed JDBC DataSources (#46)"
```

### Task 6: Add DataSourceView Metadata and Mondrian Relational Mapping (#47)

**Files:**

- Create the Task 6 files listed in the File Map.
- Create: `server/src/main/java/org/cubitus/server/model/relational/jdbc/JdbcDataSourceViewRepository.java`
- Create focused tests under `server/src/test/java/org/cubitus/server/model/relational/`.

**Interfaces:**

- Produces sealed `ManagedRelation` variants `PhysicalTable` and `PhysicalView`, both identified by stable ID, DataSource ID, schema/name, and alias.
- Produces immutable DSV records for logical single-column primary keys, binary single-key inner relationships, and restricted column bindings.
- Produces `DataSourceViewValidator.validate(ManagedDataSourceView, DataSourceLookup) -> ValidationResult`.
- Produces `MondrianRelationCompiler.compile(RelationRoot) -> MondrianDef.Relation` for a tree reducible to existing `Table`/`Join` structures.

**Acceptance criteria:**

- V005 persists DSV, physical relation, key, relationship, alias, and restricted binding records with stable IDs and reference constraints.
- Physical DB views are named relations, not embedded SQL. Named Queries, free-form Named Calculations, composite keys, outer/general joins, arbitrary graphs, and cross-source joins fail explicitly.
- Every Level/Measure/fact/key/relationship reference resolves before publication.

- [ ] **Step 1: Write red DSV mapper, validator, repository, and compiler tests**

Cover table/view/alias, valid key/join tree, missing relation/column, duplicate alias, cycle/general graph, composite key, non-inner join, cross-source join, Named Query, free-form expression, deterministic output, and no SQL text leakage.

- [ ] **Step 2: Run focused tests and prove red**

```bash
phase3_mvn -pl server -am \
  -Dtest=DataSourceViewDefinitionMapperTest,DataSourceViewValidatorTest,JdbcDataSourceViewRepositoryTest,MondrianRelationCompilerTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

- [ ] **Step 3: Add V005 and implement immutable relational records/repository**

Use explicit relation type and join-type constraints, stable foreign keys, deterministic child ordering, and repository operations scoped to the caller's transaction. Do not persist arbitrary SQL fields.

- [ ] **Step 4: Implement strict ASSL mapping and validation**

Map only physical schema/name references and approved bindings. Validate referential integrity and reducibility before compilation; return public object IDs in errors rather than internal SQL or generated aliases.

- [ ] **Step 5: Implement the Mondrian relation compiler**

Emit existing `MondrianDef.Table` and binary `MondrianDef.Join` structures with deterministic aliases and key names. Do not modify Mondrian relation classes or add a DSV runtime type.

- [ ] **Step 6: Turn focused tests green and run server tests**

```bash
phase3_mvn -pl server -am \
  -Dtest=DataSourceViewDefinitionMapperTest,DataSourceViewValidatorTest,JdbcDataSourceViewRepositoryTest,MondrianRelationCompilerTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
phase3_mvn -pl server -am test
```

- [ ] **Step 7: Review and commit Task 6**

Review supported/deferred boundary, absence of arbitrary SQL, single-source enforcement, deterministic relation output, and issue #47 scope.

```bash
git add -- server/src/main/java/org/cubitus/server/model/relational \
  server/src/main/resources/org/cubitus/server/metadata/migrations/V005__datasource_views.sql \
  server/src/test/java/org/cubitus/server/model/relational
git commit -m "feat: add managed DataSourceView mapping (#47)"
```

### Task 7: Add Mondrian-Compatible Multidimensional ASSL Mapping (#48)

**Files:**

- Create the Task 7 files listed in the File Map.
- Create: `server/src/main/java/org/cubitus/server/model/jdbc/JdbcManagedModelRepository.java`
- Create focused tests under `server/src/test/java/org/cubitus/server/model/`.

**Interfaces:**

- Produces immutable `ManagedModel` aggregate containing one Database, sources, DSVs, Dimensions/Attributes/Hierarchies/Levels, public Cubes, MeasureGroups, Measures, and dimension usages.
- Produces `MondrianModelCompiler.compile(ManagedModel, long modelVersion) -> CompiledModel`.
- `CompiledModel` contains deterministic schema content, database/model version, public Cube names, internal backing Cube names, and source connection metadata without plaintext credentials.
- Produces `ManagedCubeAccessPolicy.requirePublicCube(UUID databaseId, String cubeName)` and `isManagedCatalog(String catalogName)` for later XMLA integration.

**Acceptance criteria:**

- One managed Database compiles to one XMLA catalog and one Mondrian Schema. Public Cube compiles to VirtualCube; each MeasureGroup compiles to one private regular Cube owning its fact relation, grain, measures, and usages.
- Backing identifiers are deterministic and collision-safe from stable IDs, but never public ASSL identities, discovery rows, faults, or direct external MDX targets.
- Incremental states with valid present references compile as non-queryable metadata; only a complete model with exactly one executable source yields CatalogContent.
- Generated content is deterministic, parseable by existing Mondrian schema parsing, version-sensitive, and contains no password/master key.
- DimensionAttribute NameColumn type is optional and retained independently of the key type for the supported String/Numeric/Integer/Boolean/Date/Time/Timestamp subset; reject other explicit types and different key/name relations. A present NameColumn with an omitted type stays distinct from an absent NameColumn. Pre-V012 authored types are unknowable and remain omitted, never inferred.

- [ ] **Step 1: Write red model/repository/compiler tests**

Cover empty Database, Database+source, Database+source+DSV, missing DSV/source binding rejection, one and multiple MeasureGroups, Dimensions/Attributes/Hierarchies/Levels, measures and datatypes, rename with stable IDs, deterministic output, model-version marker, backing-name collision, public-only registry, and exact one executable source.

- [ ] **Step 2: Run focused tests and prove red**

```bash
phase3_mvn -pl server -am \
  -Dtest=JdbcManagedModelRepositoryTest,MondrianModelCompilerTest,ManagedCubeAccessPolicyTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

- [ ] **Step 3: Add V006 and implement immutable multidimensional records/repository**

Persist stable IDs and parent/reference constraints for Cube, MeasureGroup, Measure, Dimension, DimensionAttribute, Hierarchy, Level, usage, fact/grain/source binding, and major-object definition versions. Repository loading is deterministic and transaction-scoped.

- [ ] **Step 4: Implement Database/Dimension/MeasureGroup compilation**

Use existing `MondrianDef` objects and their XML serializer. Generate shared/private dimensions and usages, regular backing Cubes, then the public VirtualCube. Add a deterministic XML comment/annotation carrying managed Database ID and `model_version` so `CatalogContent` identity changes even when the semantic XML would otherwise hash identically. Never add a Mondrian Database, MeasureGroup, DSV, or DimensionAttribute runtime type.

- [ ] **Step 5: Prove generated content parses without source availability**

Add a test parser/validator seam that parses generated XML and validates its structure without making a live warehouse connection. Separately prove that a queryable candidate can initialize when an injected validation connection is available; warehouse outage remains a runtime/source failure, not DDL persistence failure.

- [ ] **Step 6: Add backing-Cube access-policy tests and server-layer enforcement seam**

The policy recognizes only public managed VirtualCubes. Integrate a validator hook into the secured XMLA Statement path without changing Mondrian yet; external compatibility catalogs bypass this managed policy. Tests must prove a direct statement targeting a reserved backing name is rejected before execution. If the red test proves the server hook cannot cover an inherited execution path, stop and request the separately authorized narrow Mondrian non-addressability review rather than changing core opportunistically.

- [ ] **Step 7: Run focused and wider tests**

```bash
phase3_mvn -pl server -am \
  -Dtest=JdbcManagedModelRepositoryTest,MondrianModelCompilerTest,ManagedCubeAccessPolicyTest,SecuredXmlaHandlerTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
phase3_mvn -pl server -am test
```

- [ ] **Step 8: Review and commit Task 7**

Review no-new-Mondrian-concepts, public/backing separation, deterministic/version-sensitive content, non-queryable states, no source federation, and issue #48 scope.

```bash
git add -- server/src/main/java/org/cubitus/server/model \
  server/src/main/resources/org/cubitus/server/metadata/migrations/V006__multidimensional_model.sql \
  server/src/test/java/org/cubitus/server/model \
  server/src/main/java/org/cubitus/server/security/SecuredXmlaHandler.java \
  server/src/test/java/org/cubitus/server/security/SecuredXmlaHandlerTest.java
git commit -m "feat: map managed ASSL models to Mondrian (#48)"
```

### Task 8: Add Role Membership, Grant, and Permission DDL (#49)

**Files:**

- Create the Task 8 files listed in the File Map.
- Create: `server/src/main/java/org/cubitus/server/model/security/jdbc/JdbcManagedSecurityRepository.java`
- Create focused tests under `server/src/test/java/org/cubitus/server/model/security/`.
- Modify: `server/src/main/java/org/cubitus/server/security/CatalogRoleResolver.java`
- Modify: `server/src/main/java/org/cubitus/server/security/SecuredConnectionFactory.java`
- Modify: `server/src/main/java/org/cubitus/server/ddl/AsslCommandDispatcher.java`
- Modify their focused tests only for managed-mode resolution/security-version behavior.

**Interfaces:**

- Produces managed records for Role, exact `(issuer, sub)` RoleMember, DatabasePermission, CubePermission, DimensionPermission/CubeDimensionPermission, and AttributePermission.
- Produces `StaticMemberSetParser.parse(String expression) -> List<String>` accepting only explicit static member unique names.
- Produces `MondrianSecurityCompiler.apply(ManagedModel, List<ManagedRole>) -> ManagedModelSecurityProjection` used by Task 7 compiler.
- Extends managed role resolution to `resolve(SecurityContext, UUID databaseId, long securityVersion) -> ResolvedAuthorization`, containing all matching role names and the resolved security generation.
- Registers Role, RoleMember, and supported permission definition mappers with `AsslCommandDispatcher`; Task 9 executes their immutable mutation requests transactionally.

**Acceptance criteria:**

- Standard ASSL Role/Members uses Member Name as exact subject and configured trusted issuer as issuer; no username/email/group/token role mapping exists.
- DatabasePermission persists Administer/ReadDefinition/Process; query permissions compile losslessly to existing Mondrian Schema/Cube/Dimension/Hierarchy/Member grants.
- AllowedSet/DeniedSet accepts only a set literal of structurally valid explicit member identifiers. Functions, calculated expressions, dynamic context, arbitrary MDX, wrong hierarchy/attribute targets, and conflicting allow/deny input fail with unsupported-feature faults. Current warehouse member existence is not a DDL requirement: missing/future/deleted members and offline warehouses are accepted without MemberLookup existence verification. Persist original definitions and never cascade-delete grants when warehouse rows disappear.
- Database DimensionPermission member paths use the current database Dimension name and may precede cube usages; project to each usage alias. CubeDimensionPermission paths use their current targeted usage name and override the global permission within a role. Distinct roles retain native union. Persist validated author-time structural bindings to stable IDs so supported renames update runtime/public paths without rewriting original literals; new input uses current names only. Migration backfill must prove each legacy binding and fail closed on ambiguous or inconsistent definitions.
- Supported-subset guardrails: distinct CubeDimension ASSL IDs cannot share a runtime usage name within a cube; a logical usage shared by measure groups must retain the same ASSL ID, target dimension, and name. Deleting a permission's selected usage occurrence is rejected rather than redirecting to another occurrence or replacement ID. Reject AttributePermission when its attribute appears in an alternate multi-level hierarchy, and reject composite member keys for the single-column managed attribute key.
- VisualTotals false compiles FULL, true compiles PARTIAL, managed HIDDEN is rejected. Multi-role union remains inherited Mondrian behavior with no root/default fallback.

- [ ] **Step 1: Write red ASSL security mapper and static-member parser tests**

Cover exact issuer/subject, case sensitivity, multiple role memberships, DatabasePermission flags, Cube/Dimension/CubeDimension reads, DimensionAttribute target mapping, AllowedSet, DeniedSet, duplicate members, unresolved target, dynamic functions/current-user expressions, FULL/PARTIAL, HIDDEN rejection, and unsupported permission values.

- [ ] **Step 2: Run focused tests and prove red**

```bash
phase3_mvn -pl server -am \
  -Dtest=AsslSecurityMapperTest,StaticMemberSetParserTest,MondrianSecurityCompilerTest,JdbcManagedSecurityRepositoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

- [ ] **Step 3: Add V007 and implement stable security persistence**

Extend the Task 3 Role/member tables rather than creating a second authorization model. Add stable grant-target IDs, constrained permission/access values, static member entries, VisualTotals, and definition/security versions. Foreign keys target managed public IDs, never generated backing names.

- [ ] **Step 4: Implement strict ASSL security mapping**

Whitelist the exact supported elements/values. Parse static set expressions into immutable unique-name lists and reject everything outside that grammar. Map DimensionAttribute to existing Level/hierarchy metadata only in the compiler adapter.

Register the resulting definition mappers with the Task 4 dispatcher so standard Create/Alter/Delete commands produce typed immutable security mutations; do not persist from the parser or dispatcher itself.

- [ ] **Step 5: Compile standard permissions to existing Mondrian grants**

Generate the minimal SchemaGrant container, CubeGrant for the public Cube plus required internal projection, DimensionGrant, HierarchyGrant, and MemberGrant. Preserve inherited multi-role union. Do not modify Mondrian grant classes or expose internal grant XML through managed discovery.

Separate structural compilation from native runtime grant resolution. Do not
fabricate successful lookups or globally enable IgnoreInvalidMembers. Missing
allowed members confer no access; absent, explicitly empty, and all-missing
AllowedSet remain distinct. An unresolved denial must not be lost when the
member becomes queryable: use safe native resolution/authorization refresh or
conservatively fail the affected role/request. Treat JDBC failures as failures,
not authoritative absence. REST/Studio member validation remains optional.
Add focused red/green evidence for offline DDL; missing allow/deny; empty versus
absent; deletion preserving definitions; restoration/refresh; future denied
member safety; lookup failure; wrong hierarchy; valid restrictions; union; and
next-request revocation. Keep FULL/PARTIAL unchanged and use existing native
role/schema/member mechanisms rather than a second query-permission engine.
Fresh native schemas may be needed for static restriction resolution; quantify
their cost and design safe caching or selective refresh in Phase 6 without
weakening missing-denial handling or next-request revocation.

Session lifetime follows the inherited explicit EndSession contract: there is
no idle expiry. Abandoned sessions can retain their compiled generations until
EndSession, authorization invalidation, or server shutdown. Session selection
currently serializes authoritative version and role reads under a shared lock;
this can create cross-session contention. Measure retained-generation memory
and lock contention in Phase 6, and evaluate bounded lifetime or narrower locks
with an explicit compatibility decision; never weaken fresh bearer validation,
per-request security checks, or in-flight lease safety.

- [ ] **Step 6: Add security-version red/green tests**

Prove RoleMember/grant/operational changes increment `security_version`; each authenticated request rechecks exact `(issuer, sub)` membership against authoritative current security, including when the version is unchanged; zero remaining roles gives `403`; and a session whose security generation changes is invalidated rather than rebound to an older role graph.

- [ ] **Step 7: Run focused and wider tests**

```bash
phase3_mvn -pl server -am \
  -Dtest=AsslSecurityMapperTest,StaticMemberSetParserTest,MondrianSecurityCompilerTest,JdbcManagedSecurityRepositoryTest,CatalogRoleResolverTest,SecuredConnectionFactoryTest,SecuredXmlaHandlerTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
phase3_mvn -pl server -am test
```

- [ ] **Step 8: Review and commit Task 8**

Review standard ASSL-only wire model, static/dynamic boundary, visual totals, stable grant targets, immediate revocation, no Keycloak authorization leakage, and issue #49 scope.

```bash
git add -- server/src/main/java/org/cubitus/server/model/security \
  server/src/main/resources/org/cubitus/server/metadata/migrations/V007__managed_security.sql \
  server/src/test/java/org/cubitus/server/model/security \
  server/src/main/java/org/cubitus/server/ddl/AsslCommandDispatcher.java \
  server/src/test/java/org/cubitus/server/ddl/AsslCommandDispatcherTest.java \
  server/src/main/java/org/cubitus/server/security/CatalogRoleResolver.java \
  server/src/main/java/org/cubitus/server/security/SecuredConnectionFactory.java \
  server/src/test/java/org/cubitus/server/security/CatalogRoleResolverTest.java \
  server/src/test/java/org/cubitus/server/security/SecuredConnectionFactoryTest.java
git commit -m "feat: add managed ASSL role and grant DDL (#49)"
```

### Task 9: Add Transactional Publication and Schema Invalidation (#50)

**Files:**

- Create the Task 9 files listed in the File Map.
- Create tests under `server/src/test/java/org/cubitus/server/{metadata,runtime}/`.
- Modify: `server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java`
- Modify: `server/src/main/java/org/cubitus/server/security/SecuredConnectionFactory.java`
- Modify their focused tests.

**Interfaces:**

- Produces `MetadataMutationService.execute(MutationRequest) -> MutationResult` implementing Create/Alter/Delete semantics over one immutable candidate aggregate.
- Consumes the typed Database, DataSource, DSV, multidimensional, and security definition mappers produced by Tasks 4–8; protocol parsing and repositories never bypass this mutation boundary.
- Produces `ModelValidator.validate(ManagedModel) -> ValidationResult`, distinguishing structurally valid/non-queryable from queryable/compilable.
- Produces `ManagedSchemaRegistry.current(UUID databaseId)`, `publish(ManagedGeneration)`, `acquireCurrent`, and reference-releasing `GenerationLease`.
- Produces `ManagedConnectionFactory` implementing `XmlaHandler.ConnectionFactory`, resolving Database/Catalog Name to the authoritative current committed generation and opening Mondrian with versioned `CatalogContent`.
- Produces `ManagedRuntime.start`, `reloadCurrent`, and `close`; external mode continues through the existing datasource resolver/factory.

**Acceptance criteria:**

- One command loads/locks version N, applies and validates the full candidate, persists normalized changes/object versions/model or security version/MetadataChange/current generation in one PostgreSQL transaction, commits, then compare-and-advance publishes N+1.
- Same-database DDL serializes; different databases can mutate concurrently. A stale expected version receives a conflict and changes nothing.
- Cache publication failure never rolls back committed PostgreSQL or serves N as current after N+1; the next request rebuilds N+1 or fails closed.
- New connections receive current N+1 automatically; existing ordinary sessions may retain N. Old generations retire only when leases close. Security revocation still takes effect on the next authenticated request.
- Managed mode starts without `datasources.xml`; external mode preserves its current resolver/degraded behavior and cannot be mutated.

- [ ] **Step 1: Write red mutation-semantic and rollback tests**

Cover incremental Database Create, atomic full-subtree Create, AllowOverwrite false/true, Alter AllowCreate false/true, ObjectProperties/ExpandFull, Delete subtree/dependency validation, optimistic conflict, validation failure rollback, compiler failure rollback, one model-version increment, affected definition versions only, security-version changes only for security mutations, and structured MetadataChange references.

- [ ] **Step 2: Write red registry/concurrency/current-generation tests**

Use deterministic latches/fakes for same-database serialization, different-database concurrency, N and N+1 completion order, post-commit publication failure, lazy rebuild, restart rebuild, generation lease retirement, rename/delete, current non-queryable state, and old-name rejection for new connections.

- [ ] **Step 3: Run focused tests and prove red**

```bash
phase3_mvn -pl server -am \
  -Dtest=MetadataMutationServiceTest,ModelValidatorTest,ManagedSchemaRegistryTest,ManagedConnectionFactoryTest,ManagedRuntimeTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

- [ ] **Step 4: Implement the transaction/mutation pipeline**

Acquire the per-database in-process lock, start JDBC transaction, lock the Database row, compare expected/current versions, load the normalized aggregate, apply one immutable mutation, validate references and supported mappings, compile only if queryable, persist the entire delta/versions/change/generation, and commit. Return a result carrying the authoritative committed version and compiled content when present.

- [ ] **Step 5: Implement the derivative runtime registry**

Registry keys are `(databaseId, modelVersion)`; current pointers advance monotonically. `acquireCurrent` verifies PostgreSQL's current version before leasing. A missing/stale entry recompiles from authoritative metadata. A current non-queryable Database yields an explicit not-queryable client fault; it never leases an older generation.

- [ ] **Step 6: Implement managed connection construction**

Resolve current public catalog Name, decrypt the one executable DataSource credential only for connection creation, pass generated version-sensitive `CatalogContent` through the existing Mondrian connection properties, and then apply Task 8 role resolution. Do not write a schema file and do not teach Mondrian about PostgreSQL tables.

- [ ] **Step 7: Integrate managed/external servlet startup and shutdown**

`CUBITUS_METADATA_MODE=managed` initializes configuration, migrations, repository, bootstrap, compiler, registry, managed factory, and handler. `external` uses the existing datasource path and controlled degraded behavior. `/health` remains independent. `destroy()` closes managed resources and inherited server resources deterministically.

- [ ] **Step 8: Turn focused tests green and run server/WAR verification**

```bash
phase3_mvn -pl server -am \
  -Dtest=MetadataMutationServiceTest,ModelValidatorTest,ManagedSchemaRegistryTest,ManagedConnectionFactoryTest,ManagedRuntimeTest,GuardedMondrianXmlaServletTest,SecuredConnectionFactoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
phase3_mvn -pl server -am clean package
server/src/test/scripts/verify-war.sh
```

Expected: tests and existing exact WAR inventory/license/CUP/JavaCC/Servlet/JSP checks pass with no new dependency.

- [ ] **Step 9: Review and commit Task 9**

Review PostgreSQL authority, ordering/races, rollback, version identity, post-commit recovery, mode separation, session/security semantics, resource shutdown, and issue #50 scope.

```bash
git add -- server/src/main/java/org/cubitus/server/metadata \
  server/src/main/java/org/cubitus/server/runtime \
  server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java \
  server/src/main/java/org/cubitus/server/security/SecuredConnectionFactory.java \
  server/src/test/java/org/cubitus/server/metadata \
  server/src/test/java/org/cubitus/server/runtime \
  server/src/test/java/org/cubitus/server/GuardedMondrianXmlaServletTest.java \
  server/src/test/java/org/cubitus/server/security/SecuredConnectionFactoryTest.java
git commit -m "feat: publish versioned managed schemas transactionally (#50)"
```

### Task 10: Add SSAS-Compatible Managed Metadata Discovery (#51)

**Files:**

- Create the Task 10 files listed in the File Map.
- Create tests under `server/src/test/java/org/cubitus/server/xmla/`.
- Modify: `server/src/main/java/org/cubitus/server/security/SecuredXmlaHandler.java`
- Modify: `server/src/main/java/org/cubitus/server/security/XmlaRequestAuthorization.java`
- Modify their tests.

**Interfaces:**

- Produces `ManagedDiscoveryRequest` with target Object path and expansion enum `REFERENCE_ONLY`, `OBJECT_PROPERTIES`, `EXPAND_OBJECT`, or `EXPAND_FULL`.
- Produces `AsslMetadataSerializer.serialize(ManagedModel, ManagedDiscoveryRequest) -> String` using canonical namespace `http://schemas.microsoft.com/analysisservices/2003/engine`.
- Produces `ManagedDiscoveryService.discover(SecurityContext, ManagedDiscoveryRequest) -> String`, enforcing Server Administrator, Database Administer, or ReadDefinition.
- `ManagedDiscoveryXmlaWriter` writes the standard one-row `DISCOVER_XML_METADATA` rowset and filters managed Cube/MeasureGroup/Measure projections to public objects.

**Acceptance criteria:**

- Managed discovery is sourced from PostgreSQL public records, deterministic, namespace-correct, expansion-correct, and round-trippable through the supported parser.
- It never exposes encrypted/plain secrets, migration rows, change internals, generated Mondrian XML, internal backing Cube identifiers, or generated Mondrian grant containers.
- It emits standard Role/Members, DatabasePermission, CubePermission, DimensionPermission, CubeDimensionPermission, AttributePermission, and DimensionAttribute shapes.
- External catalog compatibility retains inherited raw-catalog behavior; authorization/mode cannot cross from one authority to the other.

- [ ] **Step 1: Write red serializer and expansion tests**

Cover all four expansion modes at Database, Cube, Dimension, Role, and permission targets; canonical namespace/order; stable ASSL IDs; public Cube/MeasureGroup/Measure shape; fixed Administrators Role; static member permissions/VisualTotals; and secret/internal-field omission.

- [ ] **Step 2: Write red authorization and XMLA rowset tests**

Cover Server Administrator, Administer, ReadDefinition, denied subject, wrong issuer, malformed/missing DatabaseID, unsupported target, managed/external mode separation, and exact one-row METADATA response. Add MDSCHEMA_CUBES/MEASURES/MEASUREGROUPS tests proving backing Cubes never appear.

- [ ] **Step 3: Run focused tests and prove red**

```bash
phase3_mvn -pl server -am \
  -Dtest=AsslMetadataSerializerTest,ManagedDiscoveryServiceTest,ManagedDiscoveryXmlaWriterTest,SecuredXmlaHandlerTest,XmlaRequestAuthorizationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

- [ ] **Step 4: Implement canonical ASSL serialization**

Use an XML stream writer with fixed namespace and deterministic parent/child ordering. Apply expansion before serialization. Serialize only supported public records and standard security objects; use object IDs for references and never serialize runtime backing identifiers.

- [ ] **Step 5: Intercept managed discovery at the secured server layer**

In `SecuredXmlaHandler.process`, detect managed `DISCOVER_XML_METADATA`, validate restrictions/properties, authorize through the operational service, and write the response without entering inherited file-reading rowset code. Delegate external compatibility discovery and all unrelated rowsets unchanged. Keep provider-level Phase 2 classification intact.

- [ ] **Step 6: Suppress backing objects from managed rowsets**

First test whether existing visibility flags plus public VirtualCube projection satisfy all three rowsets. If they do, retain that minimal mechanism. If not, filter the managed server response through the public-cube registry; do not alter Mondrian core or external catalogs.

- [ ] **Step 7: Turn focused tests green and run wider tests**

```bash
phase3_mvn -pl server -am \
  -Dtest=AsslMetadataSerializerTest,ManagedDiscoveryServiceTest,ManagedDiscoveryXmlaWriterTest,SecuredXmlaHandlerTest,XmlaRequestAuthorizationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
phase3_mvn -pl server -am test
```

- [ ] **Step 8: Review and commit Task 10**

Review ASSL compatibility, expansion semantics, authorization, secret/internal suppression, managed/external separation, no core change, and issue #51 scope.

```bash
git add -- server/src/main/java/org/cubitus/server/xmla \
  server/src/test/java/org/cubitus/server/xmla \
  server/src/main/java/org/cubitus/server/security/SecuredXmlaHandler.java \
  server/src/main/java/org/cubitus/server/security/XmlaRequestAuthorization.java \
  server/src/test/java/org/cubitus/server/security/SecuredXmlaHandlerTest.java \
  server/src/test/java/org/cubitus/server/security/XmlaRequestAuthorizationTest.java
git commit -m "feat: add managed ASSL metadata discovery (#51)"
```

### Task 11: Verify End-to-End XMLA DDL Administration (#52)

**Files:**

- Create the Task 11 files listed in the File Map.
- Modify: `compose.hello-world.yaml` only if required to select external catalog compatibility mode explicitly.
- Modify: `server/src/test/scripts/{verify-container.sh,verify-hello-world.sh,verify-security.sh}` only for explicit mode/service/secret selection required by the new default topology.
- Modify: `server/src/test/scripts/verify-war.sh` only if runtime inventory or migration-resource checks require positive assertions; do not weaken existing checks.
- Modify: `docs/docker-xmla-server.md`
- Modify: `README.md`

**Interfaces:**

- Produces `verify-managed-ddl.sh` as the single checked-teardown managed Phase 3 acceptance orchestrator.
- Produces `verify-managed-ddl-response.py` using Python standard-library XML/JSON/Decimal parsing for structural SOAP/ASSL/XMLA assertions.
- Produces credential-free deterministic SQL, XMLA/ASSL templates, expected JSON, and public security fixtures under `server/src/test/resources/managed/`; all passwords, master keys, bearer tokens, rendered requests, responses, and logs remain under one mode-0700 `/tmp` root.

**Acceptance criteria:**

- A clean build/migration/bootstrap creates a durable managed environment with metadata PostgreSQL internal-only, persistent across controlled restart, exact image/resources, and localhost-only Cubitus/Keycloak endpoints.
- Raw bearer-authenticated XMLA proves incremental authoring and full-subtree Create; Create/AllowOverwrite; Alter/AllowCreate/ObjectExpansion; Delete/dependency rollback; DataSource offline persistence and explicit test; DSV restrictions; public Cube/MeasureGroups; roles/permissions; transaction/version/change records; publication; discovery; security revocation; and backing-Cube rejection.
- Phase 0.5 external configured OLAP, Phase 1 static/degraded acceptance, and Phase 2 authentication/authorization/session/JWK acceptance still pass independently.
- Cleanup proves no disposable containers, networks, volumes, credentials, keys, tokens, rendered configs, response files, logs, or temporary directories remain; product/durability checks use an explicitly disposable project volume and never touch unrelated projects.

- [ ] **Step 1: Add fixture-contract and response-parser tests first**

Create unit/static tests that reject committed credentials, noncanonical namespaces, missing expected stable IDs, arbitrary Named Query/calculation content, dynamic security expressions, exposed backing names, and incomplete cleanup inventory. Add parser tests for successful responses and every expected SOAP fault category.

- [ ] **Step 2: Run fixture/parser checks and prove red**

```bash
python3 -B server/src/test/scripts/test_verify_managed_ddl_response.py
bash -n server/src/test/scripts/verify-managed-ddl.sh
```

Expected: missing fixtures/orchestrator/parser cause red before containers start.

- [ ] **Step 3: Implement disposable secret/config generation and checked teardown**

Generate independent metadata DB, Keycloak DB, bootstrap admin, permanent Cubitus admin, warehouse, managed DataSource, and AES master-key secrets. Validate the temp root and file modes, never enable shell tracing, redact all diagnostics, use a unique Compose project, trap success/failure/signals, and verify project-labeled containers/networks/volumes plus temp paths are gone after `down --volumes --remove-orphans`.

- [ ] **Step 4: Implement the managed acceptance sequence**

Use bounded health/readiness polling and authoritative `docker compose port` mappings. Exercise, in order: migrations; bootstrap idempotency; empty Database; incremental source/DSV/dimension/cube/security authoring; full-subtree deployment; optional connection test; queryable generation; DISCOVER_XML_METADATA expansions; public rowsets; MDX; AllowOverwrite/AllowCreate/Delete; rollback; restart persistence; N/N+1 session behavior; security-version revocation; fixed Administrators membership protection; unsupported objects/dynamic security/Named Query faults; and no direct backing-Cube MDX.

- [ ] **Step 5: Prove exact managed runtime results**

Use the deterministic Widget/Gadget warehouse totals from Phase 0.5. Assert public Cube/MeasureGroup/Measure structure, correct members/cells/Decimals, encrypted credential rows with no plaintext, model/object/security version increments, MetadataChange kind/reference rows, old session ordinary-generation pinning, new connection current generation, revoked next-request denial, and canonical ASSL discovery without secrets/internal XML.

- [ ] **Step 6: Update compatibility regressions minimally**

Set `CUBITUS_METADATA_MODE=external` and the exact service selection needed by degraded, Hello-World, and Phase 2 security scripts. Do not merge the acceptance paths, remove assertions, publish PostgreSQL, alter existing fixtures, or disturb unrelated containers. Preserve collision-safe localhost ports.

- [ ] **Step 7: Update operator documentation**

Document managed default topology, required secret files, metadata versus ROLAP PostgreSQL, migrations/upgrades, durable Keycloak identity storage, external catalog compatibility mode, localhost/internal ports, optional DataSource connection testing, versions/publication/security revocation, backup ownership, and all Phase 3 exclusions. Keep README concise and link to the operator document.

- [ ] **Step 8: Run the full isolated Maven/WAR/static suite**

```bash
phase3_mvn -pl server -am clean package
server/src/test/scripts/verify-war.sh
server/src/test/scripts/verify-compose-config.sh
```

Expected: all tests pass; report actual test/failure/error/skip counts and exact runtime JAR inventory. No new runtime library is expected.

- [ ] **Step 9: Run clean container regressions and managed acceptance**

```bash
BUILDX_BUILDER=cubitus-nexus CUBITUS_HOST_PORT=18080 \
  bash server/src/test/scripts/verify-container.sh
BUILDX_BUILDER=cubitus-nexus \
  bash server/src/test/scripts/verify-hello-world.sh
BUILDX_BUILDER=cubitus-nexus \
  bash server/src/test/scripts/verify-security.sh
BUILDX_BUILDER=cubitus-nexus \
  bash server/src/test/scripts/verify-managed-ddl.sh
```

Choose other free localhost ports rather than stopping their owners. Preserve canonical image references and clean `--pull --no-cache` where the existing verifier requires them. If Nexus is unavailable, report the environmental blocker; do not edit repository image references.

- [ ] **Step 10: Prove cleanup and repository hygiene**

After every script, query project labels for containers/networks/volumes and assert the script's temp root is absent. Scan tracked/untracked changes for credentials, keys, tokens, rendered requests/responses, logs, `.env`, database files, or ownership artifacts. Confirm `.vscode/`, `docs/architecture/`, master, unrelated containers, and Maven user configuration were untouched.

- [ ] **Step 11: Perform whole-branch review**

Review the implementation branch against the approved plan base for full spec/issue coverage, SSAS wire compatibility, no new Mondrian concepts, no arbitrary SQL/dynamic security, transaction/version correctness, immediate revocation, secret handling, default topology, managed/external separation, documentation accuracy, and regression evidence. Resolve all Critical/Important findings and rerun affected verification.

- [ ] **Step 12: Commit Task 11**

```bash
git add -- compose.managed-acceptance.yaml compose.hello-world.yaml \
  server/src/test/resources/managed \
  server/src/test/scripts/verify-managed-ddl.sh \
  server/src/test/scripts/verify-managed-ddl-response.py \
  server/src/test/scripts/test_verify_managed_ddl_response.py \
  server/src/test/scripts/verify-container.sh \
  server/src/test/scripts/verify-hello-world.sh \
  server/src/test/scripts/verify-security.sh \
  server/src/test/scripts/verify-war.sh \
  docs/docker-xmla-server.md README.md
git commit -m "test: verify end-to-end XMLA DDL administration (#52)"
```

## Final Verification and Handoff

- [ ] Run `git diff --check <approved-plan-base>..HEAD` and confirm no unexpected/untracked generated artifacts.
- [ ] Run `git log --oneline --decorate <approved-plan-base>..HEAD` and map exactly one focused implementation commit to each issue #42–#52.
- [ ] Confirm `mondrian/**` is unchanged unless the separately approved backing-Cube contingency was triggered with documented red evidence and review.
- [ ] Confirm no push, PR, merge, issue closure, or project-status completion occurs before explicit publication approval.

Recommended execution is `superpowers:subagent-driven-development`: the eleven issue-sized tasks have explicit contracts and meaningful review gates, while Tasks 2–5 can proceed in parallel only after Task 1 stabilizes their shared database interfaces. Each implementer receives this plan and the approved spec; each task gets requirements and code-quality review before the next dependent task starts, followed by one whole-branch review after Task 11.

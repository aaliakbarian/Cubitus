# Docker XMLA server operations

The Docker Compose application runs the Cubitus XMLA web application on Tomcat
10.1 and Java 17. Its product/default mode uses PostgreSQL as the authoritative
managed metadata store. The earlier `datasources.xml` plus external Mondrian
catalog path remains an explicit, read-only compatibility mode for inherited
and acceptance regressions.

## Build

Build from a clean, freshly pulled pair of builder and runtime images:

```bash
docker compose build --pull --no-cache
```

## Start and logs

The default stack starts Cubitus and its internal metadata PostgreSQL. Before
startup, create these operator-owned files outside the repository:

- metadata PostgreSQL password;
- metadata AES-GCM master key, exactly `v<positive-version>:<canonical-base64-32-byte-key>`;
- permanent bootstrap Cubitus administrator password;
- temporary Keycloak bootstrap administrator password.

For a clean local development volume, the permanent administrator must first be
provisioned through the `security` profile. Also create the profile's Keycloak
database password and deterministic test-user password files, then point Compose
at every file without placing values in a committed `.env`:

```bash
export CUBITUS_METADATA_PASSWORD_FILE=/srv/cubitus/secrets/metadata-password
export CUBITUS_METADATA_MASTER_KEY_FILE=/srv/cubitus/secrets/metadata-master-key
export CUBITUS_BOOTSTRAP_PASSWORD_FILE=/srv/cubitus/secrets/bootstrap-user-password
export CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE=/srv/cubitus/secrets/keycloak-admin-password
export CUBITUS_KEYCLOAK_DB_PASSWORD_FILE=/srv/cubitus/secrets/keycloak-db-password
export CUBITUS_TEST_SUBJECT_A_PASSWORD_FILE=/srv/cubitus/secrets/subject-a-password
export CUBITUS_TEST_SUBJECT_B_PASSWORD_FILE=/srv/cubitus/secrets/subject-b-password
export CUBITUS_TEST_SUBJECT_C_PASSWORD_FILE=/srv/cubitus/secrets/subject-c-password
export CUBITUS_TEST_SUBJECT_D_PASSWORD_FILE=/srv/cubitus/secrets/subject-d-password
docker compose --profile security up -d
```

On later starts, an already persisted bootstrap administrator is not silently
replaced from changed bootstrap settings. The default topology can use an
operator-provided production Keycloak URI instead of the development profile;
`docker compose up -d` still starts only Cubitus and metadata PostgreSQL.
Because the base Compose file contains development issuer, JWKS, realm, and
admin endpoint settings, production deployments must replace those values in
an operator Compose override rather than relying on the development defaults.

The master-key file must be a regular, non-symlink file with mode `0400`, owned
so runtime UID `10001` can read it. Every other file-backed secret consumed by
Cubitus must likewise be readable by UID `10001`; Keycloak secret files must be
readable by its runtime UID `1000`. Prefer separate owner-only copies when two
services need the same value instead of making one file broadly readable.
Password files must not be passed in command-line arguments or committed.
Metadata PostgreSQL is project-internal, has no published host port, uses the
durable `metadata-data` volume, and must not be confused with a ROLAP warehouse.
Cubitus waits for its native `pg_isready` healthcheck before managed startup.

```bash
docker compose up -d
```

The host port defaults to `8080` when `CUBITUS_HOST_PORT` is unset or empty.
Choose another free host port when needed:

```bash
CUBITUS_HOST_PORT=18080 docker compose up
```

Compose binds only `127.0.0.1`; Cubitus always listens on container port
`8080`. From Windows 11, use `http://localhost:<host-port>`. If the selected
host port is occupied, select another Cubitus port. Never stop, restart, or
reconfigure unrelated products or their processes to free it.

Follow its logs with:

```bash
docker compose logs -f cubitus
```

Managed XMLA DDL publishes new compiled model generations without requiring a
physical schema file. External catalog compatibility files still require a
container restart; hot reload of those files is not supported.

## Default endpoints

Compose publishes the service on the local host only:

- Health: `http://127.0.0.1:8080/health`
- XMLA: `http://127.0.0.1:8080/xmla`

Replace `8080` in these URLs with the selected host port when using
`CUBITUS_HOST_PORT`.

`GET /health` is an application-liveness check. It returns HTTP 200 with a
plain-text `OK` body whether or not datasource configuration is available. It
does not check a datasource, catalog, or database connection.

All `POST /xmla` requests require a valid OIDC bearer token. A missing,
malformed, expired, incorrectly signed, wrong-issuer, wrong-audience, or
disallowed-algorithm token returns HTTP 401 with a `WWW-Authenticate: Bearer`
challenge. `GET /health` remains public liveness and never performs OIDC or
datasource readiness work.

In external catalog compatibility mode, missing or unreadable datasource
configuration leaves the application in controlled degraded mode. An
authenticated `POST /xmla` reaches the existing HTTP 503 response with the
plain-text body:

```text
Cubitus XMLA service is unavailable: datasource configuration is missing or unreadable.
```

## External catalog compatibility mode

The following configuration applies only when `CUBITUS_METADATA_MODE=external`.
It is not a second managed metadata source, cannot be administered by Phase 3
DDL, and must not compete with PostgreSQL-managed database names.

The server uses the first nonblank datasource path in this precedence order:

1. JVM system property `cubitus.datasources`
2. Environment variable `CUBITUS_DATASOURCES`
3. Default path `/opt/cubitus/config/datasources.xml`

The first nonblank value selects a filesystem path regardless of whether that
path is available. For configured operation, the selected path must identify a
readable regular file; otherwise, the XMLA endpoint stays in degraded mode. An
unreadable higher-precedence value does not fall through to a lower-precedence
value or the default. The server normalizes an available selected path and
converts it to a file URI before passing it to Mondrian.

The image contains no datasource or catalog configuration. Keep operator-owned
files outside the repository and Docker build context, and mount them read-only
under `/opt/cubitus/config`. For example, an operator can add a local Compose
override with mounts shaped like these:

```yaml
services:
  cubitus:
    environment:
      CUBITUS_METADATA_MODE: external
      CUBITUS_DATASOURCES: /opt/cubitus/config/datasources.xml
    volumes:
      - /srv/cubitus/config/datasources.xml:/opt/cubitus/config/datasources.xml:ro
      - /srv/cubitus/config/catalogs:/opt/cubitus/config/catalogs:ro
```

Catalog definitions should use normalized file URIs for externally mounted
catalog XML, such as `file:/opt/cubitus/config/catalogs/Sales.xml`. Do not put
credentials in catalog XML.

## External catalog Compose secret

If the datasource file contains credentials, treat the complete file as an
operator-managed secret. Do not commit it, put it in the repository or Docker
build context, copy it into an image, print it in logs, or translate its values
into JVM command-line properties.

An operator-owned file outside the repository can be mounted as a Compose
secret, with `CUBITUS_DATASOURCES` pointing to the mounted path:

```yaml
services:
  cubitus:
    environment:
      CUBITUS_DATASOURCES: /run/secrets/cubitus_datasources
    secrets:
      - cubitus_datasources

secrets:
  cubitus_datasources:
    file: /srv/cubitus/secrets/datasources.xml
```

File-backed Compose secrets are bind mounts, so requested ownership or mode
remapping may not be honored. Ensure the mounted file is readable but not
writable by the container's numeric runtime identity, UID and GID
`10001:10001`.

## OIDC authentication and Mondrian authorization

The default `127.0.0.1:8080` publication is intentionally localhost-only and
there is no TLS termination in Cubitus. Do not expose it directly to untrusted
networks. Configure the bearer validator with these JVM properties or
environment variables; JVM properties take precedence:

| JVM property | Environment variable | Meaning |
| --- | --- | --- |
| `cubitus.oidc.issuer` | `CUBITUS_OIDC_ISSUER` | Exact trusted token issuer |
| `cubitus.oidc.audience` | `CUBITUS_OIDC_AUDIENCE` | Required token audience |
| `cubitus.oidc.jwsAlgorithms` | `CUBITUS_OIDC_JWS_ALGORITHMS` | Explicit comma-separated asymmetric JWS allowlist |
| `cubitus.oidc.jwksUri` | `CUBITUS_OIDC_JWKS_URI` | Optional internal JWK retrieval URI; issuer validation is unchanged |

Authentication is lazy: Cubitus starts and `/health` remains usable while the
issuer is unavailable. Nimbus caches known JWKs for a bounded period, so an
already known key can continue to validate during a short outage. An unknown
key triggers a bounded refresh and fails closed when refresh is unavailable.
Restart Cubitus after changing OIDC settings or external-catalog role
membership. PostgreSQL-managed security changes increment `security_version`
and are re-resolved no later than the next bearer-authenticated request; an old
XMLA SessionId never preserves revoked access.

The validated token subject is matched exactly and case-sensitively against
Mondrian `<RoleMember name="...">` entries in the selected catalog. Leading or
trailing subject whitespace is invalid. Token roles, client roles, realm roles,
groups, usernames, email addresses, and display names do not grant OLAP access.
All matching Mondrian roles apply additively; clients cannot select an active
role. There is no schema `defaultRole`, root, or full-access fallback.

Authenticated provider-global `DISCOVER_PROPERTIES` and
`DBSCHEMA_PROVIDER_TYPES` do not require catalog membership. Catalog-scoped
metadata, Discover, and Execute require applicable catalog membership.
`MDSCHEMA_PROPERTIES` is catalog-scoped and requires exactly one valid
`CATALOG_NAME` restriction. A valid
identity with no applicable role receives HTTP 403 plus an XMLA access-denied
SOAP Fault. Missing, malformed, conflicting, or unknown mandatory XMLA catalog
input remains a normal XMLA client/protocol fault rather than 401 or 403.
SOAP UsernameToken credentials and request JDBC credentials are rejected; they
cannot authenticate a user, select a role, or replace configured datasource
credentials. BeginSession, Session, and EndSession remain standard XMLA, but
every HTTP request in the exchange must carry a bearer token.

## Optional Keycloak development profile

The default `docker compose up` starts Cubitus and metadata PostgreSQL. The
optional `security` profile also starts exact image
`quay.io/keycloak/keycloak:26.8.2` in `start-dev --import-realm` mode and its
separate PostgreSQL database:

```bash
server/src/test/scripts/verify-security.sh
```

That verifier is the supported generated-credential path. For manual profile
startup, securely provide the file-backed variables shown in **Start and logs**
before running `KEYCLOAK_HOST_PORT=18081 docker compose --profile security up
-d`. The profile-specific variables are:

- `KC_BOOTSTRAP_ADMIN_USERNAME`
- `CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE`
- `CUBITUS_KEYCLOAK_DB_PASSWORD_FILE`
- `CUBITUS_TEST_SUBJECT_A_PASSWORD_FILE`
- `CUBITUS_TEST_SUBJECT_B_PASSWORD_FILE`
- `CUBITUS_TEST_SUBJECT_C_PASSWORD_FILE`
- `CUBITUS_TEST_SUBJECT_D_PASSWORD_FILE`

`KEYCLOAK_HOST_PORT` defaults to `18081`; the mapping remains
`127.0.0.1:<host-port>:8080`. Keycloak management port `9000` and any future
internal infrastructure remain unexposed. Keycloak has a 1 GiB development
memory budget and its PostgreSQL has a 512 MiB budget. Neither has a global
container/network name, and Keycloak does not become a normal Cubitus startup
dependency. `start-dev` and the committed
credential-free realm/client/users are development and acceptance aids only;
production must use a production Keycloak deployment and secret lifecycle.

The realm fixture contains no credential values. The `security` profile also
starts a separate internal `keycloak-postgres` service and durable
`keycloak-data` volume. Its database/user and durability boundary remain
independent from Cubitus managed metadata even though both services use the
same exact PostgreSQL image. Do not commit the required
temporary values or a credential-bearing `.env`, and unset manually exported
values after teardown. `verify-security.sh` generates them per run, stores responses and configuration
under a mode-0700 temporary directory, redacts diagnostics, and removes all
credentials, tokens, project containers, network, volume, logs, and responses
through checked teardown.

## Platform conventions

Use Docker and Compose for project-specific infrastructure when practical,
instead of installing services directly in WSL. The default stack uses the
implicit project-scoped network and has no global container or network names.
Its approved durable volumes are `metadata-data` and, with the security profile,
`keycloak-data`. Avoid unnecessary WSL-wide mutable state.

Internal services remain unexposed unless direct host access is required;
APIs and UIs needing manual inspection use only necessary localhost publications.
Keycloak is available only through the explicit development profile. Metadata
PostgreSQL is a real managed-runtime dependency; the ROLAP acceptance warehouse
is not. Later services arrive only with the phases that consume them.

`/health` is liveness only. Later services receive appropriate service-native
healthchecks when needed, and healthy-service dependencies must reflect real
runtime dependencies. The current service has no invented CPU or memory limits
and no restart policy. Later resource-heavy services need workload-based budgets;
restart policies are chosen deliberately for the target environment. The 512 MiB
metadata PostgreSQL limit is an explicit development budget, not a universal
production sizing recommendation.

External images use precise tags, never `latest` or floating major-only or
major/minor-only tags. Digest pinning is not required in this phase; version
changes are deliberate and reviewed. Add persistent volumes only for approved
services with durable state and defined creation, retention, migration, backup,
and teardown policies. Operators own backup and restore of `metadata-data` and
must back it up before software upgrades. Ordered, checksummed SQL migrations run
under a PostgreSQL advisory lock at managed startup; they are product upgrade
infrastructure, not customer OLAP model history. The Hello-World data volume is
disposable test-only infrastructure. Test cleanup removes its containers,
network, volume, temporary
configuration, credentials, logs, and responses on success or failure.

## Managed metadata, publication, and JDBC sources

PostgreSQL stores stable management IDs, definitions, operational permissions,
encrypted JDBC credentials, database `model_version` and `security_version`,
major-object definition versions, and structured metadata changes. Managed
definitions compile to ordinary Mondrian catalog content in memory; Mondrian
does not query Cubitus metadata tables and no generated schema file is required.
A committed DDL transaction publishes a version-sensitive generation for new
connections. Existing sessions may remain pinned to an older ordinary model
generation, while security changes are enforced on their next authenticated
request (or the session is invalidated when it cannot be safely rebound).

Managed JDBC credentials use AES-GCM with a unique nonce and associated data;
only ciphertext, algorithm/format version, key version, and credential identity
metadata are stored in PostgreSQL. Public metadata and discovery omit secrets,
JDBC credentials, and internal backing-cube identities. Phase 3 ROLAP permits
exactly one executable DataSource per queryable managed Database and provides no
cross-source federation. `Create` and `Alter` validate definitions offline: a
warehouse need not be reachable for metadata to commit. Live connection testing
is an explicit internal `DataSourceConnectionTester` operation for acceptance
and future management clients, not an XMLA DDL command.

Managed static `AllowedSet`/`DeniedSet` grants are compiled to native Mondrian
member grants. Supported managed catalogs use request-fresh native schemas and
role-aware readers (`UseSchemaPool=false` only for that managed static-grant
path) so changed source members are re-resolved for each request. A missing
allowed member grants no access. A missing denied member conservatively excludes
that affected role; if no safe applicable role remains, the request receives
HTTP 403. Persisted grants are not rewritten, and the runtime does not enable a
global `IgnoreInvalidMembers`. This safety model costs repeated schema/member
loading and does not promise an arbitrary concurrent warehouse transaction
snapshot. Ordinary compiled-model generation pinning remains a separate concern.

## Verification

Check the default and alternate Compose configuration without starting services:

```bash
server/src/test/scripts/verify-compose-config.sh
```

This static check requires Bash, Docker Compose, Python 3, and standard POSIX
utilities. It creates no Docker resources.

Run the independent degraded container acceptance with Docker, Docker Compose,
curl, Bash, and standard utilities available:

```bash
server/src/test/scripts/verify-container.sh
CUBITUS_HOST_PORT=18080 server/src/test/scripts/verify-container.sh
```

It uses `8080` by default or the explicitly selected free port, reports the
inspected endpoint, and verifies public `/health` HTTP 200 plus unauthenticated
`/xmla` HTTP 401 with a Bearer challenge. The configured security verifier
separately proves that a valid bearer reaches controlled degraded HTTP 503.
It uses `grep` and does not require ripgrep. An
occupied port fails before setup; choose another port.

## Hello-World OLAP validation

Run the configured end-to-end compatibility acceptance from the repository root
with Docker, Docker Compose, curl, Python 3, and standard utilities available:

```bash
server/src/test/scripts/verify-hello-world.sh
```

This compatibility command delegates to the same security orchestrator in
Hello-World-only mode and therefore uses a real bearer-authenticated subject C.
It selects collision-safe localhost ports for both Cubitus and Keycloak. To
select them explicitly, set `CUBITUS_HOST_PORT` and `KEYCLOAK_HOST_PORT` to two
different free ports. Occupied explicit ports fail clearly without disturbing
their owners. Use the authoritative localhost endpoints printed after Compose
confirms the mappings; Cubitus still listens on container port 8080.

The committed `compose.hello-world.yaml` test override replaces only the test
host mapping and adds internal PostgreSQL `postgres:17.11-alpine3.24`, with no
host-published database port. It remains separate from the default stack.
pgJDBC `42.7.14` is a server runtime dependency packaged in the WAR.

Each run generates a password and credential-bearing datasource configuration
in a temporary directory outside the repository, mounts the configuration and
catalog read-only, and removes the directory, responses, logs, containers,
network, and data volume through checked teardown on success, failure, or
interruption. No credential-bearing fixture is committed.

The real `/xmla` endpoint must return HTTP 200 without a SOAP Fault for HelloWorld
`MDSCHEMA_MEMBERS`, discovering exactly `[Product].[Widget]` and
`[Product].[Gadget]` at `[Product].[Product]`. Multidimensional MDX EXECUTE against
the `Sales` cube must return exactly `Sales Amount` and `Quantity` for these
three Product members:

| Product member | Sales Amount | Quantity |
| --- | ---: | ---: |
| All Products | 85.00 | 12 |
| Widget | 25.00 | 5 |
| Gadget | 60.00 | 7 |

Structural XML validation checks all six raw cell values with Decimal arithmetic,
independently of tuple order and formatted values. This proves configured
catalog loading, JDBC connectivity, relational aggregation, and XMLA/MDX results.
`/health` remains an application-liveness check.

The configured and degraded verifiers remain independent.
The disposable warehouse is test infrastructure, not production topology or the
Cubitus metadata architecture.

## Security acceptance

Run the complete Phase 2 matrix with:

```bash
server/src/test/scripts/verify-security.sh
```

It uses real Keycloak tokens and the real deployed `/xmla` servlet to prove
401 authentication failures, provider-global metadata for an authenticated
zero-membership subject, catalog/data 403 faults, Widget-only and Gadget-only
Mondrian grants, additive union totals, SOAP credential and client-role
rejection, bearer-authenticated sessions, cached-known-key outage behavior,
unknown-key fail-closed refresh, deployed pgJDBC/Nimbus/license inventory, and
the original exact `85.00/12`, `25.00/5`, and `60.00/7` warehouse results.
Responses are parsed structurally with Python standard-library XML and Decimal;
numeric XML fragments are never accepted by grep. All waits are bounded and all
resources and temporary credentials are removed on success, failure, or signal.

## Managed XMLA DDL acceptance

Run the Phase 3 managed-mode acceptance from the repository root:

```bash
server/src/test/scripts/verify-managed-ddl.sh
```

It generates all credentials and its AES-GCM master key beneath one mode-0700
temporary root, selects collision-safe localhost ports, builds with `--pull
--no-cache`, and checks the strict mode-0400 master-key mount as UID 10001. The
acceptance covers clean migrations, idempotent bootstrap, incremental and
full-subtree `Create`/`Alter`/`Delete`, rollback faults, four
`DISCOVER_XML_METADATA` expansions, public Cube/MeasureGroup/Measure discovery,
operational permissions, immutable Administrators bootstrap membership, static
Allowed/Denied grants, hidden generated backing cubes, model generation pinning,
next-request security revocation, sessions, offline DataSource persistence,
encrypted-at-rest credentials, restart durability, and exact role-specific MDX
cells. Responses are parsed structurally; neither secrets nor internal adapter
identities are accepted in public metadata. Checked teardown removes project
containers, networks, volumes, generated credentials/configuration, tokens,
responses, logs, and the temporary root on success, failure, or signal.

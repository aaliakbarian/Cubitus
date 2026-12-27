# Cubitus

Cubitus is a general-purpose OLAP server derived from
[Pentaho Mondrian](https://github.com/pentaho/mondrian). It combines Mondrian's
MDX and relational OLAP engine with containerized deployment, authenticated XMLA
access, and PostgreSQL-backed managed analytical models.

The project is under active development. Phases 0 through 3 are complete;
Phase 4, **Cubitus OLAP Studio & REST API**, has an approved architecture and
Studio design, with subsequent feasibility and scope refinements; production
implementation has not started.
The Phase 0–3 foundation has historical local acceptance evidence. The Phase 4
targets below are not available in the current server or verified by that evidence.

## Available today

- Java 17 / Tomcat XMLA server with MDX queries and multidimensional results.
- PostgreSQL-authoritative managed metadata, stable object identities,
  transactional publication, runtime model generations, and upgrade migrations.
- A supported standard XMLA/ASSL `Create`, `Alter`, `Delete`, and metadata
  discovery subset; incremental authoring and atomic full-database deployment.
- Managed JDBC DataSources with encrypted credentials, restricted
  DataSourceViews, dimensions, hierarchies, levels, cubes, measures, and roles.
- Keycloak/OIDC bearer authentication, exact identity membership, native
  Mondrian grants and additive role union, plus separate operational permissions.
- Non-root Docker runtime, configurable localhost-only ports, and independent
  acceptance coverage for managed models and external-catalog compatibility.

This is not full SSAS/ASSL compatibility. Current ROLAP models use one executable
JDBC DataSource per managed database; there is no cross-source federation.
Processing, MOLAP providers, REST, and the browser Studio are not implemented.

## Architecture

```text
XMLA -> Bearer authentication -> Cubitus services -> Mondrian -> JDBC -> warehouse
                                      |                ^
                             PostgreSQL metadata       |
                                      |                |
                             Model compiler -----------+
```

One managed Database produces one catalog/schema. A public Cube maps to a
Mondrian VirtualCube; each MeasureGroup maps to an internal backing cube that
is not a public query target. Metadata PostgreSQL is distinct from a warehouse.
Keycloak authenticates identities; Cubitus and Mondrian authorize operations
and OLAP data access. Tokens' roles/groups do not grant OLAP permissions.

See the [architecture overview](docs/architecture/overview.md) for implemented
boundaries and the separately labelled target architecture.

## Repository modules

- `mondrian`: inherited query engine, retaining its existing Java packages.
- `server`: Cubitus HTTP application, security, metadata, model compiler, and WAR.
- `workbench`: inherited desktop schema tooling, outside the active reactor;
  it is not the planned browser-based Cubitus OLAP Studio.

## Building

Requirements:

- JDK 17
- Maven 3.8 or newer

Build the default reactor from the repository root:

```bash
mvn clean package
```

The default reactor builds the two modules `mondrian` and `server`. To build
only the core Mondrian engine, run:

```bash
mvn -pl mondrian clean package
```

Workbench and assemblies are outside the default reactor. The inherited
integration-test/FoodMart/CmdRunner workflows are not activated by this build.
The repository has separate committed container acceptance scripts; see the
operator guide rather than treating the package build as end-to-end acceptance.

For reproducible host verification, use a disposable Maven user home and local
repository so unrelated user settings do not affect resolution. Do not copy
host Maven configuration into the Docker builder. No host database installation
is required for the container acceptance paths.

## Docker XMLA server

The `server` module can be built and run as a localhost-only Docker Compose
service. The default managed topology is Cubitus plus its internal PostgreSQL
metadata store; PostgreSQL has no host-published port. Cubitus remains reachable
from Windows through the configurable localhost-only `CUBITUS_HOST_PORT`.
Operator-created password and metadata-master-key files stay outside Git and are
mounted through Compose secrets. The optional `security` profile adds Keycloak
and its separate durable PostgreSQL database; Keycloak's development endpoint is
also localhost-only. External `datasources.xml` and Mondrian catalogs remain a
read-only compatibility mode used by inherited and acceptance regressions, not a
second managed metadata source.

See the [Docker XMLA server operator guide](docs/docker-xmla-server.md) for the
required secret files, managed startup, migrations and backup responsibilities,
external-catalog compatibility mode, bearer/OIDC configuration, endpoints, and
checked verification commands.

The first managed startup requires external secret files and administrator
bootstrap through a configured Keycloak deployment. `docker compose up` alone
is not a zero-configuration bootstrap command. Follow the operator guide before
starting services. The development Keycloak profile is not production guidance.

`GET /health` is public liveness, not warehouse or identity-provider readiness.
Every `/xmla` request requires bearer authentication. Do not expose the current
development HTTP publication directly to untrusted networks.

## Roadmap

The [public roadmap](docs/roadmap.md) lists all phases, dependencies, tracking
issues, and milestones. Approved future work includes:

- Phase 4: Jersey REST in the existing Java 17/Tomcat WAR and a responsive
  React/TypeScript Studio behind standard Nginx, sharing XMLA services and native
  authorization. Approved targets include directed DSV relationships,
  mixed-granularity Measure Groups, recoverable
  browser-local drafts, selected atomic publication, managed/external Keycloak
  deployment profiles, typed CellSets, XMLA editing/export, OpenAPI and Swagger UI
  with initial developer documentation. Isolated native feasibility is not
  production acceptance. Parent-child authoring and metadata design are retained,
  while managed execution remains deferred until all correctness, authorization
  and recursive-data-safety gates are satisfied. Shared native member browsing
  includes separately authorized standalone dimensions and public cube usages,
  with explicit completeness and the approved configurable collection limit.
  Correctness of all six existing stored aggregators remains a Phase 4 requirement;
  isolated stored-Sum evidence does not establish general aggregation support.
- Phase 5: semantic model translations; Phase 23 separately adds data-driven
  member captions and localized member sorting.
- Phases 6–11: metadata runtime/cache management, generic JDBC ROLAP, Redis
  caching, ROLAP management, Account dimensions, general semiadditive measure
  aggregation in Phase 10, and selected MDX/XMLA extensions.
- Phases 12–16: a MOLAP provider SPI, StarRocks/ClickHouse/Citus providers, and
  XMLA processing.
- Phase 16.5: bounded SSAS model migration services and repeatable
  Multidimensional compatibility comparisons; Phase 17 adds their Studio
  wizard, administration/processing UI, full application localization, and RTL.
- Phases 18–21: external/hybrid security, distributed processing, optimization,
  and ROLAP/MOLAP semantic equivalence validation.
- Phase 22: product model history and source control, separate from the
  runtime version counters already used for publication correctness.

These are roadmap commitments, not claims about current runtime capabilities.

## Documentation

- [Roadmap and phase tracking](docs/roadmap.md)
- [Current and target architecture](docs/architecture/overview.md)
- [Docker/XMLA operations and verification](docs/docker-xmla-server.md)
- [Historical approved designs](docs/superpowers/specs/)
- [Historical implementation plans](docs/superpowers/plans/)

Historical specifications describe their own baselines. Current capabilities
must be checked against merged code and current operator documentation.

## Upstream attribution and licensing

Cubitus is derived from Pentaho Mondrian and retains upstream packages,
copyright notices, and third-party notices. It is not a clean-room engine or a
claim of upstream endorsement.

The checked-in [LICENSE.TXT](LICENSE.TXT) specifies **Business Source License
1.1**, names Pentaho Canada Inc. as licensor, has **no Additional Use Grant**,
and identifies Apache 2.0 as the Change License under its stated change-date
terms. This is not a statement that the current work is Apache-2.0 licensed or
unconditionally available for production use. Component-specific notices also
apply. Some inherited Maven metadata still references EPL 1.0; this README does
not resolve that metadata inconsistency or relicense any work. Consult the
license text and applicable notices for the work/version being used.

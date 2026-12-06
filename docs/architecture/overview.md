# Cubitus architecture overview

This public overview separates the implemented Phase 0–3 foundation from the
approved target architecture. Phase 4 is in product UI/UX design; no REST API,
Nginx gateway or browser Studio is currently implemented. See the
[roadmap](../roadmap.md) for exact phase titles and tracking links.

## Implemented architecture

The active Maven reactor contains the inherited `mondrian` engine and the
Cubitus `server` WAR. The application runs on Java 17 and Tomcat 10.1.

```text
XMLA / SOAP HTTP request
    -> server BearerAuthenticationFilter
    -> validated request SecurityContext
    -> guarded XMLA servlet
       +-> supported ASSL DDL -> operational authorization
       |                       -> validate / compile / PostgreSQL transaction
       |                       -> publish current runtime generation
       +-> managed definition discovery -> authorized ASSL serializer
       +-> secured Discover / Execute -> native Mondrian roles and MDX
                                         -> JDBC -> relational warehouse

PostgreSQL managed metadata -> Cubitus compiler -> in-memory CatalogContent
                                                -> existing Mondrian runtime
```

The metadata PostgreSQL service is not the analytical warehouse. The disposable
Hello-World warehouse is acceptance infrastructure, not permanent product state.

### Semantic mapping

| Managed/public concept | Existing runtime representation |
|---|---|
| Database | One XMLA catalog and one generated Mondrian Schema |
| Cube | Public Mondrian VirtualCube |
| MeasureGroup | Internal regular Cube, owning fact relation, grain and measures |
| Database Dimension / cube usage | Shared Dimension and DimensionUsage / VirtualCubeDimension |
| DimensionAttribute | Adapter to existing Level/hierarchy-level metadata |
| DataSourceView | Restricted tables/views, aliases, keys and inner relation joins |
| Supported query permissions | Native Mondrian Role/Grant structures |

Stable management IDs remain outside Mondrian core. Compilation regenerates
name-based references after supported renames. Internal backing cubes are
neither public discovery objects nor external MDX targets. No new Mondrian
runtime concept is added merely to mirror an SSAS management object.

A queryable managed database has one executable ROLAP DataSource. Multiple
metadata records do not imply cross-source execution. Warehouse-side views
provide complex transformations in the current restricted DSV subset; arbitrary
Named Queries, free-form Named Calculations and dynamic security are unsupported.

### Managed metadata, secrets and publication

PostgreSQL is authoritative for structured managed definitions, stable
identities, operational permissions, encrypted JDBC credentials and versions.
Ordered, checksummed SQL migrations upgrade the metadata database structure;
they are distinct from semantic model revisions.

DDL validates local structural/mapping constraints without requiring a live
warehouse. Explicit source testing uses an internal service seam. A database
may be valid but not yet queryable during incremental authoring. Supported
full-subtree deployment is atomic.

The transaction persists the candidate, object/database versions and structured
MetadataChange information before publishing a version-sensitive generation.
New connections resolve the current committed generation; ordinary existing
sessions can remain pinned. Security changes take effect by the next
authenticated request, invalidating a stale session when necessary. Single-node
publication correctness is implemented; advanced cache/coherence work is Phase 6.

JDBC credentials use AES-GCM with unique nonce, identity-bound associated data,
and format/key versioning. The master key is externally delivered, never stored
in metadata. Definitions, discovery, faults and logs must not reveal secrets.

### Authentication and authorization

Keycloak authenticates users. Cubitus validates bearer tokens and persists
managed memberships by exact `(issuer, sub)`. Token groups, realm/client roles,
usernames and email do not grant OLAP access. Every `/xmla` request, including a
session continuation or provider metadata request, requires authentication.
`GET /health` is public liveness only; a SessionId never authenticates.

All applicable native Mondrian roles combine additively. There is no
unrestricted, root or default-role fallback. Operational Server Administrator,
database Administer and ReadDefinition permissions are separate from query
grants. Process permission is reserved; processing is not executable yet.

Server Administrators have operational management authority across databases,
without automatic unrestricted query access. The fixed server Role
`Administrators` has immutable permissions; only its membership may be changed
by a current Server Administrator. Its persisted bootstrap member cannot be
removed or demoted through Cubitus.
Authentication failure is HTTP 401; missing applicable catalog/data authority is
HTTP 403. Authenticated provider-global capabilities can be discovered without
catalog membership; malformed XMLA remains a protocol error.

Static member restrictions are structurally validated offline. Missing allowed
members grant nothing; unresolved denials conservatively exclude the affected
role. Warehouse changes do not delete stored grants. Request-fresh native
resolution preserves safety; optimization must not weaken revocation or denial.
VisualTotals maps to supported native FULL/PARTIAL rollup semantics.

### Compatibility and deployment

The public management surface is a supported standard XMLA/ASSL subset, not full
SSAS compatibility. External Mondrian file/URL catalogs remain separate,
read-only compatibility mode; they do not compete with managed metadata or
receive managed DDL. Existing SOAP/session behavior and secured MDX are reused.

Default managed Compose starts Cubitus and internal metadata PostgreSQL. The
optional security profile adds development Keycloak and its independent durable
PostgreSQL storage. Developer HTTP publications are configurable and localhost
only; database and management infrastructure ports stay internal. Credentials
are externally delivered and test infrastructure has checked cleanup.

See the [operator guide](../docker-xmla-server.md) for actual startup prerequisites,
secret formats, production caveats, backup responsibilities and verification.

## Approved target architecture — not yet implemented

```text
Studio / XMLA clients / REST clients
    -> standard Nginx entry point (routing / static assets / deployment TLS)
    -> Java server: shared authentication and operational/query authorization
       +-> XMLA and Java-native REST adapters
       +-> metadata / validation / publication / secured query services
       +-> future processing and model lifecycle services
    -> Mondrian semantic/query engine
       +-> single-source JDBC ROLAP
       +-> MOLAP Provider SPI -> StarRocks / ClickHouse / Citus

PostgreSQL: authoritative metadata       Keycloak: identity
Redis: future versioned semantic/query cache, not physical storage ownership
```

### Phase 4: Studio and REST

Standard Nginx replaces the earlier OpenResty/Lua proposal. REST runs natively
in the existing Java server and calls the same services as XMLA; it is not a
SOAP-to-REST translation engine or an alternative permission system.

Deliver UI-driven vertical slices using React, TypeScript, Vite, MUI, React Flow
for DSV and Monaco, with internationalization from the start. The approved
workspace is single-page, with one active designer, left Explorer, contextual
actions, a temporary right panel and internal designer tabs. DSV Diagram and
Tree both have search; Diagram offers column drag-and-drop relationships and
Tree an explicit Add Relationship action. Detailed Dimension Designer UI/UX
remains the next product-design task and is not designed by this overview.

Browser-local SQLite is for temporary design drafts only, never credentials or
tokens. It is not authoritative metadata or Phase 22 model history. Individual
save and atomic Save All for one database use optimistic concurrency and
dependency-aware validation through the server publication boundary.

### Localization and translation boundaries

- Phase 4 establishes application internationalization infrastructure.
- Phase 5 adds semantic captions/descriptions/All-member captions, stored
  translations, supported ASSL/XMLA discovery/DDL, locale-aware MDX/XMLA,
  REST management, locale selection/fallback and Studio authoring.
- Phase 17 completes Studio application localization and RTL.
- Phase 23 adds source-column-driven member captions, applicable collation and
  localized member sorting across ROLAP/MOLAP and management surfaces.

Canonical object identities, member keys and authorization remain unchanged.
Phase 8 semantic/query cache identity and invalidation include locale alongside
model, data, security and session context, extended for Phase 23 member captions.

### Runtime optimization versus product model history

Phase 6 improves compiled schemas, selective invalidation, independent
authorization refresh, diagnostics, multi-node coherence and secret lifecycle.
It does not introduce PostgreSQL persistence anew or implement product history.

Phase 22 adds immutable published definition history, author/change metadata,
named revisions, comparisons and restoration as validated new revisions. Its
REST/Studio and provider-neutral Git integration cover deterministic secret-free
serialization, environment-specific deployment configuration, branches, commits,
import/export, synchronization and conflicts. PostgreSQL remains authoritative;
Git cannot bypass publication or authorization. Existing runtime counters are
not immutable history, and physical warehouse/processed data versioning is out
of scope. Browser drafts, runtime generations and published history are distinct.

### ROLAP, MOLAP and processing

Generic JDBC remains single-runtime-source ROLAP, not federation. Future MOLAP
may ingest independent dimensions and MeasureGroups from different sources
into provider-owned storage. Queries then use that storage rather than perform
cross-source JDBC joins.

Cubitus owns semantics, authorization and orchestration. Providers own physical
storage, execution, partitioning and native materialization where practical.
Phase 12 defines contracts, Phases 13–15 implement providers, and Phase 16 adds
XMLA processing/dependency orchestration. None is claimed as current capability.

### SSAS migration and validation

Phase 16.5 imports SSAS-generated multidimensional XMLA/ASSL definitions through
compatibility analysis, supported transformations, JDBC/provider and supported
partition/aggregation mapping, explicit identity mapping, dependency validation,
draft preparation, atomic publication and equivalence tests. Reuse managed
metadata and security services, report unsupported features explicitly and
rebuild processed data through Cubitus; universal compatibility is not promised.

Phase 17 adds the graphical wizard/report/mapping/processing integration.
Phase 21 compares ROLAP/MOLAP semantics including locale-aware model translations
and applicable migrated models. Phases 22 and 23 add their own lifecycle,
translation, security and compatibility gates; Phase 23 extends migration import
for data-driven member translations.

### Security extensibility

Phase 18 may add external/hybrid authorization mapping. It must not expand
native access or change additive union across native roles. LDAP/AD federation
currently remains identity-provider-owned. No future SPI or gateway is an
authorization bypass.

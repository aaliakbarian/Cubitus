# Cubitus architecture overview

This public overview separates the implemented Phase 0–3 foundation from the
approved target architecture. Phase 4 architecture and Studio design were
approved with subsequent scope refinements; production implementation has not started.
The REST API, Nginx gateway, browser Studio and managed semantic extensions below
are targets requiring implementation and verification. See the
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

The following are approved Phase 4 targets. Exact dependency releases, REST
contracts and native compatibility still require technical specification and
verification; architecture approval does not establish runtime support.

#### Shared Java services and deployment

Standard Nginx is the normal entry point for Studio, REST and XMLA. Jersey
provides Java-native REST in the existing Java 17/Tomcat WAR, with Jackson DTOs,
OpenAPI 3.1, Swagger UI and initial developer documentation. REST and XMLA share
authentication, authorization, metadata, validation, publication and secured
query services. Neither adapter adds a separate query or permission engine.

Managed identity deployment comprises Nginx, Cubitus, metadata PostgreSQL,
Keycloak and its independent PostgreSQL database. External identity deployment
comprises Nginx, Cubitus and metadata PostgreSQL, integrating an existing
Keycloak deployment; identity brokering is optional. These profiles are targets,
not the current Compose configuration described above. Preserve the canonical
issuer and exact `(issuer, sub)` memberships, protected bootstrap administration
and separate operational/query permissions. Browser login uses authorization
code with PKCE and memory-only tokens. Keycloak roles/groups do not grant OLAP
permissions. PostgreSQL and management endpoints remain internal or restricted.

#### Studio, drafts and publication

React, TypeScript, Vite, MUI, React Flow and Monaco form one responsive Studio
for desktop, tablet and mobile authoring, with internationalization from the
start. URL-driven React Router navigation supports guarded Back/Forward and
direct entry independently of semantic Undo/Redo. The workspace has one active
designer, a left Explorer, contextual actions, a temporary properties panel and
tab-free collapsible designer cards; browsers, editors and wizards use dedicated
pages. DSV Diagram and Tree views support search and relationship authoring,
including non-drag alternatives.

Official SQLite WASM with OPFS stores non-secret local design drafts, with one
worker and local storage owner. Committed draft edits are retained across browser
closure or crash, subject to browser storage availability. One dirty database
is allowed per authenticated local workspace; other users/devices may draft
independently. PostgreSQL remains authoritative. Credentials, tokens, arbitrary
MDX/XMLA buffers and warehouse results must not enter persistent drafts. Raw
script buffers and results remain in memory. Recovery rechecks authorization;
there is no server draft store or global editing lock.

Unified Pending Changes selects semantic net changes, expands required
dependencies, validates the exact candidate and publishes the selected set
atomically for one database. Strong revision checks reject stale publication;
there is no automatic merge. Metadata, versions and a durable outcome receipt
commit together. Unknown outcomes are recovered before retry or local draft
reconciliation; post-commit runtime activation failures are distinguished from
transaction rollback. Only confirmed published changes are removed from drafts.

#### Native semantic extensions

Ordinary DSV relationships become directed foreign-key-to-declared-key edges.
Structural validation permits disconnected components and constellation graphs;
consumer validation requires unique supported paths and exact fact/FK/attribute
bindings. It rejects directed cycles, ambiguity and unsupported join shapes.
Logical key declarations do not prove physical warehouse integrity. Structural
publication remains independent of warehouse connectivity.

Parent-child authoring and metadata design retain standard explicit Key/Parent
attributes and a distinct recursive self-reference outside ordinary join traversal.
Valid-data native feasibility does not authorize managed execution: activation
remains deferred until compiler, persistence, lifecycle, scale, deployed transport,
authorization and recursive-data-safety acceptance are complete. Root-policy and
data-member presentation mapping require verification; non-leaf own facts must
remain in supported aggregates. Recursive Average and DistinctCount are not
admitted until corrected. Advanced Account semantics and managed closure-table
evaluation remain Phase 10.

Mixed-granularity Measure Groups bind each fact foreign key to the selected
dimension attribute's relation/key. Public Cube to VirtualCube and Measure Group
to hidden backing Cube mappings remain unchanged. Preserve canonical public
attributes, hierarchies, member identities and native FULL/PARTIAL authorization
across grains and aliases. Native characterization must establish supported
projection, recursive security and lower-grain query behavior before dependent
implementation. No invented allocation, silently removed hierarchy, client-side
aggregation or unrestricted permission fallback is permitted. Stable security
references are validated, relevant binding changes reported, and potentially
security-relevant structural changes conservatively advance security versions.
Stored models require compatibility preflight before revised runtime activation.

#### Common aggregation correctness

Stored Sum, Count, Min, Max, Average and DistinctCount are defined over the
applicable qualifying fact population, independently of hierarchy type and
provider. Average requires corresponding sum/count information or equivalent
exact evaluation using the corresponding non-null count; DistinctCount requires exact population-level evaluation or
an equivalent exact state. Scalar rollup is valid only when mathematically
equivalent, and overlapping populations must not be double counted. Preserve
measure-specific null handling, zero versus empty, native context and permissions.
Explicit MDX set functions remain distinct from stored-measure aggregation;
native Average is not SSAS AverageOfChildren. Supported mixed-grain and
compound-slicer combinations require operator-specific acceptance. This does
not introduce an independent aggregation engine or change legacy capabilities.
All six existing stored aggregation functions retain Phase 4 correctness
requirements. Known defects are not automatically deferred to the future SSAS
reference laboratory; a substantial obstacle requires an explicit scope decision.

#### Members, queries and XMLA authoring

Member browsing and role selection reuse standard XMLA discovery semantics and
native MDX through shared secured Java services. Retrieval must be bounded before
excessive materialization, with explicit incomplete results and authorization/
version-aware in-memory caching. Published complete standalone dimensions use
derived native browsing contexts, separately authorized from public cube usages;
these are not persisted synthetic business cubes. Standard CUBE_SOURCE semantics
distinguish ordinary and dimension discovery. Standard XMLA rowsets remain
complete-or-error, while bounded Studio collections report incompleteness.
The approved server property `mondrian.memberBrowser.maxMembers=10000` controls
retained non-All browser members, with All separate and an additional completeness
witness within the resource budget. Property registration and deployment wiring
remain unimplemented. Custom-role bounded retrieval and broader hierarchy
coverage remain Phase 4 acceptance requirements; unsupported configurations
require explicit diagnostics without unbounded or administrative fallback.
Local member search covers loaded members only;
server-wide member search indexing is deferred. Raw table preview is separately
authorized and bounded. Safe schema discovery starts with PostgreSQL; broader
provider discovery and reliable whole-schema search are Phase 7 work.

REST exposes typed, complete bounded CellSets aligned with XMLA axes, tuples,
ordinals, precision, formatting, errors and empty cells. Numeric zero remains
distinct from empty. Studio renders native results and generates MDX without
evaluating or aggregating data itself; cancellation uses native execution control.

The XMLA Editor uses supported standard Discover and DDL vocabulary, shared
parsing/serialization and a clean local database workspace. Ordered supported
DDL can prepare a temporary candidate for validation and selected atomic
publication; no general XMLA Batch or Process is introduced. Database export
downloads the published supported definition as standard ASSL/XMLA Create,
excluding secrets and internal backing objects. Export is a portable model
definition requiring explicit credential/identity setup, not a complete backup.
Semantic and security round-trip equivalence remains an acceptance requirement.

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

Phase 6 improves compiled schemas, native member retrieval, security-aware cache
management, generation lifecycle, selective invalidation, independent
authorization refresh, diagnostics, multi-node coherence and secret lifecycle.
Security correctness is required in Phase 4, not deferred to these optimizations.
It does not introduce PostgreSQL persistence anew or implement product history.

Phase 22 adds immutable published definition history, author/change metadata,
named revisions, comparisons and restoration as validated new revisions. Its
REST/Studio and provider-neutral Git integration cover deterministic secret-free
serialization, environment-specific deployment configuration, branches, commits,
import/export, synchronization and conflicts. PostgreSQL remains authoritative;
Git cannot bypass publication or authorization. Existing runtime counters are
not immutable history, and physical warehouse/processed data versioning is out
of scope. Editing presence and collaborative authoring alongside CI workflows
are Phase 22 evaluation candidates, not unconditional implementation commitments.
Browser drafts, runtime generations and published history are distinct.

### ROLAP, MOLAP and processing

Generic JDBC remains single-runtime-source ROLAP, not federation. Future MOLAP
may ingest independent dimensions and MeasureGroups from different sources
into provider-owned storage. Queries then use that storage rather than perform
cross-source JDBC joins.

Cubitus owns semantics, authorization and orchestration. Providers own physical
storage, execution, partitioning and native materialization where practical.
Phase 12 defines contracts, Phases 13–15 implement providers, and Phase 16 adds
XMLA processing/dependency orchestration. None is claimed as current capability.
Phase 12 also investigates Lucene or equivalent provider-aware dimension-member
indexing with native authorization and version freshness; Phase 16 integrates
applicable index lifecycle with dimension processing subject to that design.
Phase 23 extends locale-aware member search and translated caption indexing.

Phase 11 includes standard XMLA BeginRange/EndRange compatibility and evaluation
of REST equivalents, without promising reduced native execution costs.

### SSAS migration and validation

Phase 16.5 imports SSAS-generated multidimensional XMLA/ASSL definitions through
compatibility analysis, supported transformations, JDBC/provider and supported
partition/aggregation mapping, explicit identity mapping, dependency validation,
draft preparation, atomic publication and equivalence tests. Reuse managed
metadata and security services, report unsupported features explicitly and
rebuild processed data through Cubitus; universal compatibility is not promised.

Phase 17 adds the graphical wizard/report/mapping/processing integration.
It also adds the multilingual User Manual and Help Center, context-sensitive
help, documentation search and expanded .NET, Java, Python and XMLA DDL/Discover
developer guides, alongside full application localization and RTL.
Phase 21 compares ROLAP/MOLAP semantics including locale-aware model translations
and applicable migrated models. Phases 22 and 23 add their own lifecycle,
translation, security and compatibility gates; Phase 23 extends migration import
for data-driven member translations.

### Security extensibility

Phase 18 may add external/hybrid authorization mapping. It must not expand
native access or change additive union across native roles. LDAP/AD federation
currently remains identity-provider-owned. No future SPI or gateway is an
authorization bypass.

### Later aggregation and reference compatibility

Phase 10 adds general semiadditive capabilities usable by ordinary measures,
with ByAccount reusing the common mechanisms. Phase 12 evaluates exact provider
aggregation states without prescribing an unverified storage design. Phase 16.5
extends migration compatibility with repeatable SSAS Multidimensional reference
tests for aggregation, mixed grain, permissions, parent-child/Account, MDX, XMLA
and ASSL. Exact runtime comparison is future work, not a claim of current parity
or a waiver for known correctness defects in supported managed combinations.

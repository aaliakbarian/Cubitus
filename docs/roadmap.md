# Cubitus roadmap

This is the approved product roadmap as reconciled on 2026-12-06. Phases 0
through 3 are complete. Phase 4 is **In Progress in product UI/UX design only**;
its REST, Nginx, and Studio implementation has not started. All later phases are
planned (tracker status **Todo**). Status and tracking identifiers below reflect
the user-confirmed GitHub reconciliation, not a new verification run.

The roadmap has 25 milestones: four closed and 21 open. Phase 0 has no
established tracker or milestone. Phase numbers are product sequencing labels,
not GitHub milestone numbers. Capability dependencies below do not require
independent provider implementations to run serially.

## Phase index

| Phase | Title | Status | Tracker | Milestone |
|---|---|---|---|---|
| 0 | Fork and Baseline | Completed | None established | None established |
| 0.5 | Containerized Hello-World OLAP Validation Gate | Completed | [#2](https://github.com/aaliakbarian/Cubitus/issues/2) | [#1](https://github.com/aaliakbarian/Cubitus/milestone/1) |
| 1 | Containerization | Completed | [#3](https://github.com/aaliakbarian/Cubitus/issues/3) | [#2](https://github.com/aaliakbarian/Cubitus/milestone/2) |
| 2 | Security Foundation | Completed | [#4](https://github.com/aaliakbarian/Cubitus/issues/4) | [#3](https://github.com/aaliakbarian/Cubitus/milestone/3) |
| 3 | XMLA DDL & Metadata Foundation | Completed | [#5](https://github.com/aaliakbarian/Cubitus/issues/5) | [#4](https://github.com/aaliakbarian/Cubitus/milestone/4) |
| 4 | Cubitus OLAP Studio & REST API | In Progress — UI/UX design | [#6](https://github.com/aaliakbarian/Cubitus/issues/6) | [#5](https://github.com/aaliakbarian/Cubitus/milestone/5) |
| 5 | OLAP Model Translations | Planned | [#7](https://github.com/aaliakbarian/Cubitus/issues/7) | [#6](https://github.com/aaliakbarian/Cubitus/milestone/6) |
| 6 | Metadata Runtime & Cache Management | Planned | [#8](https://github.com/aaliakbarian/Cubitus/issues/8) | [#7](https://github.com/aaliakbarian/Cubitus/milestone/7) |
| 7 | Generic JDBC ROLAP | Planned | [#9](https://github.com/aaliakbarian/Cubitus/issues/9) | [#8](https://github.com/aaliakbarian/Cubitus/milestone/8) |
| 8 | Redis Distributed Cache | Planned | [#10](https://github.com/aaliakbarian/Cubitus/issues/10) | [#9](https://github.com/aaliakbarian/Cubitus/milestone/9) |
| 9 | ROLAP Management | Planned | [#11](https://github.com/aaliakbarian/Cubitus/issues/11) | [#10](https://github.com/aaliakbarian/Cubitus/milestone/10) |
| 10 | Account Dimension | Planned | [#12](https://github.com/aaliakbarian/Cubitus/issues/12) | [#11](https://github.com/aaliakbarian/Cubitus/milestone/11) |
| 11 | MDX Compatibility Extensions | Planned | [#13](https://github.com/aaliakbarian/Cubitus/issues/13) | [#12](https://github.com/aaliakbarian/Cubitus/milestone/12) |
| 12 | MOLAP Provider SPI | Planned | [#14](https://github.com/aaliakbarian/Cubitus/issues/14) | [#13](https://github.com/aaliakbarian/Cubitus/milestone/13) |
| 13 | StarRocks Provider | Planned | [#15](https://github.com/aaliakbarian/Cubitus/issues/15) | [#14](https://github.com/aaliakbarian/Cubitus/milestone/14) |
| 14 | ClickHouse Provider | Planned | [#16](https://github.com/aaliakbarian/Cubitus/issues/16) | [#15](https://github.com/aaliakbarian/Cubitus/milestone/15) |
| 15 | Citus Provider | Planned | [#17](https://github.com/aaliakbarian/Cubitus/issues/17) | [#16](https://github.com/aaliakbarian/Cubitus/milestone/16) |
| 16 | XMLA Processing | Planned | [#18](https://github.com/aaliakbarian/Cubitus/issues/18) | [#17](https://github.com/aaliakbarian/Cubitus/milestone/17) |
| 16.5 | SSAS Migration & Compatibility | Planned | [#54](https://github.com/aaliakbarian/Cubitus/issues/54) | [#23](https://github.com/aaliakbarian/Cubitus/milestone/23) |
| 17 | Cubitus Administration & Processing UI | Planned | [#19](https://github.com/aaliakbarian/Cubitus/issues/19) | [#18](https://github.com/aaliakbarian/Cubitus/milestone/18) |
| 18 | External / Hybrid Security | Planned | [#20](https://github.com/aaliakbarian/Cubitus/issues/20) | [#19](https://github.com/aaliakbarian/Cubitus/milestone/19) |
| 19 | Distributed Processing | Planned | [#21](https://github.com/aaliakbarian/Cubitus/issues/21) | [#20](https://github.com/aaliakbarian/Cubitus/milestone/20) |
| 20 | Aggregate Advisor / Optimization | Planned | [#22](https://github.com/aaliakbarian/Cubitus/issues/22) | [#21](https://github.com/aaliakbarian/Cubitus/milestone/21) |
| 21 | ROLAP / MOLAP Validation | Planned | [#23](https://github.com/aaliakbarian/Cubitus/issues/23) | [#22](https://github.com/aaliakbarian/Cubitus/milestone/22) |
| 22 | Model Versioning & Source Control | Planned | [#55](https://github.com/aaliakbarian/Cubitus/issues/55) | [#24](https://github.com/aaliakbarian/Cubitus/milestone/24) |
| 23 | Data-Driven Member Translations | Planned | [#56](https://github.com/aaliakbarian/Cubitus/issues/56) | [#25](https://github.com/aaliakbarian/Cubitus/milestone/25) |

## Objectives and dependencies

### Phase 0 — Fork and Baseline

Established the Mondrian-derived project and standalone Java 17/Maven build,
retaining inherited engine packages. This is the foundation for all phases.

### Phase 0.5 — Containerized Hello-World OLAP Validation Gate

Proved the deployed XMLA/MDX/JDBC path using a disposable deterministic ROLAP
warehouse, member discovery, and exact measure totals. Depends on the baseline
and initial container packaging; the warehouse is not product metadata storage.

### Phase 1 — Containerization

Established the lightweight Compose foundation, configurable localhost ports,
project isolation, and static/degraded verification. Infrastructure is introduced
by its consuming phase, not pre-started merely because it appears on the roadmap.
Depends on the baseline and Hello-World gate. Phase 3 subsequently introduced
the required metadata PostgreSQL service into normal managed startup.

### Phase 2 — Security Foundation

Established Keycloak/OIDC authentication, exact subject membership, native
Mondrian authorization and additive union, fail-closed behavior, and authenticated
XMLA sessions. Depends on container hosting and the existing query engine.

### Phase 3 — XMLA DDL & Metadata Foundation

Established PostgreSQL-authoritative managed metadata, stable identities,
encrypted JDBC secrets, supported standard ASSL/XMLA DDL and discovery,
restricted DSV/model mapping, operational permissions, and transactional runtime
publication. Depends on Phases 0.5–2. External catalogs remain read-only
compatibility; processing and full SSAS compatibility are not included.

### Phase 4 — Cubitus OLAP Studio & REST API

Absorbs the former initial-Studio scope. Use standard Nginx, not OpenResty/Lua,
and Java-native REST in the existing server. XMLA and REST share authentication,
authorization, metadata, validation, publication, and secured query services.
Deliver UI-driven vertical slices on the Phase 3 foundation.

Frontend direction is React, TypeScript, Vite, MUI, React Flow for DSV, Monaco,
and internationalization from the beginning. Browser-local SQLite holds temporary
design drafts only, never credentials/tokens; PostgreSQL remains authoritative.
Provide individual-object save and atomic Save All for one database, with
optimistic concurrency and dependency-aware validation.

Preserve the single-page workspace, one active designer, left Explorer,
contextual actions, temporary right panel, and internal designer tabs. DSV has
Diagram and Tree views with search in both; Diagram supports column drag-and-drop
relationships and Tree offers explicit Add Relationship. Detailed Dimension
Designer UI/UX is the next pending product-design task, not specified here.

### Phase 5 — OLAP Model Translations

On the managed model and Phase 4 API/Studio foundation, add supported captions,
descriptions, All-member captions, persistent translation metadata, standard
supported ASSL/XMLA DDL/discovery, locale-aware MDX/XMLA results, REST management,
locale selection/fallback, and Studio translation authoring. Preserve canonical
identities, member keys, and authorization. Source-column-driven member captions
belong to Phase 23; full Studio localization and RTL belong to Phase 17.

### Phase 6 — Metadata Runtime & Cache Management

Optimize the existing Phase 3 metadata runtime: compiled-schema caching,
selective schema/member invalidation, independently refreshed authorization,
version-aware consistency, warm-up, diagnostics, multi-node coherence,
notifications, and credential lifecycle/SecretStore seams. Integrate the Phase 5
locale context where relevant. PostgreSQL persistence already exists. Runtime
revisions, publication and invalidation are not Phase 22 product model history.

### Phase 7 — Generic JDBC ROLAP

Broaden JDBC source support, dialect/capability handling and source policy on
the Phase 3 model/runtime foundation. Retain one executable ROLAP source per
managed database; do not imply federation. Reconsider named queries/calculations
only with explicit dialect, safe-expression and least-privilege policies.

### Phase 8 — Redis Distributed Cache

Add distributed semantic/query caching on Phases 5–6 version/locale contracts.
Keys and invalidation must preserve model, data, security, session and locale
isolation. Redis does not replace provider-native storage/materialization
caches. Extend the contract for data-driven translations in Phase 23.

### Phase 9 — ROLAP Management

Build source testing, deployment, monitoring and diagnostics on Phase 4
management services and Phase 7 JDBC capabilities, preserving shared permissions.

### Phase 10 — Account Dimension

Extend the existing dimension/member model for Account semantics, unary
operators and custom rollups. Build on managed metadata and ROLAP execution;
keep behavior compatible with later MOLAP without a separate member engine.

### Phase 11 — MDX Compatibility Extensions

Add explicitly selected MDX compatibility features and regression coverage on
the existing engine, including SCOPE/THIS and applicable compatibility wrappers.
Integrate Account semantics where relevant; do not promise complete SSAS MDX.

### Phase 12 — MOLAP Provider SPI

Define provider capabilities, independently processable Dimension/MeasureGroup
contracts, source bindings, storage/version dependencies, partitions and
aggregation/processing interfaces. Build on stable managed semantics and
authorization. Providers own physical execution; Cubitus owns orchestration.

### Phase 13 — StarRocks Provider

Implement the Phase 12 contracts using supported StarRocks ingestion,
materialization, aggregation, refresh and partition capabilities. This provider
does not require another provider implementation to be complete first.

### Phase 14 — ClickHouse Provider

Implement the Phase 12 contracts using supported ClickHouse columnar storage,
ingestion, aggregation, partitions and distributed execution. Preserve the same
semantic/security contracts as other providers.

### Phase 15 — Citus Provider

Implement the Phase 12 contracts using distributed tables/aggregates,
distribution/co-location and supported refresh strategies. Use controlled
fallbacks only where native capability is absent; Citus is not mandatory ROLAP.

### Phase 16 — XMLA Processing

Add supported processing commands, permission checks, dependency-aware impact
planning, jobs, cancellation and provider orchestration. Depends on Phase 12
and applicable providers. Multi-source ingestion is processing into provider
storage, not query-time JDBC federation.

### Phase 16.5 — SSAS Migration & Compatibility

Import SSAS-generated multidimensional Database XMLA/ASSL definitions using
existing metadata/security services. On the supported semantic, translation,
JDBC, provider and Phase 16 processing contracts, provide compatibility analysis,
semantic transformations, JDBC/MOLAP mapping, supported partition/aggregation
mapping, explicit identity mapping, dependency validation, draft preparation,
atomic publication and equivalence testing.

Report unsupported features without silent semantic/security loss. Do not
promise universal SSAS compatibility or transfer processed SSAS storage: rebuild
processed data through Cubitus processing. The graphical wizard is Phase 17;
data-driven member translation import is extended in Phase 23.

### Phase 17 — Cubitus Administration & Processing UI

Extend Phase 4 Studio with provider-aware administration, processing/jobs,
partitions, Account and security management using the corresponding services.
Add complete application localization and RTL on the Phase 4 i18n foundation.
Deliver the Phase 16.5 graphical migration wizard, compatibility report, mapping
controls and processing integration, without duplicating migration services.

### Phase 18 — External / Hybrid Security

Extend Phase 2/3 identity and authorization seams for explicit external mapping.
Any hybrid restriction must not expand native access. Preserve native additive
union across a user's roles; external restriction composition is a distinct
contract, not a change to Mondrian role semantics.

### Phase 19 — Distributed Processing

Extend Phase 16 jobs and provider contracts with workers, retries, distributed
state, monitoring and cancellation, using the metadata coherence foundation.

### Phase 20 — Aggregate Advisor / Optimization

Use query workloads, provider capabilities and processing contracts for aggregate
recommendations and cost/storage/latency trade-offs. Do not duplicate backend
optimizers or claim provider capabilities that have not been implemented.

### Phase 21 — ROLAP / MOLAP Validation

Compare cells, members, calculations, Account behavior, security and MDX across
supported JDBC/provider execution. Include Phase 5 locale-aware translations
and applicable Phase 16.5 migrated models. Depends on those capabilities and
processing. Phases 22 and 23 retain their own additional acceptance/regressions.

### Phase 22 — Model Versioning & Source Control

Add immutable published definition history, authors/change metadata, named
revisions, object/database comparison and validated restoration as new
revisions. Provide deterministic secret-free serialization, environment-specific
deployment configuration, provider-neutral Git integration, branches, commits,
import/export, synchronization and conflict management, with REST and Studio.

Depends on the managed publication/security and API/Studio foundations.
PostgreSQL remains authoritative; Git cannot bypass authorization or publication.
Existing runtime counters are not this history. Physical warehouse data and
processed-storage versioning are excluded.

### Phase 23 — Data-Driven Member Translations

Extend Phase 5 with SSAS-style locale-dependent member-caption source-column
bindings, applicable collation and localized member sorting. Preserve stable
keys and authorization. Integrate XMLA/ASSL, MDX, REST, Studio authoring/browsing,
locale-aware caches, ROLAP/MOLAP parity, processing dependencies, SSAS migration
and Phase 22 model lifecycle/source control. Depends on the relevant earlier
contracts and includes dedicated compatibility, security and regression gates.

## Boundaries

There are no intermediate Phase 5.5 or Phase 11.5 milestones in this roadmap.
Future infrastructure is introduced with actual consumers, not as idle default
services. Unsupported features must fail explicitly rather than silently
changing model or security meaning.

See the [architecture overview](architecture/overview.md),
[operator guide](docker-xmla-server.md), and
[historical phase designs](superpowers/specs/) for supporting context.

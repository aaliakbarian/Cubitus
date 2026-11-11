# Phase 1 Lightweight Docker Compose Foundation Design

**Status:** Draft for user approval
**Date:** 2026-11-10
**Repository baseline:** `main` at `c8c3c8633142b65d9e9012ab45a921bd158fce08`

## 1. Intent

Phase 1 establishes a lightweight, explicit container-platform foundation for
Cubitus development without starting infrastructure that has no current
consumer. Normal `docker compose up` continues to start only Cubitus, while the
developer-facing host port becomes configurable without weakening the
localhost-only exposure boundary.

This foundation records the conventions later consuming phases will follow for
service introduction, isolation, healthchecks, resource budgets, persistence,
secrets, and image versions. It does not pre-create later-phase services or
their configuration.

The intended result is a small, verifiable improvement to the existing
single-service development topology, not an infrastructure stack.

## 2. Current Repository Context

The default `compose.yaml` currently defines one locally built `cubitus`
service and publishes `127.0.0.1:8080:8080`. It has no explicit network,
container name, persistent volume, healthcheck, dependency, resource limit, or
restart policy.

The separate `compose.hello-world.yaml` is Phase 0.5 acceptance infrastructure.
It adds disposable PostgreSQL, deterministic fixtures, a test-only volume,
service-health ordering, generated credentials, and its own collision-safe
Cubitus port override. It is not the default product topology.

Cubitus currently exposes:

- `GET /health`, which is liveness-only and always returns `200 OK`;
- `POST /xmla`, which is either configured or returns the established
  controlled degraded `503` response.

The current image runs as `10001:10001`, keeps operator configuration outside
the image, and reserves `/opt/cubitus/config` for read-only mounted
configuration. These application and image contracts remain unchanged.

At design time, the installed tooling is Docker Compose v5.5.0, whose
`docker compose config` supports `--format json`, and Python 3 is already an
existing documented acceptance prerequisite. The design does not require
service startup for Compose-contract validation.

## 3. Goals

1. Preserve a default runtime containing exactly one service: `cubitus`.
2. Preserve Cubitus container port `8080` and localhost-only host exposure.
3. Make the host port configurable through `CUBITUS_HOST_PORT`, defaulting to
   `8080` when unset or empty.
4. Allow multiple WSL products to coexist without Cubitus stopping or
   reconfiguring unrelated processes or containers.
5. Add static, machine-readable acceptance for the default Compose contract.
6. Let the degraded container verifier use an explicit alternate localhost
   port while retaining all of its existing assertions and cleanup behavior.
7. Document durable container-first, isolation, secrets, persistence,
   resource, restart, and image-version conventions for later phases.
8. Preserve Phase 0.5 configured Hello-World acceptance as an independent
   verification path.

## 4. Non-Goals and Anti-Goals

This deliverable does not add or design:

- Redis or a Redis-backed cache;
- Keycloak, OIDC, JWT, authentication, or authorization;
- OpenResty, Nginx, a REST gateway, or reverse-proxy routing;
- a permanent PostgreSQL service or metadata persistence;
- MOLAP infrastructure;
- a new readiness endpoint or changed `/health` semantics;
- application features, servlet changes, or Mondrian-core changes;
- placeholder Compose profiles for future services;
- production secret-management infrastructure;
- arbitrary CPU or memory limits;
- production-style restart behavior;
- product persistent volumes;
- new WSL packages or new repository-wide host-tool prerequisites.

It is an anti-goal to demonstrate platform conventions by running idle services
or creating unused networks, volumes, profiles, credentials, or configuration.
It is also an anti-goal to make a Cubitus test pass by stopping or modifying an
unrelated product.

## 5. Approaches Considered

### A. Full Phase 1 infrastructure stack

Rejected. Starting unused PostgreSQL, Redis, Keycloak, and OpenResty would
consume WSL resources, add persistence and secret concerns without consumers,
and prematurely define the architecture of later phases.

### B. Lightweight platform foundation with service introduction deferred

Selected. This approach changes only the current host-port boundary, adds
static validation, makes the existing degraded acceptance collision-tolerant,
and records conventions that later consuming phases can apply when their
services have real contracts.

It preserves fast single-service startup, avoids idle resource consumption,
and keeps service health, resource, persistence, and restart decisions tied to
actual requirements rather than invented defaults.

### C. Separate Compose files for every future service now

Rejected. Files and profiles without active consumers would fragment the
topology, create unverified placeholders, and force future phases to inherit
premature assumptions.

## 6. Default Runtime Contract

Normal operation remains:

```bash
docker compose up
```

It starts exactly `cubitus`. The default port declaration becomes:

```yaml
ports:
  - "127.0.0.1:${CUBITUS_HOST_PORT:-8080}:8080"
```

The contract is:

- with `CUBITUS_HOST_PORT` unset or empty, publish host port `8080`;
- with `CUBITUS_HOST_PORT=<port>`, publish that requested host port;
- always bind to `127.0.0.1`;
- always target Cubitus container port `8080`;
- never silently broaden exposure to `0.0.0.0`;
- let Compose report an occupied port normally without stopping its owner.

No committed `.env` file is added. A developer who needs a non-default port
sets the variable for the invocation, for example:

```bash
CUBITUS_HOST_PORT=18080 docker compose up
```

The container-internal URL and application configuration do not change. Only
the host-side publication is variable.

## 7. Windows Development Accessibility

Cubitus is developer-facing and remains reachable from Windows 11 through a
localhost-only published port. Documentation will distinguish the stable
container port from the selectable host port and show the resulting endpoint
as `http://localhost:<host-port>`.

Future internal infrastructure remains Compose-internal unless direct host
access is required by an approved use case. A service's presence in Compose
does not imply that it receives a host port.

No Cubitus workflow may stop, restart, or reconfigure another project's
processes or containers to obtain a host port. The caller selects another
Cubitus host port instead.

## 8. Compose and Project Isolation

The default topology continues to rely on Compose project scoping:

- no explicit global container names;
- no explicit global network names;
- only the implicit project-scoped default network;
- no product named volumes;
- no fixed cross-project infrastructure identifiers.

No additional resource is introduced merely to show how future resources might
be named. Later services will use project-scoped networks and volumes when
their approved contracts require them.

## 9. Health and Readiness Convention

`GET /health` remains an application-liveness endpoint. It does not become a
datasource, database, or dependency readiness check. This deliverable adds no
readiness endpoint and no HTTP client to the runtime image solely for a Docker
healthcheck.

When later phases introduce services, each service receives an appropriate
service-native healthcheck where one is necessary for dependable startup or
acceptance. Any `depends_on: condition: service_healthy` relationship must
represent a real runtime dependency, not merely the coexistence of two
services. The Phase 0.5 PostgreSQL healthcheck remains a test-only example of
that rule.

## 10. Resource-Isolation Convention

The existing lightweight Cubitus service receives no invented CPU or memory
limits in this deliverable. There is no repository evidence from which to
derive meaningful values.

Resource-heavy services introduced later require deliberate, service-specific
budgets based on their actual development workload. Those budgets must prevent
one product from casually monopolizing shared WSL resources without setting
values so low that the service cannot perform its approved role.

No idle service is added to exercise resource limits.

## 11. Restart-Policy Convention

Current development restart behavior remains unchanged: no restart policy is
added to the default Compose service. Restart behavior is selected deliberately
for the target runtime or deployment environment when a concrete need exists.
Production-style automatic restart behavior is not imposed on the local
development topology as a generic convention.

## 12. Secrets and External Configuration

Existing boundaries remain authoritative:

- operator configuration stays outside the image;
- credential-bearing files stay outside Git and the Docker build context;
- configuration is mounted read-only;
- credentials are not stored in a committed `.env`;
- test credentials and generated configuration are temporary and removed by
  checked teardown;
- the whole credential-bearing datasource file is treated as a secret.

This design does not select or add a broader production secret manager. The
operator guide continues to document external files and file-backed Compose
secrets without committing an actual secret.

## 13. Persistence Convention

Default Cubitus remains stateless with respect to external infrastructure. No
product named volume is added.

The Phase 0.5 `hello-world-data` volume remains acceptance-only and disposable.
A persistent volume belongs in the product topology only when an approved
service has real durable state and an explicit lifecycle. That consuming phase
must define creation, retention, migration, backup, and teardown expectations
appropriate to the service.

## 14. Image-Version Convention

The current image policy is preserved:

- external images use explicit precise tags;
- `latest` is prohibited;
- floating major-only and major/minor-only tags are prohibited;
- image digests are not mandatory in this phase;
- image-version changes are deliberate and reviewed.

This deliverable does not change the Maven builder, Tomcat runtime, PostgreSQL
test image, or locally built Cubitus image tag.

## 15. Static Compose Contract Verification

A new focused verifier,
`server/src/test/scripts/verify-compose-config.sh`, will validate the default
Compose contract without creating or starting services.

The verifier will render `compose.yaml` twice with
`docker compose config --format json`:

1. a deterministic default case with `CUBITUS_HOST_PORT` removed from the
   environment and Compose's automatic `.env` loading disabled using the
   supported `--env-file /dev/null` option;
2. an alternate case with a deterministic non-default value such as `18080`.

Both renders will use a fixed test-only `--project-name` solely while resolving
configuration. No Compose resource is created.

The output will be parsed structurally with Python's standard `json` module.
Python is already required by the configured Phase 0.5 acceptance, so this
avoids making `jq` a new committed-script prerequisite even though `jq` happens
to be installed on the current host. No `rg` dependency is introduced.

The static verifier's prerequisites are Bash, Docker Compose, Python 3, and
standard POSIX utilities already used by repository verification. The existing
degraded verifier continues to require `rg`; this deliverable neither adds that
historical dependency nor broadens scope into removing it. Documentation must
state that prerequisite accurately, including for hosts where `rg` is not
currently installed, without installing it automatically.

The default render must prove:

- service keys are exactly `cubitus`;
- there is exactly one published port;
- `host_ip` is exactly `127.0.0.1`;
- `published` resolves to `8080`;
- `target` is `8080` and protocol is TCP;
- no service-level `container_name` exists;
- no product volume exists;
- the only normalized network is Compose's project-scoped `default` network;
- no explicit external or globally named network appears.

The alternate render must prove the same structure except that `published`
resolves to `18080`. The bind address and container target must remain
unchanged.

The script will use a validated temporary directory for rendered JSON, remove
it on success or failure, fail closed on malformed or unexpected structure,
and print concise PASS/FAIL output. It will not contact the Docker daemon in a
way that creates resources and will not invoke `build`, `create`, `run`, or
`up`.

## 16. Degraded Container Acceptance Adjustment

`server/src/test/scripts/verify-container.sh` retains its existing purpose and
assertions. Its port handling changes minimally:

1. Resolve `CUBITUS_HOST_PORT` from the caller, defaulting to `8080`.
2. Validate the value as a TCP port using Bash without adding a new host-tool
   dependency.
3. Export it so the updated `compose.yaml` uses the same value.
4. Preflight `127.0.0.1:<selected-port>` using the existing Bash `/dev/tcp`
   mechanism.
5. If occupied, fail clearly and tell the caller to choose another
   `CUBITUS_HOST_PORT`; do not inspect, stop, or modify the owner.
6. After startup, retain the authoritative Docker port inspection, require the
   mapping to equal `127.0.0.1:<selected-port>`, and construct one endpoint URL
   from that returned mapping.
7. Use that endpoint for every `/health` and `/xmla` request instead of
   hard-coded port `8080` URLs.

With no variable, behavior is unchanged when `8080` is free. An explicit free
alternate port permits the same acceptance to run alongside another product.

All current assertions remain intact, including:

- clean image build and expected exact image tags;
- non-root runtime identity;
- immutable application/configuration paths and writable runtime paths;
- WAR, dependency, CUP runtime, JavaCC, Servlet/JSP, and license checks;
- absence of unintended workbench/demo/client content;
- `/health` exact HTTP status, body, and content type;
- controlled degraded `/xmla` status, body, and content type;
- log assertions;
- checked container/network/temporary-file cleanup.

The verifier does not auto-select a port. Automatic selection remains specific
to configured Hello-World acceptance; degraded acceptance uses the default or
the caller's explicit choice.

## 17. Phase 0.5 Compatibility

`compose.hello-world.yaml` uses `!override` for the Cubitus port list, so it
continues to replace the default mapping rather than append to it. Its verifier
exports `CUBITUS_HOST_PORT` before invoking Compose and already obtains the
authoritative mapping after startup.

Therefore the default interpolation change requires no modification to:

- `compose.hello-world.yaml`;
- `server/src/test/scripts/verify-hello-world.sh`;
- deterministic SQL, catalog, XMLA, or expected-result fixtures.

The configured and degraded acceptance paths remain independent and are not
merged.

## 18. Documentation Changes

`docs/docker-xmla-server.md` will document:

- default `8080` and explicit `CUBITUS_HOST_PORT` usage;
- stable container port `8080` versus selectable host port;
- localhost-only Windows-facing access;
- occupied-port behavior that never disturbs another product;
- single-service default startup;
- project-scoped network/no-global-name convention;
- liveness-only `/health` and deferred service-native readiness checks;
- deliberate service-specific resource and restart policies;
- stateless default topology and acceptance-only PostgreSQL volume;
- container-first development and internal-only future infrastructure;
- precise image-tag policy;
- existing external configuration and secret boundaries;
- commands and prerequisites for the static Compose verifier and the updated
  degraded verifier.

The root `README.md` already describes the server as a localhost-only Compose
service and points to the operator guide. Duplicating operational detail there
would create a second source of truth, so it remains unchanged.

## 19. Permanent Container-First Rules

The operator documentation records these project rules:

1. Use Docker and Compose for project-specific infrastructure when practical.
2. Avoid installing project-specific services directly into WSL when a
   practical containerized alternative exists.
3. APIs and UIs requiring manual inspection remain accessible from Windows
   through necessary localhost-only publications.
4. Internal services remain unexposed unless direct host access is explicitly
   required.
5. Unrelated products are never stopped or reconfigured to satisfy Cubitus
   development or tests.
6. Stable container ports may map to configurable host ports.
7. Compose project scoping provides the default isolation boundary.
8. Test infrastructure cleans up containers, networks, volumes, temporary
   configuration, credentials, logs, and responses on success and failure.
9. Avoid unnecessary WSL-wide mutable state.
10. Introduce services only with the phase that consumes and validates them.

## 20. Error Handling and Safety

- Invalid `CUBITUS_HOST_PORT` input fails before Compose startup in the degraded
  verifier.
- An occupied port fails with an actionable message and no attempt to identify
  or stop its owner.
- Static verification rejects missing, malformed, broadened, or additional
  Compose configuration rather than relying on text fragments.
- Temporary static-verification files are removed on every exit path.
- Existing checked teardown remains the authority for runtime acceptance.
- No credentials are created by static Compose verification.

## 21. Files in Scope

Expected modifications:

- `compose.yaml` — configurable localhost-only host port;
- `server/src/test/scripts/verify-container.sh` — selected-port validation and
  endpoint use;
- `docs/docker-xmla-server.md` — operator and platform conventions.

Expected addition:

- `server/src/test/scripts/verify-compose-config.sh` — static Compose contract
  verification.

Explicitly unchanged:

- `README.md`;
- `compose.hello-world.yaml`;
- `server/src/test/scripts/verify-hello-world.sh`;
- `Dockerfile`;
- `mondrian/**`;
- `server/src/main/java/**`;
- `server/src/main/webapp/WEB-INF/web.xml`;
- Phase 0.5 fixtures;
- `.vscode/**`;
- `docs/architecture/**`;
- `master`.

If implementation evidence shows the default interpolation is incompatible
with the existing `!override` flow, work must stop and report the conflict
rather than casually modifying Phase 0.5 acceptance.

## 22. Verification Contract

Implementation is complete only when later plan execution proves:

1. shell syntax for every modified or added shell script;
2. static default Compose resolution exactly matches the one-service,
   localhost-only, port-8080 contract;
3. static alternate-port resolution changes only the published host port;
4. default degraded acceptance still passes on free port `8080`;
5. degraded acceptance passes on an explicit free alternate port;
6. an occupied explicit port fails without disturbing its owner;
7. every existing degraded runtime, filesystem, dependency, license, log, and
   cleanup assertion remains active;
8. configured Hello-World acceptance remains independent and passes unchanged;
9. no persistent acceptance resources or temporary files remain;
10. documentation accurately matches verified commands and behavior;
11. no later-phase service, profile, volume, global network, or application
    change appears in the branch.

Runtime verification must continue to respect existing Maven isolation and
checked Docker/Compose teardown rules. This design itself does not authorize
implementation, builds, or service startup.

## 23. Risks and Mitigations

| Risk | Mitigation |
| --- | --- |
| Port interpolation broadens exposure | Statically assert exact `127.0.0.1` and target `8080` for default and alternate cases. |
| A local `.env` changes the default acceptance result | Disable automatic `.env` loading for the deterministic default render; do not commit `.env`. |
| Degraded verifier still probes hard-coded `8080` | Derive a single endpoint from Docker's inspected authoritative mapping and use it everywhere. |
| Test disrupts another product | Preflight the selected port and fail; never stop or alter the owner. |
| Future infrastructure is introduced prematurely | Assert the exact default service list and absence of permanent volumes/global networks; keep explicit scope exclusions. |
| Static test adds host-tool burden | Use Compose JSON plus already-established Python standard-library parsing; add neither `jq` nor `rg` as a new prerequisite. |
| Phase 0.5 port override is weakened | Leave its override, verifier, and fixtures unchanged and run it independently during later implementation verification. |
| Arbitrary resource limits make development unreliable | Defer limits until real service requirements establish defensible budgets. |

## 24. Builder Discretion and Approval Boundary

The implementation planner may choose concise shell function names, temporary
file names, Python assertion organization, and PASS message wording. Those
choices must not alter the contracts in this document or add dependencies.

Any need to add a service, profile, product volume, explicit global network,
runtime health client, readiness API, application code change, Mondrian-core
change, new host package, or Phase 0.5 compatibility modification is a material
architecture conflict and requires user approval before planning proceeds.

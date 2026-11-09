# Cubitus Phase 0.5 Containerized Hello-World OLAP Validation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Prove the deployed Cubitus XMLA server performs deterministic inherited Mondrian ROLAP aggregation end to end against a disposable PostgreSQL warehouse.

**Architecture:** Keep default `compose.yaml` unchanged and add a committed test-only Compose override that connects the real Cubitus container to internal PostgreSQL. Commit only credential-free fixtures; generate the credential-bearing datasource document and password outside the repository, then validate raw DISCOVER and multidimensional EXECUTE responses with Python's standard library.

**Tech Stack:** Java 17, Maven, Tomcat 10.1, Mondrian XMLA, pgJDBC 42.7.14, PostgreSQL `17.11-alpine3.24`, Docker Compose, Bash, Python 3 standard library.

**Spec:** `docs/superpowers/specs/2026-11-08-phase-0-5-containerized-hello-world-olap-validation-design.md`

## Global Constraints

- Add `org.postgresql:postgresql:42.7.14` only at the `server` runtime dependency boundary; never add it to `mondrian/pom.xml` or the Dockerfile.
- Use exact image `postgres:17.11-alpine3.24`; PostgreSQL remains Compose-internal with no host port.
- Leave default `compose.yaml`, `Dockerfile`, Mondrian core, server servlet code, `web.xml`, and `log4j2.xml` unchanged.
- Preserve default Compose publication as `127.0.0.1:8080:8080`. Configured acceptance uses `ports: !override` for `127.0.0.1:${CUBITUS_HOST_PORT}:8080`; never expose it on `0.0.0.0` or modify unrelated products to free a port.
- Commit no credential, credential-bearing datasource, or `.env`; generate the password and datasource under a validated `mktemp -d` directory.
- Keep `verify-container.sh` independent and unchanged so degraded `/health` 200 plus `/xmla` 503 remains separately proven.
- Use raw SOAP 1.1 XMLA; DISCOVER uses `MDSCHEMA_MEMBERS` and EXECUTE uses `Format=Multidimensional` plus `AxisFormat=TupleFormat`.
- Detect SOAP Faults structurally and compare raw cell `Value` elements with `Decimal`; do not grep numeric XML fragments.
- Use project-scoped containers, network, volume, and checked cleanup on success, failure, `INT`, and `TERM`.
- Do not read, stat, modify, rename, delete, copy, or use `~/.m2/settings.xml`, `~/.m2/settings-cubitus-bootstrap.xml`, or `~/.m2/repository-cubitus-bootstrap`.
- Every host Maven invocation uses unique `/tmp` user-home and local-repository paths and clears `MAVEN_ARGS`; Docker builds receive no host Maven configuration.
- Do not install PostgreSQL or project-specific infrastructure directly into WSL.
- Do not push, open a PR, merge, close issues, or mark unpublished child issues Done during local implementation.

## Review Focus

- SOAP faults commonly arrive with HTTP 200: Task 2 self-tests fault rejection, and Task 3 validates every live response structurally before reading results.
- XMLA tuple order may vary: Task 2 self-tests reordered axes and Axis0-fastest `CellOrdinal` mapping, and Task 3 compares coordinate maps rather than document order.
- PostgreSQL can accept connections before seed initialization finishes: Task 3 healthchecks both `pg_isready` and the exact two-row Product seed before Cubitus starts.
- Credentials and failed-run artifacts must not leak: Task 3 tests read-only configuration, suppresses password output, traps every exit path, and verifies containers, networks, volumes, and temporary files are absent.
- Configured acceptance must not replace the degraded contract: Task 4 runs both verifiers independently and reviews the branch for any change to `compose.yaml` or `verify-container.sh`.

## File Map

| File | Responsibility |
| --- | --- |
| `pom.xml` | Own the pinned pgJDBC version property. |
| `server/pom.xml` | Declare pgJDBC at runtime scope. |
| `server/src/test/scripts/verify-war.sh` | Positively require the exact pgJDBC JAR while preserving existing WAR checks. |
| `server/src/test/resources/hello-world/init.sql` | Define and seed the disposable star schema. |
| `server/src/test/resources/hello-world/HelloWorld.xml` | Define the approved Mondrian schema and cube. |
| `server/src/test/resources/hello-world/discover-members.xml` | Commit the namespace-correct MDSCHEMA_MEMBERS SOAP request. |
| `server/src/test/resources/hello-world/execute-sales.xml` | Commit the approved multidimensional MDX SOAP request. |
| `server/src/test/resources/hello-world/expected-results.json` | Define exact member metadata and cell coordinates. |
| `server/src/test/scripts/verify-hello-world-response.py` | Generate datasource XML, parse XMLA structurally, compare exact results, and self-test parser invariants. |
| `compose.hello-world.yaml` | Add test-only internal PostgreSQL and configured Cubitus mounts/dependency. |
| `server/src/test/scripts/verify-hello-world.sh` | Orchestrate clean build, bounded startup, live XMLA checks, diagnostics, and checked teardown. |
| `docs/docker-xmla-server.md` | Document the now-verified configured acceptance without changing production promises. |

## GitHub Child-Issue Mapping

Create one child of the dynamically resolved deliverable issue for each task after this plan is committed:

| Task | Exact child-issue title | Initial Project Status |
| --- | --- | --- |
| 1 | `Phase 0.5: Package PostgreSQL JDBC in the server runtime` | Todo |
| 2 | `Phase 0.5: Add deterministic Hello-World OLAP fixtures` | Todo |
| 3 | `Phase 0.5: Add configured XMLA container acceptance` | Todo |
| 4 | `Phase 0.5: Verify and document the Hello-World OLAP gate` | Todo |

Each issue body links this plan and its task heading, lists the files/area, and copies the task acceptance criteria. Before work starts, set that issue to `In Progress`. After its local commit and review, leave it `In Progress` and comment with the full commit SHA, verification, and `implemented locally; awaiting milestone publication`.

---

### Task 1: Package pgJDBC and Verify the WAR Boundary

**GitHub child issue:** `Phase 0.5: Package PostgreSQL JDBC in the server runtime`

**Files:**
- Modify: `server/src/test/scripts/verify-war.sh:89-127`
- Modify: `pom.xml:24-68`
- Modify: `server/pom.xml:14-62`

**Interfaces:**
- Consumes: existing Maven runtime dependency report at `server/target/runtime-dependencies.txt` and extracted `WEB-INF/lib` inventory.
- Produces: root property `postgresql.version=42.7.14`, server runtime dependency `org.postgresql:postgresql`, and positive exact-JAR assertions for `postgresql-42.7.14.jar`.

- [ ] **Step 1: Set the resolved child issue to In Progress and establish isolated Maven paths**

Create and retain one task-local pair with `mktemp -d /tmp/cubitus-phase0-5-maven-home.XXXXXX` and `mktemp -d /tmp/cubitus-phase0-5-maven-repository.XXXXXX`. Every host Maven command in this task uses:

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=$PHASE_MAVEN_HOME" \
  mvn -Dmaven.repo.local="$PHASE_MAVEN_REPOSITORY" ...
```

- [ ] **Step 2: Write the failing WAR assertions first**

In `verify-war.sh`, add checks that the parsed Maven runtime inventory and extracted `WEB-INF/lib` each contain exactly one filename `postgresql-42.7.14.jar`. Keep the existing exact set comparison and all CUP, JavaCC, Servlet/JSP, license, and HealthServlet checks unchanged.

- [ ] **Step 3: Build the pre-driver server and prove the new verifier fails for the expected reason**

Run:

```bash
env -u MAVEN_ARGS MAVEN_OPTS="-Duser.home=$PHASE_MAVEN_HOME" \
  mvn -Dmaven.repo.local="$PHASE_MAVEN_REPOSITORY" \
  -pl server -am clean package
server/src/test/scripts/verify-war.sh
```

Expected: Maven succeeds; `verify-war.sh` fails because `postgresql-42.7.14.jar` is absent, not because an existing packaging invariant failed.

- [ ] **Step 4: Add the minimum Maven dependency change**

Add `<postgresql.version>42.7.14</postgresql.version>` with the existing dependency-version properties in `pom.xml`. Add `org.postgresql:postgresql:${postgresql.version}` with `<scope>runtime</scope>` to `server/pom.xml`; do not modify `mondrian/pom.xml`.

- [ ] **Step 5: Rebuild and verify green packaging**

Run the isolated `mvn -pl server -am clean package` command again, then run:

```bash
server/src/test/scripts/verify-war.sh
```

Expected: Maven reactor `BUILD SUCCESS`; server unit tests have zero failures/errors; verifier prints its PASS line; runtime inventory and WAR each contain exactly one pgJDBC 42.7.14 JAR.

- [ ] **Step 6: Review and commit**

Run `git diff --check`, inspect the three-file diff, and perform requirements, code-quality, and verification review. Resolve findings and rerun focused verification. Commit only the three files:

```bash
git add pom.xml server/pom.xml server/src/test/scripts/verify-war.sh
git commit -m "build: package PostgreSQL JDBC runtime (#<resolved-task-1-issue>)"
git rev-parse HEAD
```

Remove only the two validated task-local `mktemp` Maven directories and assert they no longer exist. Comment the full SHA and verification on the child issue; keep it open and In Progress.

### Task 2: Add Deterministic Fixtures and Structural XMLA Validation

**GitHub child issue:** `Phase 0.5: Add deterministic Hello-World OLAP fixtures`

**Files:**
- Create: `server/src/test/resources/hello-world/init.sql`
- Create: `server/src/test/resources/hello-world/HelloWorld.xml`
- Create: `server/src/test/resources/hello-world/discover-members.xml`
- Create: `server/src/test/resources/hello-world/execute-sales.xml`
- Create: `server/src/test/resources/hello-world/expected-results.json`
- Create: `server/src/test/scripts/verify-hello-world-response.py`

**Interfaces:**
- Consumes: approved datasource/catalog/cube/member names and exact totals from the spec.
- Produces CLI commands:
  - `verify-hello-world-response.py self-test`
  - `verify-hello-world-response.py write-datasource OUTPUT`, reading the password only from `HELLO_WORLD_DB_PASSWORD`
  - `verify-hello-world-response.py discover RESPONSE EXPECTED_JSON`
  - `verify-hello-world-response.py execute RESPONSE EXPECTED_JSON`
- Produces committed expected JSON with a `discover.members` set and an `execute.cells` coordinate map keyed by Product and Measure unique names.

- [ ] **Step 1: Set the resolved child issue to In Progress and write parser self-tests first**

Create the Python CLI with `validate_discover`, `validate_execute`, and `write_datasource` stubs raising `NotImplementedError`. Add a `self-test` command that constructs temporary XML and asserts:

- a SOAP 1.1 Fault returned with HTTP-success-shaped XML is rejected;
- reordered Axis0 and Axis1 tuples still map `CellOrdinal` with Axis0 varying fastest;
- duplicate, missing, and out-of-range cells are rejected;
- numeric values compare through `Decimal`, not formatted strings.

- [ ] **Step 2: Run the self-test and prove red**

Run:

```bash
python3 server/src/test/scripts/verify-hello-world-response.py self-test
```

Expected: nonzero exit from `NotImplementedError`, proving the parser behavior is not implemented.

- [ ] **Step 3: Add the exact credential-free fixtures**

Create the SQL, Mondrian schema, SOAP requests, and expected JSON exactly from the spec:

- Widget facts `(2,10.00)` and `(3,15.00)` → Quantity 5, Sales Amount 25.00;
- Gadget facts `(4,40.00)` and `(3,20.00)` → Quantity 7, Sales Amount 60.00;
- All Products → Quantity 12, Sales Amount 85.00;
- DISCOVER restrictions through `[Product].[Product]`;
- EXECUTE query with two measures and `Union({[Product].[All Products]}, [Product].[Product].Members)`.

All XML fixtures must parse with `ElementTree`; JSON must parse with `json`; no fixture contains credentials.

- [ ] **Step 4: Implement the minimum structural validator**

Use only `argparse`, `json`, `decimal.Decimal`, `os`, `pathlib`, `secrets`, `tempfile`, and `xml.etree.ElementTree` as needed. Fail closed on wrong namespaces, response type, SOAP Fault, duplicate/extra/missing members, unexpected axes/tuples, invalid ordinals, missing cells, and unequal Decimal values. Do not compare `FmtValue` or assume leaf order.

`write-datasource` reads `HELLO_WORLD_DB_PASSWORD` from the environment, requires it to be nonblank, writes XML with `ElementTree`, uses `JdbcDrivers=org.postgresql.Driver`, and never prints the password.

- [ ] **Step 5: Run focused green checks**

Run:

```bash
python3 server/src/test/scripts/verify-hello-world-response.py self-test
```

Also parse all committed XML and JSON fixtures using a short read-only Python standard-library command. Expected: self-test PASS (which necessarily compiles the script), every fixture parses, and a repository search finds no JDBC password or credential-bearing datasource fixture. Do not run a command that creates repository-local `__pycache__` artifacts.

- [ ] **Step 6: Review and commit**

Run `git diff --check`, inspect all six new files, and perform requirements, code-quality, and verification review. Resolve findings and rerun the self-test. Commit:

```bash
git add server/src/test/resources/hello-world \
  server/src/test/scripts/verify-hello-world-response.py
git commit -m "test: add deterministic OLAP fixtures (#<resolved-task-2-issue>)"
git rev-parse HEAD
```

Comment the full SHA and verification on the child issue; keep it open and In Progress.

### Task 3: Add Configured PostgreSQL/XMLA Container Acceptance

**GitHub child issue:** `Phase 0.5: Add configured XMLA container acceptance`

**Files:**
- Create: `compose.hello-world.yaml`
- Create: `server/src/test/scripts/verify-hello-world.sh`

**Interfaces:**
- Consumes: Task 1's runtime pgJDBC JAR and Task 2's fixtures and Python CLI.
- Produces: `verify-hello-world.sh`, a no-argument configured acceptance command that leaves no project container, network, volume, response, log, credential, or temporary directory.

- [ ] **Step 1: Set the resolved child issue to In Progress and write the acceptance verifier first**

Create executable `verify-hello-world.sh` with assertions for prerequisites, exact fixture paths, port availability, temporary credential generation, structural datasource generation, clean Compose build, PostgreSQL health, Cubitus health, localhost-only publication, exact deployed pgJDBC JAR, DISCOVER, EXECUTE, diagnostics, and checked teardown. Point it at the not-yet-created `compose.hello-world.yaml`.

Honor caller-overridable `CUBITUS_HOST_PORT`; when unset choose the first free localhost port in 18080–18089, and fail clearly for an explicitly occupied port. Replace the inherited mapping with `ports: !override`. After startup require authoritative `docker compose ... port cubitus 8080` output to be exactly `127.0.0.1:<selected-port>`, derive every request URL from it, and print `Cubitus verification endpoint: http://localhost:<port>`.

- [ ] **Step 2: Prove the acceptance verifier is red before adding topology**

Run:

```bash
bash -n server/src/test/scripts/verify-hello-world.sh
server/src/test/scripts/verify-hello-world.sh
```

Expected: shell syntax passes; acceptance exits before creating infrastructure because `compose.hello-world.yaml` is missing.

- [ ] **Step 3: Add the minimum committed Compose override**

Add exact image `postgres:17.11-alpine3.24`, no PostgreSQL `ports`, one named data volume, read-only initialization SQL, required environment substitutions, and a healthcheck combining `pg_isready` with a query that proves exactly two Product rows. Extend only the composed Cubitus service with `condition: service_healthy`, `CUBITUS_DATASOURCES`, and a read-only temporary configuration mount. Do not edit `compose.yaml`.

- [ ] **Step 4: Verify static Compose and secret boundaries**

With nonsecret throwaway environment values and a temporary existing config directory, run:

```bash
docker compose -f compose.yaml -f compose.hello-world.yaml config
```

Expected: valid two-service configuration; Cubitus publishes exactly once on `127.0.0.1:<selected-port>` to container port 8080; PostgreSQL has no published port; image tag is exact; generated configuration mount is read-only. Remove the temporary static-check directory.

- [ ] **Step 5: Run live configured acceptance**

Run:

```bash
server/src/test/scripts/verify-hello-world.sh
```

Expected PASS evidence:

- clean image build succeeds;
- PostgreSQL reaches healthy within the approved bound and seed query succeeds;
- Cubitus starts after PostgreSQL and `/health` is 200/OK;
- `/xmla` is not the degraded 503 response;
- MDSCHEMA_MEMBERS returns exactly Widget and Gadget;
- EXECUTE returns exactly Sales Amount/Quantity by All Products, Widget, and Gadget;
- six Decimal cells equal 85/12, 25/5, and 60/7;
- exactly one `postgresql-42.7.14.jar` exists in deployed `WEB-INF/lib`;
- checked teardown leaves no project container, network, volume, or temporary directory.

- [ ] **Step 6: Exercise failure and signal teardown**

Use a focused shell check that starts the verifier far enough to create project resources, then separately forces one validation failure, sends `INT`, and sends `TERM`. For each case, use a unique Compose project name and assert:

- the verifier returns nonzero and preserves the original failure or signal-derived status;
- no project container, network, or volume remains;
- no temporary credential, datasource configuration, response, log, or working directory remains;
- cleanup failures are reported and cannot turn a failing run into success.

Keep every wait bounded and remove the focused test's own disposable files.

- [ ] **Step 7: Debug without weakening the contract if needed**

For any unexpected Maven, image, PostgreSQL, servlet, XMLA, MDX, parsing, or cleanup failure, invoke `superpowers:systematic-debugging`, capture the actual cause, and fix only within the approved files. Stop for architecture approval before any Mondrian-core, default Compose, servlet, authentication, or scope change.

- [ ] **Step 8: Review and commit**

Run `git diff --check`; inspect both files for credential output, unbounded waits, broad cleanup targets, floating tags, host PostgreSQL exposure, and default-Compose coupling. Perform requirements, code-quality, and verification review and rerun configured acceptance after fixes. Commit:

```bash
git add compose.hello-world.yaml server/src/test/scripts/verify-hello-world.sh
git commit -m "test: verify configured XMLA OLAP flow (#<resolved-task-3-issue>)"
git rev-parse HEAD
```

Comment the full SHA and verification on the child issue; keep it open and In Progress.

### Task 4: Run the Complete Gate, Update Documentation, and Review the Branch

**GitHub child issue:** `Phase 0.5: Verify and document the Hello-World OLAP gate`

**Files:**
- Modify: `docs/docker-xmla-server.md:115-120`
- Review only: every file changed since the plan base commit

**Interfaces:**
- Consumes: all three implementation tasks and both independent container verifiers.
- Produces: accurate operator documentation, complete local verification evidence, and a whole-branch review with no unresolved Critical or Important finding.

- [ ] **Step 1: Set the resolved child issue to In Progress and prove documentation is stale**

Run a focused search showing the operator guide still says JDBC/configured XMLA/MDX are unverified. Expected: the old `Next milestone` statements match, establishing the documentation red condition.

- [ ] **Step 2: Update the operator guide minimally**

Document the verified Hello-World acceptance command, internal-only PostgreSQL topology, exact pinned test image and pgJDBC version, generated temporary credential boundary, and the distinction between degraded and configured verification. Do not present the test PostgreSQL service as production topology or promise authentication/TLS/readiness behavior.

- [ ] **Step 3: Review and commit the documentation task**

Run `git diff --check`, review the operator text against the approved spec, and commit only the operator document:

```bash
git add docs/docker-xmla-server.md
git commit -m "docs: describe Hello-World OLAP validation (#<resolved-task-4-issue>)"
git rev-parse HEAD
```

- [ ] **Step 4: Run final isolated Maven/package verification**

Create fresh milestone-final Maven home and repository paths with `mktemp -d`, then run:

```bash
env -u MAVEN_ARGS MAVEN_OPTS="-Duser.home=$FINAL_MAVEN_HOME" \
  mvn -Dmaven.repo.local="$FINAL_MAVEN_REPOSITORY" \
  -pl server -am clean package
server/src/test/scripts/verify-war.sh
python3 server/src/test/scripts/verify-hello-world-response.py self-test
```

Expected: reactor `BUILD SUCCESS`; server Surefire reports 18 tests with zero failures/errors/skips; WAR verifier PASS; parser self-test PASS. Record any additional reactor test counts from the fresh Maven output rather than assuming them.

Remove only the two validated milestone-final `mktemp` Maven directories and assert they no longer exist.

- [ ] **Step 5: Run both independent clean container acceptances**

Run in this order:

```bash
server/src/test/scripts/verify-container.sh
server/src/test/scripts/verify-hello-world.sh
```

Expected: both PASS. After the degraded verifier, independently query Docker labels to confirm that no test container, network, or volume remains while preserving its established `/tmp/cubitus-docker-maven-home/evidence/compose-build.log` evidence behavior. After the configured verifier, query Docker labels and temporary-path checks to confirm that no project container, network, volume, credential, configuration, response, log, or working directory remains. Confirm configured Cubitus was published only on its selected `127.0.0.1:<host-port>` and PostgreSQL had no host port.

- [ ] **Step 6: Perform whole-branch review against the approved base**

Review `git diff <starting-plan-commit>..HEAD` against the spec and plan. Confirm:

- no Mondrian-core, `mondrian/pom.xml`, default `compose.yaml`, Dockerfile, servlet, `.vscode/`, or `docs/architecture/` change;
- no credential or generated temporary artifact;
- no host project-specific dependency;
- tests prove the actual `/xmla` deployed-container path;
- exact versions, values, cleanup, and documentation match the spec.

Dispatch a fresh whole-branch reviewer. Resolve every Critical or Important finding and rerun affected verification. Record any remaining Minor finding explicitly.

If review fixes require code or documentation changes, commit each focused fix against the owning child issue, rerun affected verification, and repeat the relevant review before handoff.

- [ ] **Step 7: Record local-only GitHub status without closing anything**

Comment on every child issue with its full commit SHA and verification. Add concise comments to the deliverable and phase-tracking issues stating that implementation and verification are complete locally and await push/PR/merge. Keep phase, deliverable, and all child issues open and `In Progress`; do not set child issues to Done.

- [ ] **Step 8: Final no-push handoff evidence**

Run and retain:

```bash
git status --short --branch
git log --oneline --decorate <approved-base>..HEAD
git diff --check <approved-base>..HEAD
git worktree list
```

Report full SHAs from `git rev-parse` only. Confirm no push, PR, merge, issue closure, host PostgreSQL installation, Maven-user-configuration access, credential commit, or user-owned-file modification occurred.

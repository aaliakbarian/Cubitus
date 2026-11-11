# Phase 1 Lightweight Docker Compose Foundation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Keep the default runtime Cubitus-only while making its localhost host port configurable, statically proving the Compose contract, and allowing degraded acceptance to run safely on a caller-selected port.

**Architecture:** Retain the current single-service Compose model and change only the host-side port interpolation. Add one self-contained static verifier that renders normalized Compose JSON and validates it with Python's standard library, then minimally adapt the existing degraded verifier to validate a selected port and derive all probes from Docker's authoritative mapping. Keep product code, Phase 0.5 configured acceptance, images, dependencies, and runtime semantics unchanged.

**Tech Stack:** Docker Compose v5 `config --format json`, Bash, Python 3 standard library, existing POSIX utilities, Docker runtime acceptance, Markdown operator documentation

**Spec:** `docs/superpowers/specs/2026-11-10-phase-1-lightweight-compose-foundation-design.md`

## Global Constraints

- Begin implementation from the user-created isolated worktree and record its starting full SHA as `BASE_SHA`; do not implement on `main` or `master`.
- Default `docker compose up` must resolve exactly one service, `cubitus`.
- Publish `127.0.0.1:${CUBITUS_HOST_PORT:-8080}:8080`; never broaden the bind address to `0.0.0.0`.
- An unset or empty `CUBITUS_HOST_PORT` resolves to host port `8080`; an explicit valid value resolves to that port; container port remains `8080`.
- Never stop, restart, or reconfigure an unrelated process or container to obtain a port.
- Add no Redis, Keycloak, OIDC/JWT, OpenResty/Nginx, REST gateway, permanent PostgreSQL, metadata persistence, MOLAP infrastructure, or placeholder profile.
- Add no product volume, explicit global network name, explicit container name, arbitrary resource limit, restart policy, readiness endpoint, runtime health client, committed `.env`, or credential.
- Add no new host package or verifier dependency. The static verifier may use Bash, Docker Compose, Python 3, `mktemp`, and existing standard utilities; it must use neither `jq` nor `rg`.
- Remove the degraded verifier's five existing `rg` calls only by equivalent `grep` expressions already used by that script; do not generalize this into repository-wide prerequisite cleanup.
- Preserve `/health` as liveness-only and preserve every existing degraded XMLA, runtime, filesystem, dependency, license, log, secret, shutdown, and cleanup assertion.
- Keep `compose.hello-world.yaml`, `verify-hello-world.sh`, all Phase 0.5 fixtures, pgJDBC, XMLA behavior, `Dockerfile`, Maven POMs, Mondrian, server Java code, and `web.xml` unchanged unless static evidence proves an incompatibility; stop for approval before crossing that boundary.
- Keep `.vscode/**`, `docs/architecture/**`, `README.md`, and `master` untouched.
- Do not install project infrastructure on WSL. Use project-scoped Docker/Compose resources, localhost-only developer exposure, internal-only future infrastructure, and checked teardown.
- Do not run host Maven. Docker's existing clean builder remains the only Maven execution used by container acceptance.
- Runtime verification must use a verified-free caller-selected port when `8080` is occupied and must never modify the port owner.
- The current host lacks `rg`; do not install it. Prior completed Phase 0.5 runtime acceptance remains valid, and its live rerun is conditional on the prerequisite already being available.

## Review Focus

1. **Local `.env`, inherited shell state, or an explicitly empty value changes the default:** Task 1 disables env-file loading and asserts both unset and empty `CUBITUS_HOST_PORT` resolve to `8080`.
2. **An alternate port changes bind address or container target:** Task 1 renders with `CUBITUS_HOST_PORT=18080` and reasserts `127.0.0.1`, target `8080`, and TCP.
3. **Malformed or out-of-range input reaches Docker:** Task 2 exercises non-decimal, zero, and greater-than-65535 values and requires failure before Docker or temporary setup.
4. **An occupied port causes interference:** Task 2 holds an owned localhost listener, requires pre-Docker failure, and confirms the listener remains alive.
5. **Default interpolation breaks Phase 0.5 `!override`:** Tasks 1 and 3 statically render both Compose files and assert the test topology, exact Cubitus override, and unexposed PostgreSQL without editing Phase 0.5 files.

## File Map

- Modify `compose.yaml`: interpolate only the localhost host port.
- Create `server/src/test/scripts/verify-compose-config.sh`: own non-starting static assertions for the default Compose model.
- Modify `server/src/test/scripts/verify-container.sh`: validate/export the selected port, use Docker's inspected mapping, and replace its five `rg` calls with equivalent `grep` calls.
- Modify `docs/docker-xmla-server.md`: remain the single operator source for port selection, Windows access, isolation, prerequisites, and deferred-service conventions.
- Leave `README.md` unchanged because it already points to the operator guide.

---

### Task 1: Add the Static Compose Port Contract

**Proposed child issue:** `Phase 1: add static Compose foundation verification`

**Acceptance criteria:**

- Unset and explicitly empty resolution contain only `cubitus`, bound to `127.0.0.1:8080` with target `8080`.
- `CUBITUS_HOST_PORT=18080` changes only the published host port.
- No product volume, explicit global network, or container name appears.
- The verifier starts no service and requires neither `jq` nor `rg`.
- The Phase 0.5 override still statically resolves its two-service topology and localhost-only Cubitus mapping.

**Files:**

- Create: `server/src/test/scripts/verify-compose-config.sh`
- Modify: `compose.yaml:7-8`
- Test: `server/src/test/scripts/verify-compose-config.sh`

**Interfaces:**

- Consumes: `compose.yaml`, optional `CUBITUS_HOST_PORT`, and normalized Docker Compose JSON.
- Produces: an executable no-argument verifier returning `0` only when unset, empty, and alternate models match the approved contract.
- Produces for Task 2: Compose interpolation from the exported `CUBITUS_HOST_PORT` with `${VAR:-default}` semantics.

- [ ] **Step 1: Create the failing verifier before changing Compose**

Create `server/src/test/scripts/verify-compose-config.sh` with `set -euo pipefail`, a no-arguments check, repository-root normalization, prerequisite checks for `docker`, `python3`, `mktemp`, and `rm`, a validated `/tmp/cubitus-compose-config.XXXXXXXX` directory, and an EXIT trap that removes only that directory.

Render without starting services:

```bash
env -u CUBITUS_HOST_PORT docker compose \
  --project-name cubitus-compose-contract \
  --env-file /dev/null -f compose.yaml config --format json

CUBITUS_HOST_PORT= docker compose \
  --project-name cubitus-compose-contract \
  --env-file /dev/null -f compose.yaml config --format json

CUBITUS_HOST_PORT=18080 docker compose \
  --project-name cubitus-compose-contract \
  --env-file /dev/null -f compose.yaml config --format json
```

Parse all three saved JSON files in one `python3 -B` invocation. Define:

```python
def assert_model(model: dict, published: str) -> None:
    """Assert the exact approved single-service Compose model."""
```

Require these assertions for every model:

```python
set(model["services"]) == {"cubitus"}
len(model["services"]["cubitus"]["ports"]) == 1
port["host_ip"] == "127.0.0.1"
port["published"] == published
port["target"] == 8080
port["protocol"] == "tcp"
"container_name" not in model["services"]["cubitus"]
not model.get("volumes")
set(model.get("networks", {})) == {"default"}
model["networks"]["default"]["name"] == "cubitus-compose-contract_default"
not model["networks"]["default"].get("external", False)
set(model["services"]["cubitus"].get("networks", {})) == {"default"}
```

Call it with `"8080"` for both unset and empty renders and `"18080"` for the alternate render. Print a PASS line only after all three pass.

- [ ] **Step 2: Make the verifier executable and prove red**

Run:

```bash
chmod +x server/src/test/scripts/verify-compose-config.sh
bash -n server/src/test/scripts/verify-compose-config.sh
server/src/test/scripts/verify-compose-config.sh
```

Expected: syntax passes; unset and empty renders pass, then the verifier fails because the fixed mapping still publishes `8080` in the alternate render. Cleanup removes its temporary directory. No Docker resource is created.

- [ ] **Step 3: Implement the minimum Compose change**

Change only the existing port string:

```yaml
ports:
  - "127.0.0.1:${CUBITUS_HOST_PORT:-8080}:8080"
```

Add no services, profiles, environment entries, networks, volumes, healthchecks, dependencies, limits, restart policy, or container names.

- [ ] **Step 4: Run the focused verifier to green**

Run:

```bash
bash -n server/src/test/scripts/verify-compose-config.sh
server/src/test/scripts/verify-compose-config.sh
```

Expected: PASS; unset and empty values resolve `127.0.0.1:8080 -> 8080`, alternate resolves `127.0.0.1:18080 -> 8080`, and no Docker resource is created.

- [ ] **Step 5: Prove no forbidden verifier dependency**

Run:

```bash
if grep -Eq '(^|[[:space:]])(jq|rg)([[:space:]]|$)' \
  server/src/test/scripts/verify-compose-config.sh; then
  echo 'unexpected jq/rg dependency' >&2
  exit 1
fi
```

Expected: exit `0`, no output.

- [ ] **Step 6: Statically prove Phase 0.5 compatibility**

Render both Compose files using project `cubitus-hello-world-contract`, `--env-file /dev/null`, `CUBITUS_HOST_PORT=18080`, `HELLO_WORLD_DB_NAME=hello_world`, `HELLO_WORLD_DB_USER=cubitus_test`, `HELLO_WORLD_DB_PASSWORD=static-not-a-secret`, and `HELLO_WORLD_CONFIG_DIR=/tmp`.

Parse the JSON with Python and assert:

```python
set(model["services"]) == {"cubitus", "postgres"}
model["services"]["cubitus"]["ports"] == [{
    "mode": "ingress",
    "host_ip": "127.0.0.1",
    "target": 8080,
    "published": "18080",
    "protocol": "tcp",
}]
not model["services"]["postgres"].get("ports")
set(model.get("volumes", {})) == {"hello-world-data"}
```

Expected: PASS without `build`, `create`, `run`, or `up`. Remove the temporary JSON. If the mapping is appended rather than replaced, stop for approval instead of editing Phase 0.5 files.

- [ ] **Step 7: Review Task 1**

Requirements: compare resolved assertions with spec sections 6, 8, 15, and 17. Quality: verify fail-closed parsing, quoting, validated temporary cleanup, and no text-fragment YAML checks. Verification: confirm the red cause was the old fixed mapping and the green run created no Docker resources.

- [ ] **Step 8: Commit Task 1 in the implementation worktree**

After the user creates the issue, substitute its resolved number:

```bash
git add compose.yaml server/src/test/scripts/verify-compose-config.sh
git diff --cached --check
git commit -m "test: verify configurable Compose publication (#<ISSUE_NUMBER>)"
git rev-parse HEAD
```

Record the full SHA.

---

### Task 2: Make Degraded Acceptance Port-Selectable

**Proposed child issue:** `Phase 1: support collision-safe degraded container acceptance`

**Acceptance criteria:**

- Default is `8080`; a valid caller-selected port works; invalid input fails before Docker.
- An occupied port fails clearly without affecting its owner.
- Docker's inspected localhost mapping supplies every health/XMLA endpoint.
- Every existing degraded runtime, filesystem, dependency, license, log, secret, shutdown, and cleanup check remains.
- The directly modified verifier's five `rg` calls become equivalent `grep` calls.

**Files:**

- Modify: `server/src/test/scripts/verify-container.sh:1-103,258-280`
- Test: focused shell/source checks and the existing runtime acceptance

**Interfaces:**

- Consumes: optional `CUBITUS_HOST_PORT`, Task 1 Compose interpolation, and Docker's inspected `HostIp:HostPort` mapping.
- Produces: exported normalized decimal `CUBITUS_HOST_PORT`, `endpoint="http://$published"`, and unchanged checked-teardown success behavior.
- Produces for Task 3: verified default/alternate operator commands.

- [ ] **Step 1: Prove the current source fails the port contract**

Run:

```bash
test "$(grep -Fc 'http://127.0.0.1:8080' \
  server/src/test/scripts/verify-container.sh)" -eq 0
```

Expected: FAIL because hard-coded health/XMLA URLs remain. Do not run the old verifier just to produce red.

- [ ] **Step 2: Add early validation and preflight**

Immediately after `set -euo pipefail`, before project name, temporary directory, trap, or Compose resource:

- default empty/unset `CUBITUS_HOST_PORT` to `8080`;
- require one through five ASCII decimal digits;
- normalize with base-10 arithmetic so leading zeroes are not octal;
- require `1..65535` and export the normalized value;
- probe only `127.0.0.1:$CUBITUS_HOST_PORT` using Bash `/dev/tcp`;
- on occupation, close the descriptor and fail with `Host port 127.0.0.1:<port> is already in use; set CUBITUS_HOST_PORT to another free localhost port.`

Invalid or occupied input must invoke neither Docker nor temporary setup.

- [ ] **Step 3: Use Docker's authoritative mapping for every probe**

Retain the existing `docker inspect` expression, then use:

```bash
test "$published" = "127.0.0.1:$CUBITUS_HOST_PORT"
endpoint="http://$published"
printf 'Cubitus verification endpoint: http://localhost:%s\n' "${published##*:}"
```

Replace health readiness, health assertion, and both XMLA URLs with `"$endpoint/health"` or `"$endpoint/xmla"`. Do not change statuses, bodies, content types, timeouts, retries, request count, or log assertions.

- [ ] **Step 4: Remove only this verifier's `rg` dependency**

Replace the three fixed build-log calls `rg -Fq` with `grep -Fq`. Replace the two header-regex calls `rg -qi` with `grep -Eqi`. Keep patterns and files unchanged. Do not edit `verify-hello-world.sh` or modernize other scripts.

- [ ] **Step 5: Run syntax and source checks**

Run:

```bash
bash -n server/src/test/scripts/verify-container.sh
test "$(grep -Fc 'http://127.0.0.1:8080' \
  server/src/test/scripts/verify-container.sh)" -eq 0
test "$(grep -Ec '(^|[[:space:]])rg([[:space:]]|$)' \
  server/src/test/scripts/verify-container.sh)" -eq 0
grep -Fq 'endpoint="http://$published"' \
  server/src/test/scripts/verify-container.sh
```

Expected: PASS.

- [ ] **Step 6: Test invalid input before Docker**

Create a temporary `docker` stub first in `PATH` that records invocations and exits nonzero. For `abc`, `0`, and `65536`, run the verifier and require nonzero status, an invalid-port diagnostic, no stub invocation, no Compose resource, and no verifier temporary directory. Remove the stub directory afterward. Do not contact the Docker daemon.

- [ ] **Step 7: Test occupation with an owned listener**

Start a bounded Python standard-library listener on `127.0.0.1:0`, record its selected port in a protected temporary file, and run the verifier against it with the Docker stub. Require the occupied-port diagnostic before Docker, confirm the owned listener remains alive, then terminate only that listener and remove its files.

- [ ] **Step 8: Run degraded acceptance on a free alternate port**

Select a free localhost port with a short Python bind-to-zero probe, export it as `CUBITUS_HOST_PORT`, and run:

```bash
server/src/test/scripts/verify-container.sh
```

Expected: selected localhost endpoint printed; existing Cubitus-only build/runtime assertions pass; checked cleanup leaves no project container, network, volume, or temporary directory.

- [ ] **Step 9: Run the default path only when `8080` is free**

Probe `127.0.0.1:8080` with Python.

- If free, run `env -u CUBITUS_HOST_PORT server/src/test/scripts/verify-container.sh` and require `http://localhost:8080`, PASS, and cleanup.
- If occupied, record `default runtime path deferred: 127.0.0.1:8080 owned elsewhere`; do not inspect or modify the owner. Task 1 remains the static proof of default interpolation.

- [ ] **Step 10: Review Task 2**

Requirements: every URL derives from `$published`, input failure precedes setup, and later assertions are unchanged. Quality: compare each `rg` replacement for equivalent fixed/extended-regex behavior and keep validation Bash-only. Verification: retain evidence for invalid, occupied, alternate, conditional default, and cleanup paths.

- [ ] **Step 11: Commit Task 2 in the implementation worktree**

```bash
git add server/src/test/scripts/verify-container.sh
git diff --cached --check
git commit -m "test: support alternate degraded acceptance port (#<ISSUE_NUMBER>)"
git rev-parse HEAD
```

Record the full SHA.

---

### Task 3: Document and Regress the Lightweight Foundation

**Proposed child issue:** `Phase 1: document and regress the lightweight Compose foundation`

**Acceptance criteria:**

- The operator guide explains the lightweight default, configurable localhost port, Windows access, collision policy, isolation, and deferred-service conventions.
- It distinguishes the `grep`-only degraded verifier from the still-`rg`-requiring configured verifier.
- Static and available runtime checks pass without host installation or unrelated-project interference.
- Phase 0.5 and product/application boundaries remain unchanged.

**Files:**

- Modify: `docs/docker-xmla-server.md:14-40,109-164`
- Verify unchanged: `README.md`, `compose.hello-world.yaml`, `verify-hello-world.sh`, `Dockerfile`, `mondrian/**`, `server/src/main/**`, Phase 0.5 fixtures, Maven POMs

**Interfaces:**

- Consumes: Task 1 static command and Task 2 default/alternate degraded behavior.
- Produces: the single operator source of truth for Phase 1 and its prerequisites.

- [ ] **Step 1: Prove the current guide lacks the contract**

Run these independently:

```bash
grep -Fq 'CUBITUS_HOST_PORT=18080 docker compose up' docs/docker-xmla-server.md
grep -Fq 'verify-compose-config.sh' docs/docker-xmla-server.md
grep -Fq 'unrelated products' docs/docker-xmla-server.md
```

Expected: at least the first two fail.

- [ ] **Step 2: Update only the operator guide**

Document:

- default `docker compose up` starts only Cubitus;
- default host port `8080` and `CUBITUS_HOST_PORT=18080 docker compose up`;
- stable container port `8080`, bind `127.0.0.1`, and Windows `http://localhost:<host-port>` access;
- occupied ports are handled by selecting another Cubitus port, never stopping the owner;
- implicit project networking, no global names, and no product volumes;
- liveness-only `/health` and later service-native healthchecks;
- future internal services stay unexposed and arrive only with consuming phases;
- deliberate service resource/restart policy and precise image-tag conventions;
- existing external configuration, credential, and cleanup boundaries;
- `verify-compose-config.sh` requires Compose and Python 3 but starts no service;
- `verify-container.sh` accepts optional `CUBITUS_HOST_PORT` and no longer needs `rg`;
- `verify-hello-world.sh` remains separate and still requires ripgrep.

Correct stale Phase 0.5 wording that default `compose.yaml` is unchanged and degraded acceptance always uses `localhost:8080`. Do not duplicate detail into `README.md`.

- [ ] **Step 3: Run focused documentation and syntax checks**

Run:

```bash
grep -Fq 'CUBITUS_HOST_PORT=18080 docker compose up' docs/docker-xmla-server.md
grep -Fq 'server/src/test/scripts/verify-compose-config.sh' docs/docker-xmla-server.md
grep -Fq '127.0.0.1' docs/docker-xmla-server.md
grep -Fq 'liveness' docs/docker-xmla-server.md
grep -Fq 'ripgrep' docs/docker-xmla-server.md
bash -n server/src/test/scripts/verify-compose-config.sh
bash -n server/src/test/scripts/verify-container.sh
bash -n server/src/test/scripts/verify-hello-world.sh
```

Expected: PASS.

- [ ] **Step 4: Run complete static regression**

Run `server/src/test/scripts/verify-compose-config.sh`, then repeat Task 1's combined Compose JSON render and structural assertions. Expected: PASS without creating Docker resources.

- [ ] **Step 5: Run available runtime regression without installing packages**

Run Task 2's degraded verifier on a free alternate port and on default `8080` only when free. Require checked cleanup after every run.

For Phase 0.5:

```bash
if command -v rg >/dev/null 2>&1; then
  server/src/test/scripts/verify-hello-world.sh
else
  echo 'DEFERRED: configured Hello-World rerun requires existing ripgrep; prior completed acceptance remains authoritative.'
fi
```

Do not install `rg`. If run, require normal DISCOVER, EXECUTE, exact cells, pgJDBC, publication, and cleanup evidence. If deferred, retain `bash -n` plus combined static compatibility evidence and report the deferral rather than treating it as a regression failure.

- [ ] **Step 6: Perform task and whole-branch review**

With `BASE_SHA` set to the implementation worktree's starting SHA, review `BASE_SHA..HEAD` plus Task 3 changes:

- every design section maps to a task;
- only `compose.yaml`, the two planned verifier paths, and the operator guide change;
- no later-phase service/profile, product volume, global name, readiness/application/Mondrian/Maven change, credential, or `.env` appears;
- Phase 0.5 override, verifier, fixtures, pgJDBC, and XMLA behavior have no diff;
- no command affected an unrelated project and all endpoints remain localhost-only;
- static, invalid, occupied, available runtime, syntax, and cleanup evidence is present;
- commands and prerequisites in documentation match verified behavior.

Run:

```bash
git diff --check "$BASE_SHA"
git status --short --branch
git diff --stat "$BASE_SHA"
git diff --name-only "$BASE_SHA"
```

Expected: no whitespace errors; only approved files; `.vscode/` and `docs/architecture/` remain untouched.

- [ ] **Step 7: Commit Task 3 in the implementation worktree**

```bash
git add docs/docker-xmla-server.md
git diff --cached --check
git commit -m "docs: describe lightweight Compose foundation (#<ISSUE_NUMBER>)"
git rev-parse HEAD
```

Record the full SHA, then rerun whole-branch diff, status, log, and scope checks without pushing or merging.

## Proposed GitHub Child-Issue Mapping

1. `Phase 1: add static Compose foundation verification` — Task 1; interpolation, non-starting structural verification, and Phase 0.5 override compatibility.
2. `Phase 1: support collision-safe degraded container acceptance` — Task 2; selected-port safety, authoritative endpoint use, preserved assertions, and narrow `rg` removal.
3. `Phase 1: document and regress the lightweight Compose foundation` — Task 3; operator contract, available regression, cleanup evidence, and whole-branch review.

These issues are independently reviewable and each produces a coherent tested deliverable. Splitting configuration from its static verifier would make either incomplete; splitting documentation from final regression would create an issue with no meaningful independent acceptance gate.

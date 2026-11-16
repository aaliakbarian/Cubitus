# Phase 2 Security Foundation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Protect Cubitus XMLA with fail-closed OIDC bearer authentication and exact catalog-backed Mondrian role authorization, with an optional Keycloak development profile and deterministic end-to-end acceptance.

**Architecture:** A Jakarta Servlet filter validates bearer tokens through a server-only Nimbus provider and stores an immutable request attribute. The server-owned XMLA bridge scopes that identity to a secured connection factory and a secured `XmlaHandler`: provider-global metadata bypasses catalog membership only after authentication, while catalog/data requests resolve the exact `sub` to every matching `RoleMember` and apply Mondrian's existing role union. Keycloak remains an optional Compose profile; the default stack remains Cubitus-only.

**Tech Stack:** Java 17, Jakarta Servlet 6, Nimbus JOSE + JWT 10.10, inherited Mondrian XMLA/olap4j authorization, JUnit 4.13.2, Mockito 5.10.0, Maven, Tomcat 10.1.59, Docker Compose, Keycloak 26.8.2, Bash, and Python 3 standard library.

**Spec:** `docs/superpowers/specs/2026-11-16-phase-2-security-foundation-design.md`

**GitHub child issues:**

1. `#34 Phase 2: add OIDC bearer authentication foundation`
2. `#35 Phase 2: resolve authenticated subjects to Mondrian roles`
3. `#36 Phase 2: integrate authenticated roles with XMLA`
4. `#37 Phase 2: add Keycloak security development profile`
5. `#38 Phase 2: verify end-to-end XMLA authorization`

## Global Constraints

- Keep all authentication code and `com.nimbusds:nimbus-jose-jwt:10.10` in the `server` module; `mondrian/pom.xml` and `mondrian/**` remain unchanged.
- Trust exactly one configured issuer. The authorization identity is the validated, nonblank, no-surrounding-whitespace, case-sensitive `sub`.
- Ignore Keycloak roles/groups and never populate inherited `authenticatedUserGroups`; do not implement XMLA `Roles`, one-active-role selection, or a default/root fallback.
- `/xmla` always requires bearer authentication. `/health` stays public, liveness-only, and independent of Keycloak availability.
- `DISCOVER_PROPERTIES` and `DBSCHEMA_PROVIDER_TYPES` are the only provider-level membership-free rowsets. `MDSCHEMA_PROPERTIES` requires exactly one valid `CATALOG_NAME`; all future/unclassified connectionless rowsets fail closed.
- Missing or invalid mandatory XMLA catalog input remains a protocol/client fault, not `401` or `403`. A valid catalog plus zero matching roles is `403` with an XMLA access-denied SOAP fault.
- Reject SOAP `UsernameToken`, request JDBC username/password, and inherited/client role names. Preserve unrelated SOAP/XMLA Discover, Execute, BeginSession, Session, and EndSession behavior.
- Nimbus defaults are fixed: asymmetric allowlist (`RS256` in the profile), exact issuer/audience, required `exp`, optional `nbf`, 60-second skew, 2-second connect timeout, 3-second read timeout, 64 KiB response limit, one retry, five-minute JWK cache, 30-second refresh-ahead/rate-limit behavior, and unknown-`kid` refresh.
- Keycloak is `quay.io/keycloak/keycloak:26.8.2`, profile `security`, `start-dev --import-realm`, localhost-only `${KEYCLOAK_HOST_PORT:-18081}:8080`, internal management port `9000`, `mem_limit: 1g`, no persistent database/volume, no global names, and no Cubitus `depends_on`.
- Default `docker compose up` must still resolve to exactly `cubitus`; Keycloak and PostgreSQL never become default product services.
- Commit no password, access token, credential-bearing datasource, `.env`, or generated realm. Acceptance secrets and token responses live only under a validated mode-`0700` `/tmp` directory and are removed by checked teardown.
- Never install Keycloak, PostgreSQL, or project infrastructure directly on WSL. Never stop, restart, pause, or reconfigure unrelated containers. Publish only collision-safe localhost ports.
- Add no new host-tool prerequisite: security acceptance uses Bash, Docker/Compose, curl, Python 3, and standard utilities; it does not require `rg`, `jq`, or a host Keycloak/PostgreSQL client.
- Preserve Phase 0.5 deterministic warehouse assets and Phase 1 static Compose behavior. Reuse their validators instead of weakening or duplicating assertions.
- Host Maven commands must not read or use `~/.m2/settings.xml`, `~/.m2/settings-cubitus-bootstrap.xml`, or `~/.m2/repository-cubitus-bootstrap`. Before the first Maven step, create disposable paths:

  ```bash
  PHASE2_MAVEN_HOME="$(mktemp -d /tmp/cubitus-phase2-maven-home.XXXXXXXX)"
  PHASE2_MAVEN_REPO="$(mktemp -d /tmp/cubitus-phase2-maven-repo.XXXXXXXX)"
  phase2_mvn() {
    env -u MAVEN_ARGS \
      MAVEN_OPTS="-Duser.home=$PHASE2_MAVEN_HOME" \
      mvn -Dmaven.repo.local="$PHASE2_MAVEN_REPO" "$@"
  }
  ```

- Run `superpowers:systematic-debugging` for unexpected Java, Maven, JWT/JWK, XMLA, WAR, Docker, Compose, or Keycloak failures. Do not weaken a security assertion to obtain green.
- Each task receives requirements, code-quality, and verification review before its focused commit. Stop for approval if any task appears to require a Mondrian-core change or broader architecture.

## Review Focus

1. **`Catalog` property conflicts with `MDSCHEMA_PROPERTIES/CATALOG_NAME`:** Task 3 requires a normal XMLA client/protocol fault before membership resolution, so authorization can never be checked against one catalog and executed against another.
2. **A new `RowsetDefinition` silently becomes connectionless:** Task 3 has an exhaustive classification test whose explicit sets must equal all current enum constants; an unclassified enum value is denied until reviewed.
3. **An unknown `kid` arrives while Keycloak is unavailable:** Tasks 1 and 5 require one bounded refresh attempt and `401`, while a still-cached known key may continue to validate.
4. **Role resolution or `setRoleNames` fails after an intermediate connection opens:** Task 2 asserts the connection closes on zero membership and on every resolver/application exception; no default/root connection escapes.
5. **Secrets or raw tokens enter diagnostics during partial startup/cleanup:** Tasks 4 and 5 exercise missing credentials, failed token acquisition, signal cleanup, and redacted failure logs while requiring complete resource/temp-file removal.

## File Map

### Task 1 / Issue #34 — authentication and runtime dependency boundary

- Modify `pom.xml`: centralize Nimbus version `10.10`.
- Modify `server/pom.xml`: add the server compile dependency only.
- Create `server/src/main/java/org/cubitus/server/security/AuthenticationProvider.java`: token-to-context contract.
- Create `server/src/main/java/org/cubitus/server/security/AuthenticationException.java`: typed coarse authentication failure.
- Create `server/src/main/java/org/cubitus/server/security/SecurityContext.java`: immutable issuer/subject and request attribute key.
- Create `server/src/main/java/org/cubitus/server/security/OidcConfiguration.java`: JVM-property/environment resolution and fixed validation defaults.
- Create `server/src/main/java/org/cubitus/server/security/NimbusAuthenticationProvider.java`: lazy discovery/JWK retrieval and JWT validation.
- Create `server/src/main/java/org/cubitus/server/security/BearerAuthenticationFilter.java`: `/xmla` HTTP authentication and `401` contract.
- Create `server/src/main/java/org/cubitus/server/security/RequestSecurityContext.java`: bounded request-thread scope used by later XMLA code.
- Create corresponding tests under `server/src/test/java/org/cubitus/server/security/`.
- Create `server/src/main/webapp/META-INF/licenses/NIMBUS-JOSE-JWT-APACHE-2.0-LICENSE.txt`.
- Modify `server/src/main/webapp/WEB-INF/web.xml`, `server/src/test/scripts/verify-war.sh`, and `Dockerfile`.

### Task 2 / Issue #35 — exact catalog membership and secured connections

- Create `RoleResolver.java`, `CatalogRoleResolver.java`, `AccessDeniedException.java`, and `SecuredConnectionFactory.java` under `server/src/main/java/org/cubitus/server/security/`.
- Create focused resolver/factory tests under `server/src/test/java/org/cubitus/server/security/`.

### Task 3 / Issue #36 — XMLA bridge and connectionless policy

- Create `XmlaRequestAuthorization.java` and `SecuredXmlaHandler.java` under the security package.
- Modify `server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java`.
- Modify `GuardedMondrianXmlaServletTest.java`; create focused handler/policy tests.

### Task 4 / Issue #37 — optional Keycloak profile

- Modify `compose.yaml` and `server/src/test/scripts/verify-compose-config.sh`.
- Create `server/src/test/resources/security/keycloak/cubitus-realm.json`.
- Add focused fixture/static-contract tests without starting services.

### Task 5 / Issue #38 — deterministic security acceptance and documentation

- Create the Phase 2 security catalog, XMLA fixtures, expected results, `verify-security.sh`, and `verify-security-response.py` under `server/src/test/`.
- Modify `verify-container.sh` and `verify-hello-world.sh` only for the now-mandatory bearer boundary and runtime Nimbus checks.
- Modify `docs/docker-xmla-server.md` and `README.md`.
- Run full Maven/WAR, degraded, configured-security, Compose, cleanup, and whole-branch verification.

---

### Task 1: Add OIDC Bearer Authentication Foundation (#34)

**Files:**

- Modify: `pom.xml`
- Modify: `server/pom.xml`
- Create: `server/src/main/java/org/cubitus/server/security/AuthenticationProvider.java`
- Create: `server/src/main/java/org/cubitus/server/security/AuthenticationException.java`
- Create: `server/src/main/java/org/cubitus/server/security/SecurityContext.java`
- Create: `server/src/main/java/org/cubitus/server/security/OidcConfiguration.java`
- Create: `server/src/main/java/org/cubitus/server/security/NimbusAuthenticationProvider.java`
- Create: `server/src/main/java/org/cubitus/server/security/BearerAuthenticationFilter.java`
- Create: `server/src/main/java/org/cubitus/server/security/RequestSecurityContext.java`
- Create: `server/src/test/java/org/cubitus/server/security/OidcConfigurationTest.java`
- Create: `server/src/test/java/org/cubitus/server/security/NimbusAuthenticationProviderTest.java`
- Create: `server/src/test/java/org/cubitus/server/security/BearerAuthenticationFilterTest.java`
- Create: `server/src/test/java/org/cubitus/server/security/RequestSecurityContextTest.java`
- Modify: `server/src/main/webapp/WEB-INF/web.xml`
- Modify: `server/src/test/scripts/verify-war.sh`
- Create: `server/src/main/webapp/META-INF/licenses/NIMBUS-JOSE-JWT-APACHE-2.0-LICENSE.txt`
- Modify: `Dockerfile`

**Interfaces:**

- Produces `AuthenticationProvider.authenticate(String bearerToken) -> SecurityContext`, throwing only a typed `AuthenticationException` to HTTP code.
- Produces immutable `SecurityContext(String issuer, String subject)` and `SecurityContext.REQUEST_ATTRIBUTE`, with no raw token, roles, groups, email, or username.
- Produces `OidcConfiguration.runtime()` and a package-private injectable loader implementing JVM-property-over-environment precedence for the four approved keys.
- Produces `BearerAuthenticationFilter(AuthenticationProvider)` for tests plus a public container constructor; successful requests receive the context attribute, while failures stop the chain with `401` and `WWW-Authenticate: Bearer`.
- Produces `RequestSecurityContext.open(SecurityContext) -> Scope`, `require() -> SecurityContext`, and idempotent `Scope.close()` for Tasks 2–3. Nested/reused scopes are rejected rather than overwriting an identity.

**Acceptance criteria:**

- Nimbus 10.10 is the only new default runtime JAR and exists only in the server dependency boundary.
- Every JWT signature/claim/algorithm/time/sub failure is coarse `401`; no token or claim content is returned or logged.
- Discovery/JWK access is lazy and bounded; known cached keys survive a short outage, unknown keys fail closed.
- `/health` has no filter mapping; `/xmla` does.
- WAR and image contain the exact Nimbus JAR and explicit Apache-2.0 notice without weakening existing packaging checks.

- [ ] **Step 1: Write the authentication/configuration/filter tests first**

Create the four test classes with named cases for:

```text
OidcConfigurationTest
  propertyValuesOverrideEnvironment
  blankOrMalformedRequiredValuesFailInitialization
  algorithmsRejectNoneAndSymmetricValues
  optionalJwksUriDoesNotChangeIssuer

BearerAuthenticationFilterTest
  missingDuplicateWrongSchemeAndBlankCredentialsReturn401
  providerFailureReturns401WithBearerChallengeAndNoDetails
  validTokenStoresOnlySecurityContextAndInvokesChainOnce
  contextAttributeIsRemovedAfterSuccessAndFailure

RequestSecurityContextTest
  requireWithoutScopeFailsClosed
  openMakesContextAvailableUntilClose
  closeClearsAfterExceptionAndIsIdempotent
  nestedScopeIsRejected
```

Use proxy-maker Mockito for Servlet interfaces, matching current server tests. Assert exact status/header behavior and that neither a sample token nor a detailed provider message appears in response text.

- [ ] **Step 2: Run the focused tests and prove red**

Run:

```bash
phase2_mvn -pl server -am \
  -Dtest=OidcConfigurationTest,BearerAuthenticationFilterTest,RequestSecurityContextTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Expected: test compilation fails because the security contracts do not exist. Record that as the intended red result.

- [ ] **Step 3: Add Nimbus and implement the small security contracts/configuration**

Add `<nimbus-jose-jwt.version>10.10</nimbus-jose-jwt.version>` to root properties and a normal compile dependency in `server/pom.xml`.

Implement these exact public shapes:

```java
public interface AuthenticationProvider {
    SecurityContext authenticate(String bearerToken)
        throws AuthenticationException;
}

public record SecurityContext(String issuer, String subject) {
    public static final String REQUEST_ATTRIBUTE =
        SecurityContext.class.getName();
}

public final class RequestSecurityContext {
    public static Scope open(SecurityContext context);
    public static SecurityContext require();
    public interface Scope extends AutoCloseable { void close(); }
}
```

`OidcConfiguration` must expose only validated values and the fixed timeout/cache/skew constants. The runtime loader checks the JVM property first, then its environment key, trims configuration values, rejects blanks/malformed URIs, rejects `none` and symmetric algorithms, and performs no network I/O.

- [ ] **Step 4: Implement and test Nimbus validation/JWK lifecycle**

Add `NimbusAuthenticationProviderTest` using JDK `HttpServer`, generated RSA keys, and Nimbus test token construction. Cover valid RS256 plus malformed token, bad signature, wrong issuer/audience, missing/expired `exp`, future `nbf`, unsupported/unsigned algorithm, missing/blank/whitespace-bearing `sub`, oversized metadata/JWK response, cached known key during outage, unknown-`kid` refresh, and failed refresh returning `AuthenticationException` within bounded time.

Implement `NimbusAuthenticationProvider` with lazy discovery unless `jwksUri` is supplied, `DefaultJWTProcessor`/`JWKSourceBuilder`, server-side asymmetric algorithm matching, and the exact spec constants. Cache only discovery/JWK material—not successful tokens or `SecurityContext` objects. Translate library/network detail to coarse failure categories without including token/claims.

Cache successfully resolved discovery metadata for the process lifetime while keeping the JWK set independently bounded and refreshable. A configured `jwksUri` skips discovery only; it does not skip issuer, audience, signature, algorithm, time, or subject validation.

Run:

```bash
phase2_mvn -pl server -am \
  -Dtest=NimbusAuthenticationProviderTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Expected: all Nimbus provider tests pass using only the in-process endpoint; no Keycloak or Docker runs.

- [ ] **Step 5: Implement the bearer filter and request scope**

The filter enumerates `Authorization` headers, requires exactly one, parses case-insensitive `Bearer` plus one nonblank token without normalizing the token, authenticates it, sets `SecurityContext.REQUEST_ATTRIBUTE`, invokes the chain, and removes the attribute in `finally`. It never opens the thread scope itself; Task 3 opens that scope immediately around inherited XMLA processing.

Map the filter to `/xmla` before the servlet in `web.xml`; do not map `/health`. The public no-argument filter initializes a runtime Nimbus provider once. Package-private injection remains available to tests.

Run the Step 2 tests again. Expected: PASS.

- [ ] **Step 6: Add failing WAR/runtime assertions before packaging the notice**

Extend `verify-war.sh` to require exactly one `nimbus-jose-jwt-10.10.jar` in both the Maven runtime inventory and `WEB-INF/lib`, reject unexpected `gson`, `jcip`, `tink`, or Bouncy Castle companion JARs, and require `META-INF/licenses/NIMBUS-JOSE-JWT-APACHE-2.0-LICENSE.txt`.

Run:

```bash
phase2_mvn -pl server -am clean package
server/src/test/scripts/verify-war.sh
```

Expected: package succeeds, then the verifier fails specifically because the Nimbus notice has not yet been added.

- [ ] **Step 7: Add the license and image boundary, then turn WAR verification green**

Add the full Apache-2.0 license notice at the approved WAR path. Copy that same committed file to `/opt/cubitus/licenses/` in `Dockerfile`; do not change image bases, runtime user, filesystem permissions, or any other image construction.

Re-run clean package and `verify-war.sh`. Expected: PASS with exactly one Nimbus JAR and all existing pgJDBC, CUP, JavaCC, Servlet/JSP, source, `jdeps`, license, and health-independence checks still green.

- [ ] **Step 8: Run focused and server-wide tests**

```bash
phase2_mvn -pl server -am \
  -Dtest=OidcConfigurationTest,NimbusAuthenticationProviderTest,BearerAuthenticationFilterTest,RequestSecurityContextTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
phase2_mvn -pl server -am test
```

Expected: focused and full reactor tests pass; report actual server test count, failures, errors, and skips.

- [ ] **Step 9: Review Task 1**

Requirements: verify no role/group claim is read, no network call occurs at startup, every `/xmla` request crosses the filter, `/health` does not, and no authentication-disable flag exists. Quality: inspect thread/request cleanup, timeouts, response-size bound, token/log redaction, and resource cleanup. Verification: retain red/green evidence plus exact dependency inventory.

- [ ] **Step 10: Commit Task 1**

```bash
git add -- pom.xml server/pom.xml Dockerfile \
  server/src/main/java/org/cubitus/server/security/AuthenticationProvider.java \
  server/src/main/java/org/cubitus/server/security/AuthenticationException.java \
  server/src/main/java/org/cubitus/server/security/SecurityContext.java \
  server/src/main/java/org/cubitus/server/security/OidcConfiguration.java \
  server/src/main/java/org/cubitus/server/security/NimbusAuthenticationProvider.java \
  server/src/main/java/org/cubitus/server/security/BearerAuthenticationFilter.java \
  server/src/main/java/org/cubitus/server/security/RequestSecurityContext.java \
  server/src/test/java/org/cubitus/server/security/OidcConfigurationTest.java \
  server/src/test/java/org/cubitus/server/security/NimbusAuthenticationProviderTest.java \
  server/src/test/java/org/cubitus/server/security/BearerAuthenticationFilterTest.java \
  server/src/test/java/org/cubitus/server/security/RequestSecurityContextTest.java \
  server/src/main/webapp/WEB-INF/web.xml \
  server/src/main/webapp/META-INF/licenses/NIMBUS-JOSE-JWT-APACHE-2.0-LICENSE.txt \
  server/src/test/scripts/verify-war.sh
git diff --cached --check
git commit -m "feat: add OIDC bearer authentication foundation (#34)"
git rev-parse HEAD
```

Record the full SHA. Do not push.

---

### Task 2: Resolve Authenticated Subjects to Mondrian Roles (#35)

**Files:**

- Create: `server/src/main/java/org/cubitus/server/security/RoleResolver.java`
- Create: `server/src/main/java/org/cubitus/server/security/CatalogRoleResolver.java`
- Create: `server/src/main/java/org/cubitus/server/security/AccessDeniedException.java`
- Create: `server/src/main/java/org/cubitus/server/security/SecuredConnectionFactory.java`
- Create: `server/src/test/java/org/cubitus/server/security/CatalogRoleResolverTest.java`
- Create: `server/src/test/java/org/cubitus/server/security/SecuredConnectionFactoryTest.java`

**Interfaces:**

- Consumes Task 1 `SecurityContext` and `RequestSecurityContext.require()`.
- Produces `RoleResolver.resolve(SecurityContext, MondrianDef.Schema) -> List<String>`; success is nonempty and ordered by catalog role order, while no exact membership throws `AccessDeniedException extends SecurityException`.
- Produces `SecuredConnectionFactory(XmlaHandler.ConnectionFactory delegate, RoleResolver resolver)` implementing the inherited factory contract. It obtains the current context, opens only an intermediate delegate connection, installs all roles with `MondrianOlap4jConnection.setRoleNames`, and returns only the secured connection.
- Task 3 consumes `AccessDeniedException` as the single marker for HTTP `403` mapping.

**Acceptance criteria:**

- Exact `String.equals` membership, no trimming/case folding/groups/token roles.
- Duplicate membership entries do not duplicate role names; role order follows schema order.
- Zero memberships, client role names, request JDBC credentials, unwrap failures, resolver failures, and role-application failures never return a default/root connection.
- One name uses inherited role selection; multiple names reach inherited `setRoleNames`, whose implementation calls `RoleImpl.union`.

- [ ] **Step 1: Write resolver tests first**

Create catalog definitions in memory with `MondrianDef.Schema`, `Role`, and `RoleMember`. Add tests named:

```text
exactSubjectReturnsOneRole
caseDifferentOrWhitespaceDifferentSubjectIsDenied
multipleMatchesReturnAllRolesInCatalogOrder
duplicateMembershipDoesNotDuplicateRole
nullOrBlankContextSubjectIsDenied
zeroMembershipThrowsAccessDenied
rolesAndGroupsOutsideCatalogAreNeverInputs
```

Assert concrete lists such as `List.of("WidgetAccess", "GadgetAccess")`; do not assert by unordered set.

- [ ] **Step 2: Run resolver tests and prove red**

```bash
phase2_mvn -pl server -am -Dtest=CatalogRoleResolverTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Expected: compilation fails because resolver types do not exist.

- [ ] **Step 3: Implement exact catalog membership resolution**

Implement the interface and `CatalogRoleResolver` by iterating `schema.roles`, comparing only `context.subject().equals(roleMember.name)`, and adding each matching role once to a `LinkedHashSet`. Do not trim either side, lowercase, consult default roles, accept groups, or return an empty list.

Re-run the resolver test. Expected: PASS.

- [ ] **Step 4: Write secured-factory lifecycle tests**

Using a mocked delegate and `MondrianOlap4jConnection`, test:

```text
missingRequestScopeDeniesBeforeDelegate
nonNullClientRoleIsRejectedBeforeDelegate
jdbcUserOrPasswordPropertyIsRejectedBeforeDelegate
oneRoleIsAppliedBeforeConnectionReturns
multipleRolesArePassedTogetherInCatalogOrder
zeroRolesClosesIntermediateConnection
resolverFailureClosesIntermediateConnection
setRoleNamesFailureClosesIntermediateConnection
delegateSqlFailurePropagatesWithoutLeakedConnection
preconfiguredDatasourceResponseDelegatesUnchanged
```

Verify call order: delegate connection, schema extraction, role resolution, `setRoleNames`, return. Verify `close()` exactly once on every post-open failure and never on successful return.

- [ ] **Step 5: Implement the secured connection decorator**

Copy incoming `Properties` before inspection; reject `JdbcUser` and `JdbcPassword` without logging values. Reject every non-null `roleName`. Call the delegate with `roleName=null`, unwrap/cast only to `MondrianOlap4jConnection`, obtain `getMondrianConnection().getSchema().getXMLSchema()`, resolve, and call `setRoleNames` before returning. Use a single close-on-failure path covering runtime, SQL/OLAP, and authorization failures.

Run:

```bash
phase2_mvn -pl server -am \
  -Dtest=CatalogRoleResolverTest,SecuredConnectionFactoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Expected: PASS.

- [ ] **Step 6: Prove the inherited union seam without modifying it**

In `SecuredConnectionFactoryTest`, verify that two matches result in one `setRoleNames(List.of("WidgetAccess", "GadgetAccess"))` call. Cite `MondrianOlap4jConnection.setRoleNames` as the existing union implementation; Task 5 must prove actual additive data access end to end. Do not add a duplicate union implementation.

- [ ] **Step 7: Run server regression and review Task 2**

```bash
phase2_mvn -pl server -am test
```

Requirements: compare each test against spec Sections 7, 8.3, 11, and 23. Quality: verify exact comparison, deterministic ordering, copied properties, no sensitive logging, and close-on-every-failure. Verification: confirm no `mondrian/**` diff and no default/root fallback path.

- [ ] **Step 8: Commit Task 2**

```bash
git add -- \
  server/src/main/java/org/cubitus/server/security/RoleResolver.java \
  server/src/main/java/org/cubitus/server/security/CatalogRoleResolver.java \
  server/src/main/java/org/cubitus/server/security/AccessDeniedException.java \
  server/src/main/java/org/cubitus/server/security/SecuredConnectionFactory.java \
  server/src/test/java/org/cubitus/server/security/CatalogRoleResolverTest.java \
  server/src/test/java/org/cubitus/server/security/SecuredConnectionFactoryTest.java
git diff --cached --check
git commit -m "feat: resolve subjects to Mondrian roles (#35)"
git rev-parse HEAD
```

Record the full SHA. Do not push.

---

### Task 3: Integrate Authenticated Roles with XMLA (#36)

**Files:**

- Create: `server/src/main/java/org/cubitus/server/security/XmlaRequestAuthorization.java`
- Create: `server/src/main/java/org/cubitus/server/security/SecuredXmlaHandler.java`
- Modify: `server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java`
- Create: `server/src/test/java/org/cubitus/server/security/XmlaRequestAuthorizationTest.java`
- Create: `server/src/test/java/org/cubitus/server/security/SecuredXmlaHandlerTest.java`
- Modify: `server/src/test/java/org/cubitus/server/GuardedMondrianXmlaServletTest.java`

**Interfaces:**

- Consumes Task 1 request attribute/scope and Task 2 secured factory/denial marker.
- Produces `XmlaRequestAuthorization.classify(XmlaRequest) -> Requirement`, where `Requirement` is `PROVIDER_LEVEL`, `CATALOG_PREFLIGHT`, or `CONNECTION_BACKED`; valid catalog preflight also carries the single catalog name.
- Produces an explicit classification table covering every current `RowsetDefinition` constant. Unknown request-type strings retain normal inherited XMLA protocol handling; a future enum constant absent from the table fails closed.
- Produces `SecuredXmlaHandler extends XmlaHandler`, whose `process` performs provider/catalog preflight policy then delegates once to `super.process`.
- `GuardedMondrianXmlaServlet` stores the secured factory, overrides `getXmlaHandler()`, scopes the request context around configured processing, rejects SOAP `UsernameToken`, and maps only `AccessDeniedException`-backed XMLA faults to HTTP `403`.

**Acceptance criteria:**

- Authentication occurs before every XMLA path through the filter.
- Provider-level requests never open a fake/default catalog.
- `MDSCHEMA_PROPERTIES` requires one nonblank `CATALOG_NAME`; conflicting `Catalog` property, missing/multiple/unknown catalog, and malformed restrictions are protocol faults rather than authorization failures.
- Active `DISCOVER_DATASOURCES` remains connection-backed; a non-null preconfigured response is denied until explicitly classified.
- SOAP credentials and client role input cannot reach JDBC/roles; sessions still require a bearer on every HTTP request.

- [ ] **Step 1: Write exhaustive rowset-policy tests first**

Create `XmlaRequestAuthorizationTest` with cases:

```text
discoverPropertiesAndProviderTypesAreProviderLevel
mdschemaPropertiesRequiresExactlyOneCatalogRestriction
catalogPropertyMustBeAbsentOrEqualRestriction
missingMultipleBlankConflictingCatalogIsProtocolFault
allCurrentConnectionBackedRowsetsAreExplicitlyClassified
discoverDatasourcesRequiresNullPreconfiguredResponse
unclassifiedFutureEntryFailsClosed
unknownRequestTypeRemainsProtocolError
```

The exhaustive test must compare the union of explicit provider, catalog, conditional, and connection-backed sets with `EnumSet.allOf(RowsetDefinition.class)`. Do not build the connection-backed set with `complementOf`, because that would silently accept future constants.

- [ ] **Step 2: Run policy tests and prove red**

```bash
phase2_mvn -pl server -am -Dtest=XmlaRequestAuthorizationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Expected: compilation fails because policy types do not exist.

- [ ] **Step 3: Implement the explicit classification policy**

Allow membership-free access only for `DISCOVER_PROPERTIES` and `DBSCHEMA_PROVIDER_TYPES`. Mark `MDSCHEMA_PROPERTIES` as catalog preflight. Mark `DISCOVER_DATASOURCES` conditional and require `connectionFactory.getPreConfiguredDiscoverDatasourcesResponse() == null`; otherwise deny. Explicitly enumerate every other current `RowsetDefinition` as connection-backed.

For `MDSCHEMA_PROPERTIES`, accept exactly one list value for `CATALOG_NAME`, require nonblank exact text, and require any `Catalog` property to be identical. Throw a Cubitus-created XMLA client/protocol fault for structural/catalog-input errors—not `AccessDeniedException`.

- [ ] **Step 4: Write handler preflight tests**

Test that provider requests delegate without `getConnection`, catalog preflight opens and closes one secured connection before delegate processing, zero membership becomes the standard access-denied XMLA fault, unknown catalog remains the ordinary connection/data-source XMLA fault, and super processing is invoked once. Test member and cell property types so both `MDSCHEMA_PROPERTIES` internal branches are covered by preflight.

- [ ] **Step 5: Implement `SecuredXmlaHandler`**

Override only `process(XmlaRequest, XmlaResponse)`. Classify first. For catalog preflight, use the validated restriction as the catalog passed to the inherited protected connection seam, close the authorized preflight connection, then delegate. Use Task 2's same resolver/decorator; do not cache authorization across requests or catalogs. Let normal parser/restriction/catalog faults retain inherited XMLA fault/status behavior.

- [ ] **Step 6: Write servlet bridge/SOAP/session/fault tests**

Extend `GuardedMondrianXmlaServletTest` for:

```text
configuredPostRequiresTypedRequestAttribute
configuredPostOpensScopeBeforeParentAndClearsFinally
configuredPostClearsScopeWhenParentThrows
configuredFactoryIsWrappedExactlyOnce
getXmlaHandlerReturnsSecuredHandler
accessDeniedFaultBecomes403AndKeepsSoapFault
ordinaryXmlaFaultKeepsInheritedStatus
usernameTokenIsRejectedBeforeParentHeaderHandling
beginSessionSessionAndEndSessionHeadersStillDelegate
unconfiguredValidRequestStillReturnsControlled503
```

Preserve all current initialization/degraded tests.

- [ ] **Step 7: Implement the servlet bridge**

Wrap only the configured factory; keep the inert degraded factory. In `doConfiguredPost`, type-check `SecurityContext.REQUEST_ATTRIBUTE`, open `RequestSecurityContext.Scope` in try-with-resources immediately around `super.doPost`, and clear on every path. Override `getXmlaHandler()` to construct `SecuredXmlaHandler` with the stored secured factory.

Pre-scan the SOAP header for WS-Security `UsernameToken`; reject it with a deterministic client fault before calling the parent header handler. Override `handleFault`, call the parent to build the SOAP fault, and then set `403` only when the throwable/cause chain carries `AccessDeniedException`.

- [ ] **Step 8: Run focused and full server tests**

```bash
phase2_mvn -pl server -am \
  -Dtest=XmlaRequestAuthorizationTest,SecuredXmlaHandlerTest,GuardedMondrianXmlaServletTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
phase2_mvn -pl server -am test
```

Expected: all focused and existing server tests pass; no `mondrian/**` modification.

- [ ] **Step 9: Review Task 3**

Requirements: trace filter → request attribute → scope → handler/factory → roles → inherited processing. Quality: verify exhaustive explicit classification, protocol-versus-auth failure separation, cause-chain status mapping, no token in session state, and cleanup. Verification: test every currently connectionless path plus conditional `DISCOVER_DATASOURCES`, sessions, SOAP credential rejection, and configured/degraded boundaries.

Stop and request approval if this cannot be completed through the server-owned subclass/factory seams.

- [ ] **Step 10: Commit Task 3**

```bash
git add -- \
  server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java \
  server/src/main/java/org/cubitus/server/security/XmlaRequestAuthorization.java \
  server/src/main/java/org/cubitus/server/security/SecuredXmlaHandler.java \
  server/src/test/java/org/cubitus/server/GuardedMondrianXmlaServletTest.java \
  server/src/test/java/org/cubitus/server/security/XmlaRequestAuthorizationTest.java \
  server/src/test/java/org/cubitus/server/security/SecuredXmlaHandlerTest.java
git diff --cached --check
git commit -m "feat: enforce authenticated XMLA roles (#36)"
git rev-parse HEAD
```

Record the full SHA. Do not push.

---

### Task 4: Add the Keycloak Security Development Profile (#37)

**Files:**

- Modify: `compose.yaml`
- Modify: `server/src/test/scripts/verify-compose-config.sh`
- Create: `server/src/test/resources/security/keycloak/cubitus-realm.json`

**Interfaces:**

- Consumes Task 1 OIDC environment keys and Task 3 protected `/xmla` behavior.
- Produces profile-free defaults for Cubitus issuer/audience/algorithm/internal JWK URI without requiring Keycloak startup.
- Produces optional service `keycloak`, profile `security`, exact image/tag, deterministic realm/client/user IDs, localhost issuer port, internal JWK/health access, and no durable state.
- Task 5 consumes the four password environment placeholders and authoritative Compose port mappings.

**Acceptance criteria:**

- `docker compose config` without a profile remains exactly one service, `cubitus`, even when secret variables are absent.
- Profile `security` resolves exactly `cubitus` and `keycloak`; Keycloak has one localhost port, no management publication, no named volume/global name/restart policy/dependency, and a 1 GiB memory limit.
- The realm fixture contains no literal credential, client secret, Keycloak OLAP role, client role, realm role, or group.
- Stable user IDs exactly match the four subjects in the spec.

- [ ] **Step 1: Extend the static verifier first and prove red**

Add a security-profile render to `verify-compose-config.sh` using `--env-file /dev/null`, `--profile security`, `CUBITUS_HOST_PORT=18080`, `KEYCLOAK_HOST_PORT=18081`, and nonsecret placeholder values supplied only to the render.

Assert in Python:

```text
services == {cubitus, keycloak}
keycloak.image == quay.io/keycloak/keycloak:26.8.2
keycloak.profiles == [security]
keycloak command == start-dev --import-realm
only published Keycloak port == 127.0.0.1:18081 -> 8080/tcp
management 9000 is not published
mem_limit resolves to 1 GiB
no named volumes, global names, restart policy, or cubitus depends_on
realm import is one read-only bind mount
default profile-free assertions remain unchanged
```

Run `server/src/test/scripts/verify-compose-config.sh`. Expected: FAIL because the profile/service does not exist; no service starts.

- [ ] **Step 2: Add the credential-free realm fixture**

Create realm `cubitus`, public direct-grant client `cubitus`, explicit audience mapper `aud=cubitus`, and users with exact IDs:

```text
subject-a 11111111-1111-1111-1111-111111111111
subject-b 22222222-2222-2222-2222-222222222222
subject-c 33333333-3333-3333-3333-333333333333
subject-d 44444444-4444-4444-4444-444444444444
```

Use environment placeholders for four temporary passwords. Define no Keycloak authorization roles/groups. Add a Python static check in the verifier that parses the JSON, asserts exact IDs/client/audience, and rejects literal credential values or unexpected role/group arrays.

- [ ] **Step 3: Add the optional Compose profile**

Add Cubitus development OIDC environment defaults from the spec. Add Keycloak with `profiles: [security]`, exact image, `start-dev --import-realm`, `KC_HEALTH_ENABLED=true`, full localhost `KC_HOSTNAME`, temporary bootstrap/test-password pass-through, read-only realm mount, localhost-only port, internal management healthcheck, and `mem_limit: 1g`.

Implement the healthcheck with Keycloak's own shell and `/dev/tcp` against `127.0.0.1:9000/health/ready`—not curl/wget or a new image package—with `start_period: 30s`, `interval: 5s`, `timeout: 3s`, and `retries: 24`.

Use empty-safe interpolation for profile credentials so Compose can render/start Cubitus without selecting the profile or defining secrets; profiled acceptance supplies nonblank values and verifies readiness. Add no Keycloak `depends_on`, database, named volume, container name, network name, or restart policy.

- [ ] **Step 4: Run static profile verification to green**

```bash
bash -n server/src/test/scripts/verify-compose-config.sh
server/src/test/scripts/verify-compose-config.sh
```

Expected: PASS for unset/empty/alternate default Cubitus models and the security profile. Confirm `docker compose config` starts no service and creates no resource.

- [ ] **Step 5: Check fixture and Compose secret hygiene**

Run static scans that reject password-like literal values, client secrets, `0.0.0.0`, `latest`, host port `9000`, global names, Keycloak roles/groups, named Keycloak volumes, and permanent PostgreSQL additions in `compose.yaml`.

Expected: PASS. Do not run Keycloak in this task.

- [ ] **Step 6: Review Task 4**

Requirements: default stack exactness, profile topology, precise image, Windows localhost issuer, internal JWK URI/management health, memory budget, and credential-free fixture. Quality: verify Compose interpolation does not demand secrets for profile-free commands and healthcheck uses only service-native capabilities. Verification: retain both red and green static JSON renders.

- [ ] **Step 7: Commit Task 4**

```bash
git add -- compose.yaml server/src/test/scripts/verify-compose-config.sh \
  server/src/test/resources/security/keycloak/cubitus-realm.json
git diff --cached --check
git commit -m "feat: add Keycloak security profile (#37)"
git rev-parse HEAD
```

Record the full SHA. Do not push.

---

### Task 5: Verify End-to-End XMLA Authorization (#38)

**Files:**

- Create: `server/src/test/resources/security/HelloWorldSecurity.xml`
- Create: `server/src/test/resources/security/expected-results.json`
- Create: `server/src/test/resources/security/discover-provider-properties.xml`
- Create: `server/src/test/resources/security/discover-provider-types.xml`
- Create: `server/src/test/resources/security/discover-catalog-properties.xml`
- Create: `server/src/test/resources/security/discover-catalog-properties-missing.xml`
- Create: `server/src/test/resources/security/discover-members.xml`
- Create: `server/src/test/resources/security/execute-sales.xml`
- Create: `server/src/test/resources/security/execute-soap-credentials.xml`
- Create: `server/src/test/resources/security/begin-session.xml`
- Create: `server/src/test/resources/security/session-execute.xml`
- Create: `server/src/test/resources/security/end-session.xml`
- Create: `server/src/test/scripts/verify-security-response.py`
- Create: `server/src/test/scripts/verify-security.sh`
- Modify: `server/src/test/scripts/verify-container.sh`
- Modify: `server/src/test/scripts/verify-hello-world.sh`
- Modify: `docs/docker-xmla-server.md`
- Modify: `README.md`

**Interfaces:**

- Consumes Tasks 1–4, the Phase 0.5 SQL/response validator, and the Phase 1 static/container gates.
- Produces one security orchestrator with full mode and an internal `--hello-world-only` mode. `verify-hello-world.sh` becomes the compatibility entry that delegates to the same orchestrator mode rather than duplicating topology.
- Produces a Python standard-library structural validator that imports/reuses Phase 0.5 response semantics, validates SOAP faults/session headers/provider rows, decodes token payload only to confirm predetermined `sub`, and uses `Decimal` for cells.
- Produces exact outcomes: A Widget `25.00/5`, B Gadget `60.00/7`, C union `85.00/12` plus both members, D provider metadata allowed but catalog/data denied.

**Acceptance criteria:**

- Real Keycloak tokens protect the real deployed `/xmla`; `/health` stays public.
- Missing/invalid token is `401`; valid D is `403` only for catalog/data; malformed catalog input remains an XMLA protocol fault.
- A/B/C visibility and values prove actual inherited Mondrian grant/union behavior.
- SOAP credentials and role-selection attempts cannot expand access.
- Cached known-key outage behavior works; unknown `kid` fails closed within bounds.
- Existing runtime/filesystem/license checks, configured OLAP results, Phase 1 Compose checks, and checked cleanup remain green.

- [ ] **Step 1: Add failing validator self-tests and security fixtures**

Create `HelloWorldSecurity.xml` as a derivative of—not an edit to—the Phase 0.5 catalog. Add `WidgetAccess` and `GadgetAccess` with exact four subject IDs and supported `SchemaGrant/CubeGrant/HierarchyGrant/MemberGrant` syntax. Do not add `defaultRole`.

Create expected results for:

```text
A: leaf Widget; All Products and Widget each 25.00 / 5
B: leaf Gadget; All Products and Gadget each 60.00 / 7
C: leaves Widget + Gadget; All 85.00 / 12; Widget 25.00 / 5; Gadget 60.00 / 7
D: no catalog results; provider metadata only
```

Add credential-free raw SOAP fixtures listed above. Add validator self-tests that accept reordered valid axes/rows and reject SOAP faults on success, missing/extra members/cells, duplicate ordinals, nonfinite/incorrect Decimal values, wrong namespaces, malformed session headers, and denial responses without SOAP faults.

Run:

```bash
python3 -B server/src/test/scripts/verify-security-response.py self-test
```

Expected: FAIL because the new validator is not implemented yet.

- [ ] **Step 2: Implement the structural validator to green**

Use only `argparse`, `base64`, `json`, `decimal`, `importlib`, `pathlib`, and `xml.etree.ElementTree`. Import Phase 0.5 validator functions rather than copying their cell/axis implementation. Provide commands for `token-sub`, `provider`, `discover`, `execute`, `fault`, and `session-header`. Never include response/token content or credential-bearing paths in errors.

Run self-test again. Expected: PASS with a printed exact check count.

- [ ] **Step 3: Write the acceptance runner with checked teardown before startup**

Create `verify-security.sh` with `set +x`, `set -euo pipefail`, `umask 077`, zero-argument full mode plus private `--hello-world-only`, prerequisite/static-file validation, two collision-safe localhost port selectors, a unique validated Compose project, and validated `/tmp/cubitus-security.XXXXXXXX` root.

Install EXIT/INT/TERM cleanup before generating secrets or starting services. Cleanup must redact all five generated passwords and token values, run bounded `down --volumes --remove-orphans`, prove no project-labelled container/network/volume remains, restore permissions if needed, delete every config/response/header/log/token file, unset secrets, and turn cleanup failure into overall failure.

Make only `verify-security.sh` executable; invoke the Python validator explicitly with `python3 -B`.

Run `bash -n` and validator self-test. Expected: PASS without Docker startup.

- [ ] **Step 4: Generate secrets/configuration and start the real topology**

Generate random bootstrap plus four user passwords with Python `secrets`; never print or pass them as JVM arguments. Generate credential-bearing datasource configuration outside the repository using the existing Python-safe XML writer, copy `HelloWorldSecurity.xml` read-only, and export only the scoped Compose variables.

Use `compose.yaml`, `compose.hello-world.yaml`, and profile `security`. Build cleanly with `--pull --no-cache`; start PostgreSQL, Keycloak, and Cubitus with bounded health waits. Obtain authoritative Cubitus and Keycloak mappings through `docker compose port`; assert both HostIp values are `127.0.0.1` and PostgreSQL/Keycloak management have no host bindings. Print Windows-usable localhost endpoints without credentials.

- [ ] **Step 5: Acquire and validate deterministic tokens**

Request direct-grant tokens for A/B/C/D through the authoritative Keycloak endpoint. Store each response/token mode `0600`, redact it from diagnostics, and use `verify-security-response.py token-sub` to confirm the exact predetermined subject ID. Do not infer subjects from usernames or use Keycloak roles/groups.

- [ ] **Step 6: Prove authentication and metadata classification**

Against the real `/xmla`, assert:

```text
no bearer Discover and Execute -> 401 + Bearer challenge
malformed/tampered token -> 401
D + DISCOVER_PROPERTIES -> 200 structurally valid provider rowset
D + DBSCHEMA_PROVIDER_TYPES -> 200 structurally valid provider rowset
D + MDSCHEMA_PROPERTIES(HelloWorld) -> 403 + access-denied SOAP fault
D + connection-backed Discover/Execute -> 403 + access-denied SOAP fault
missing/conflicting/unknown MDSCHEMA_PROPERTIES catalog -> XMLA client/protocol fault, never 401/403
```

Require bounded curl timeouts and structural parsing, not grep of XML fragments.

- [ ] **Step 7: Prove restricted and unioned OLAP results**

For A, B, and C, perform authenticated `MDSCHEMA_MEMBERS` plus multidimensional EXECUTE. Validate the exact visible members, two measures, axes, cell counts, and Decimal results from `expected-results.json`. C must reproduce the original six-cell Phase 0.5 result; A/B must show restricted All-member totals. This is the acceptance proof that passing two role names invokes Mondrian's additive union/grants.

- [ ] **Step 8: Prove SOAP/session/client-role boundaries**

With a valid token, require SOAP `UsernameToken` to return the deterministic client fault and prove it never changes JDBC credentials. Send a role-selection attempt and require no access expansion. Exercise BeginSession, capture the returned session ID structurally, send Session Execute with a bearer again, then EndSession with a bearer. Repeat one session request without bearer and require `401`.

- [ ] **Step 9: Prove degraded mode and JWK outage behavior**

While Keycloak is healthy, use a temporary Compose override outside the repository to recreate only the project-owned Cubitus service with `CUBITUS_DATASOURCES` pointing to a missing file. Require `/health` `200` and valid C bearer `/xmla` controlled `503`. Recreate configured Cubitus and re-prime the known key.

Then stop only this acceptance project's Keycloak service. Require `/health` still `200`, a known cached C token still executes, and a token whose header has an unknown `kid` receives bounded `401` after refresh failure. Never touch unrelated containers.

- [ ] **Step 10: Adapt existing regression gates minimally**

Update `verify-container.sh` so its unauthenticated `/xmla` assertions expect `401` plus Bearer challenge while retaining every runtime, filesystem, UID/GID, image, secret, log, shutdown, and cleanup assertion. Add runtime checks for exactly one Nimbus JAR and both WAR/image license notices. The valid-token degraded `503` proof remains in Step 9.

Make `verify-hello-world.sh` a compatibility entry to `verify-security.sh --hello-world-only`; keep its documented command and reuse the same topology/validators instead of maintaining a second Keycloak orchestration path.

- [ ] **Step 11: Update operator documentation**

In `docs/docker-xmla-server.md`, replace the obsolete no-auth warning and document bearer-required `/xmla`, public `/health`, four OIDC settings, exact-sub membership/restart lifecycle, provider-versus-catalog metadata, `401`/`403`/protocol-fault distinctions, ignored groups/roles, SOAP credential rejection, profile startup, `KEYCLOAK_HOST_PORT`, internal management health, `start-dev` limitation, JWK cache/outage behavior, temporary secrets, and checked teardown.

Keep `README.md` concise: default Cubitus-only start, optional `--profile security`, localhost endpoints, and a link to the operator guide. Do not present the development Keycloak profile as production configuration.

- [ ] **Step 12: Run complete local verification**

Using the isolated Maven function:

```bash
phase2_mvn -pl server -am clean package
phase2_mvn -pl server -am test
server/src/test/scripts/verify-war.sh
server/src/test/scripts/verify-compose-config.sh
```

Then select free localhost ports and run:

```bash
CUBITUS_HOST_PORT=<free-port> server/src/test/scripts/verify-container.sh
CUBITUS_HOST_PORT=<free-port> KEYCLOAK_HOST_PORT=<different-free-port> \
  server/src/test/scripts/verify-security.sh
```

Expected: all unit/component tests, WAR inventory, default/profile Compose models, degraded runtime, full security matrix, Phase 0.5 values, JWK outage checks, runtime Nimbus/license checks, and checked teardown pass. Report exact test counts and all authoritative URLs/mappings. Confirm no project resources or temporary credentials remain after each runner.

- [ ] **Step 13: Perform Task 5 and whole-branch review**

With `BASE_SHA` equal to the implementation worktree's starting full SHA, review `BASE_SHA..HEAD` plus Task 5 changes:

- every design section and issues #34–#38 maps to implemented/tested behavior;
- no Keycloak role/group input, default/root fallback, auth bypass, XMLA role selection, SOAP credential forwarding, or unclassified connectionless access exists;
- no `mondrian/**`, Phase 0.5 original fixture, Phase 1 static contract, `.vscode/**`, `docs/architecture/**`, or `master` modification exists;
- no credential/token/generated config is tracked or left untracked;
- default Compose is Cubitus-only; all exposed ports are localhost-only; PostgreSQL and Keycloak management stay internal;
- no command installed WSL infrastructure or disturbed another project;
- docs match verified runtime behavior; and
- every Critical/Important review finding is fixed and re-verified.

Run:

```bash
git diff --check "$BASE_SHA"
git status --short --branch
git diff --stat "$BASE_SHA"
git diff --name-only "$BASE_SHA"
git log --oneline --decorate "$BASE_SHA"..HEAD
```

Because new Task 5 files are untracked until Step 14, also run
`git diff --no-index --check /dev/null <file>` for each new fixture, script,
and validator; exit `1` with no diagnostic is the expected “files differ”
status, while any whitespace diagnostic is failure.

Expected: only approved Phase 2 surfaces, no whitespace errors, and no leaked temporary files. Report any remaining Minor finding explicitly.

- [ ] **Step 14: Commit Task 5**

```bash
git add -- \
  server/src/test/resources/security/HelloWorldSecurity.xml \
  server/src/test/resources/security/expected-results.json \
  server/src/test/resources/security/discover-provider-properties.xml \
  server/src/test/resources/security/discover-provider-types.xml \
  server/src/test/resources/security/discover-catalog-properties.xml \
  server/src/test/resources/security/discover-catalog-properties-missing.xml \
  server/src/test/resources/security/discover-members.xml \
  server/src/test/resources/security/execute-sales.xml \
  server/src/test/resources/security/execute-soap-credentials.xml \
  server/src/test/resources/security/begin-session.xml \
  server/src/test/resources/security/session-execute.xml \
  server/src/test/resources/security/end-session.xml \
  server/src/test/scripts/verify-security.sh \
  server/src/test/scripts/verify-security-response.py \
  server/src/test/scripts/verify-container.sh \
  server/src/test/scripts/verify-hello-world.sh \
  docs/docker-xmla-server.md README.md
git diff --cached --check
git commit -m "test: verify end-to-end XMLA authorization (#38)"
git rev-parse HEAD
```

Record the full SHA, rerun the whole-branch status/diff/log checks, and stop before push, PR, merge, or issue closure.

## Child-Issue Mapping and Review Gates

1. **#34 OIDC foundation:** dependency, license, configuration, JWT/JWK validation, filter, request lifecycle, and WAR boundary. Review before any authorization work.
2. **#35 role resolution:** exact memberships and secured connection lifecycle. Review before XMLA integration.
3. **#36 XMLA integration:** request bridge, metadata classification, 403/protocol faults, SOAP/session behavior. Review before Compose acceptance.
4. **#37 Keycloak profile:** static profile/realm contract without service startup. Review before runtime orchestration.
5. **#38 end-to-end verification:** real tokens, restricted/unioned results, regressions, documentation, cleanup, and final whole-branch review.

Each issue is independently reviewable and ends in a focused commit. Keep all issues open/In Progress until later publication and merge; local implementation comments may cite the full commit SHA and verification but must not claim remote completion.

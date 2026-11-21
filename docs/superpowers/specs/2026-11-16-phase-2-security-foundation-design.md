# Phase 2 Security Foundation Design

**Status:** Draft for user approval

**Date:** 2026-11-16

**Repository baseline:** `main` at `1221af02ea20ddd2064e6b620e9c59ebb04f09f6`

## 1. Intent

Phase 2 establishes the first Cubitus security boundary around the existing
XMLA server. Keycloak authenticates people and issues tokens; Cubitus validates
those tokens, owns the authenticated request context, resolves the validated
OIDC subject to every matching catalog-defined Mondrian role, and fails closed;
Mondrian continues to enforce its existing query and data grants.

The phase protects `POST /xmla` with bearer authentication while preserving
standard XMLA Discover, Execute, SOAP, and session behavior. `GET /health`
remains a public liveness endpoint. Keycloak is an optional development-profile
service, not a prerequisite for Cubitus process startup or the lightweight
default Compose topology.

This is a security foundation, not a replacement authorization engine. It
introduces no Keycloak-role mapping, group authorization, dynamic role
administration, operational permissions, gateway, metadata database, or
Mondrian-core authorization change.

## 2. Current Repository Context

The active Maven reactor contains `mondrian` and `server`. The server module is
a Jakarta Servlet WAR. Its existing runtime boundary is `server/pom.xml`, whose
Maven runtime-dependency report is compared exactly with packaged
`WEB-INF/lib` by `server/src/test/scripts/verify-war.sh`.

`server/src/main/webapp/WEB-INF/web.xml` maps:

- `HealthServlet` to `/health`; and
- `GuardedMondrianXmlaServlet` to `/xmla`.

`GuardedMondrianXmlaServlet` owns the configured/degraded XMLA boundary and
subclasses `mondrian.xmla.impl.MondrianXmlaServlet`. The inherited servlet
creates `DefaultXmlaRequest` in `DefaultXmlaServlet.handleSoapBody`, then calls
`XmlaHandler.process`. The inherited handler opens an `OlapConnection` through
an `XmlaHandler.ConnectionFactory` before a query or connection-backed rowset is
evaluated.

The inherited authenticated-user membership path is not safe to activate
unchanged:

- `XmlaHandler.getConnection` lowercases both identity and membership;
- it trims only the catalog-side membership;
- zero matches leave the connection's default/root role in effect; and
- there is no active Cubitus authentication layer populating the request.

Mondrian already provides the authorization machinery Phase 2 should retain:
catalog `<Role>` definitions and grants, schema role lookup,
`MondrianOlap4jConnection.setRoleNames`, and additive `RoleImpl.union` behavior
for multiple role names.

The default `compose.yaml` starts only Cubitus and publishes its stable
container port `8080` on configurable localhost host port
`CUBITUS_HOST_PORT`. Phase 0.5 acceptance adds disposable PostgreSQL through
`compose.hello-world.yaml`. Phase 1 static verification requires the default
resolved service list to remain exactly `cubitus`.

## 3. Goals

1. Require a valid bearer JWT for every `/xmla` request by default.
2. Keep `/health` public, liveness-only, and independent of Keycloak.
3. Define `AuthenticationProvider`, immutable `SecurityContext`, and
   `RoleResolver` server-layer contracts.
4. Validate signature, algorithm, issuer, audience, time claims, and subject.
5. Use the validated OIDC `sub` as the catalog membership key for one trusted
   configured issuer.
6. Match `RoleMember.name` exactly and case-sensitively, without trimming or
   group expansion.
7. Select every matching Mondrian role and reuse Mondrian's additive union.
8. Return `401` for authentication failure, permit authenticated provider-level
   metadata without catalog membership, and return `403` when an authenticated
   identity has no applicable membership for catalog/data access.
9. Prevent SOAP credentials or client-selected roles from affecting Cubitus
   authentication, database credentials, or effective roles.
10. Add an optional, pinned, isolated Keycloak development profile and
    deterministic security acceptance.
11. Preserve standard XMLA requests and sessions after successful bearer
    authentication.
12. Preserve the existing Maven, WAR, container, Compose, and checked-cleanup
    boundaries.

## 4. Non-Goals and Anti-Goals

Phase 2 does not implement:

- Keycloak realm-role, client-role, or group to Mondrian-role mapping;
- Keycloak group claims or `authenticatedUserGroups`;
- selection of one active role;
- client-selected XMLA `Roles`;
- SOAP username/password authentication;
- default-role, root-role, or unrestricted fallback;
- dynamic membership updates;
- DDL, model-administration, or security-administration permissions;
- processing permissions;
- external or hybrid security modes;
- PostgreSQL metadata storage or a permanent PostgreSQL service;
- OpenResty, Nginx, REST, Redis, or MOLAP;
- a readiness API or changed `/health` semantics;
- changes to Mondrian's parser, evaluator, role/grant engine, or ROLAP SQL
  engine.

It is an anti-goal to make authentication optional through a silent fail-open
configuration switch. It is also an anti-goal to make acceptance pass by
stopping or reconfiguring an unrelated WSL product.

## 5. Approaches Considered

### A. Activate inherited `authenticatedUser` membership unchanged

Rejected. Its case-folded comparison is unsuitable for opaque OIDC subjects,
and zero matches retain the connection's default/root role instead of denying
access.

### B. Cubitus exact membership resolver with Mondrian authorization

Selected. Cubitus validates identity, classifies connectionless metadata, and
resolves exact catalog memberships at a server preflight or connection
boundary when catalog authorization is required. It passes all resolved role
names to the existing Mondrian connection, which continues to enforce grants
and union semantics.

This approach corrects identity comparison and zero-membership behavior while
keeping authorization evaluation in the established Mondrian engine.

### C. Modify Mondrian core membership behavior

Rejected. The existing server subclass and connection-factory seams are
sufficient. A core change would create an unnecessary upstream divergence and
mix Cubitus authentication policy into inherited XMLA engine code.

## 6. Security Ownership

The ownership boundary is:

```text
Keycloak
    authentication and identity lifecycle
    password / MFA / SSO
    token issuance
    future LDAP/AD federation

Cubitus
    bearer extraction
    OIDC/JWT validation
    authenticated SecurityContext
    exact subject-to-membership resolution
    fail-closed request authorization
    future operational authorization

Mondrian
    Role and RoleMember catalog metadata
    SchemaGrant / CubeGrant / DimensionGrant
    HierarchyGrant / MemberGrant
    multiple-role union
    MDX/query/data authorization
```

Token roles and groups are ignored. A token proves identity; it does not state
the OLAP permissions Cubitus will grant.

## 7. Authenticated Identity Contract

Phase 2 trusts exactly one configured issuer. The stable identity is the OIDC
tuple `(iss, sub)`. Because the issuer is fixed by configuration and validated
on every token, the membership key stored in the catalog is the subject alone:

```xml
<Role name="WidgetAccess">
  <RoleMember name="11111111-1111-1111-1111-111111111111"/>
  ...
</Role>
```

Subject rules are:

- `iss` must equal the configured issuer exactly;
- `sub` must be present, a string, and nonblank;
- leading or trailing whitespace is invalid, not normalized;
- comparison uses `String.equals`, so it is case-sensitive;
- email, username, display name, groups, and token roles are not authorization
  identifiers; and
- the raw bearer token is not retained in `SecurityContext` or logged.

Future multi-issuer support may namespace membership keys or move membership to
Cubitus metadata. Phase 2 does neither.

## 8. Server Security Interfaces

The server module introduces three explicit contracts under
`org.cubitus.server.security`.

### 8.1 `AuthenticationProvider`

`AuthenticationProvider` accepts a bearer token and either returns a validated
`SecurityContext` or throws a typed authentication failure. The OIDC/Nimbus
implementation owns parsing, signature verification, claim validation, JWK
retrieval, and bounded caching. Servlet code does not parse claims itself.

### 8.2 `SecurityContext`

`SecurityContext` is immutable and contains only the validated issuer and
subject needed by Phase 2. It does not expose Keycloak roles or groups and does
not contain the raw token. The filter stores it as a request attribute.

### 8.3 `RoleResolver`

`RoleResolver` means:

> Resolve an authenticated Cubitus identity against the selected Mondrian
> catalog to every applicable Mondrian role name.

It does not map token roles into catalog roles. It accepts the secured
connection/schema and `SecurityContext`, returning a nonempty ordered list of
role names or a typed access-denied outcome.

## 9. HTTP Authentication Filter

A standard Jakarta Servlet `Filter` is mapped only to `/xmla`. `/health` does
not pass through it.

For each XMLA request the filter:

1. requires exactly one `Authorization` value;
2. requires the case-insensitive `Bearer` scheme and one nonblank token;
3. calls `AuthenticationProvider`;
4. stores the immutable `SecurityContext` as a request attribute;
5. invokes the chain; and
6. leaves no static or thread-local authentication state behind.

Missing, duplicate, wrong-scheme, malformed, unverifiable, expired, or
otherwise invalid credentials produce HTTP `401` and a
`WWW-Authenticate: Bearer` response. Public responses and logs use a coarse
failure category and never echo a token, password, claim document, or detailed
cryptographic failure.

Network or JWK refresh failures are authentication failures and therefore fail
closed with `401`; they do not allow an unverified token through.

## 10. Request-Local XMLA Bridge

The filter's request attribute is the authoritative context. A narrow
server-owned bridge in `GuardedMondrianXmlaServlet` makes it available to the
connection boundary without changing Mondrian:

1. `doConfiguredPost` reads and type-checks the filter-created request
   attribute.
2. It opens a scoped server-local holder immediately before calling the
   inherited `doPost`.
3. The holder is cleared in `finally`, including parse, SOAP, handler, and I/O
   failure paths.
4. A secured `XmlaHandler.ConnectionFactory` decorator reads the context on the
   same request thread when Mondrian requests a connection.

The scope exists before `DefaultXmlaServlet` creates the `DefaultXmlaRequest`
or calls `XmlaHandler.process`. No authenticated identity is placed into
Mondrian's inherited `authenticatedUser` field, so the unsafe inherited
case-insensitive membership path remains inactive.

If the filter/context contract is missing or malformed, the bridge denies the
request; it never treats the request as anonymous or unrestricted.

The server also supplies a narrow secured `XmlaHandler` subclass through the
existing `getXmlaHandler()` seam. Its `process` override receives the parsed
`XmlaRequest`, classifies DISCOVER rowsets before inherited processing, and
performs any required catalog authorization preflight. It then delegates
unchanged protocol execution to `XmlaHandler.process`. This keeps request-type
classification and catalog preflight in Cubitus without modifying the
inherited parser, rowsets, or Mondrian core.

## 11. Secured Connection and Exact Role Resolution

`GuardedMondrianXmlaServlet.createConfiguredConnectionFactory` continues to
create the normal Mondrian server factory, then wraps it in a server-owned
secured factory.

For each connection request the wrapper:

1. requires the scoped `SecurityContext`;
2. rejects any non-null inherited/client role name;
3. rejects request-level username/password properties rather than forwarding
   them to JDBC;
4. asks the delegate for an unprivileged/default connection only as an
   intermediate object;
5. unwraps `MondrianOlap4jConnection` and obtains its loaded `RolapSchema`;
6. scans `RolapSchema.getXMLSchema().roles` in catalog order;
7. uses exact `subject.equals(roleMember.name)` comparisons, with no trim,
   lowercase, groups, or token-role input;
8. collects each matching role name once in catalog order;
9. closes the intermediate connection and raises a typed authorization denial
   when the result is empty;
10. otherwise calls `MondrianOlap4jConnection.setRoleNames` before returning
    the connection; and
11. closes the connection if resolution or role application fails.

No query, rowset population, or result generation occurs between opening the
intermediate connection and installing the effective role. One name installs
that role. Multiple names invoke Mondrian's existing `RoleImpl.union` path.

The secured factory also delegates datasource discovery through the existing
factory. The active Mondrian server returns no preconfigured
`DISCOVER_DATASOURCES` response, so connection-backed Discover processing
passes through the same secured connection boundary.

## 12. Metadata Classification, Fail-Closed Authorization, and HTTP Status

Every `/xmla` request first passes bearer authentication, including provider-
level and connectionless DISCOVER rowsets. Authentication success does not by
itself grant catalog or data access.

After authentication, Cubitus distinguishes:

- **provider-level metadata**, which describes XMLA/provider capabilities and
  requires no Mondrian catalog membership; and
- **catalog-scoped metadata or data operations**, which identify a catalog and
  require exact subject-to-`RoleMember` resolution for that catalog.

Provider-level metadata does not receive a fake/default catalog. A valid
authenticated subject may access it even when that subject has zero Mondrian
role memberships.

### 12.1 Exhaustive current connectionless-rowset classification

`Rowset.needConnection()` defaults to `true`. The live source contains exactly
four overrides in `mondrian/src/main/java/mondrian/xmla/RowsetDefinition.java`:

| Rowset | Live connection behavior | Security classification |
|---|---|---|
| `DISCOVER_PROPERTIES` (`DiscoverPropertiesRowset`) | Always returns `false` | Provider-level. After bearer authentication, no catalog membership is required. |
| `DBSCHEMA_PROVIDER_TYPES` (`DbschemaProviderTypesRowset`) | Always returns `false` | Provider-level. After bearer authentication, no catalog membership is required. |
| `MDSCHEMA_PROPERTIES` (`MdschemaPropertiesRowset`) | Returns `false`; its member-property branch later opens a connection directly, while its cell-property branch does not | Catalog-scoped in all cases. Cubitus requires exactly one valid `CATALOG_NAME` restriction and authorizes it before either branch. |
| `DISCOVER_DATASOURCES` (`DiscoverDatasourcesRowset`) | Returns `false` only if the connection factory supplies a preconfigured response | Not connectionless in current Cubitus: both the active Mondrian server factory and degraded factory return `null`, so it remains connection-backed and fail-closed. If that behavior changes, it remains denied until explicitly classified. |

No other live `Rowset` subclass overrides `needConnection()`. All other
DISCOVER rowsets use the default connection-backed path.

Future or otherwise unclassified connectionless rowsets fail closed after
authentication until the design explicitly classifies them as provider-level
or catalog-scoped. An implementation allowlist contains only the two approved
provider-level request types; absence from that allowlist never implies public
or membership-free access.

### 12.2 Catalog-scoped metadata preflight

For `MDSCHEMA_PROPERTIES`, the secured handler requires the request's
`CATALOG_NAME` restriction to identify exactly one catalog. The preflight order
is:

```text
valid authenticated subject
    -> parse and validate XMLA request/restrictions
    -> resolve the identified catalog
    -> exact subject-to-RoleMember resolution
    -> zero matching roles: HTTP 403
    -> one or more roles: Mondrian union authorization
```

A missing, multiple-valued, unknown, or otherwise invalid mandatory catalog or
restriction is an XMLA request/protocol error. It is not translated into
`401` or `403`. Catalog membership resolution begins only after the request is
structurally valid and the catalog is resolved.

This mandatory-catalog rule intentionally tightens the inherited rowset's
currently optional `CATALOG_NAME` declaration at the Cubitus security boundary.
The preflight uses the same exact `RoleResolver` and intermediate-connection
discipline as the secured connection factory, then closes its connection. If
the member-property branch later asks for its own connection, normal secured
connection authorization runs again; Phase 2 does not add a cross-request or
cross-catalog authorization cache.

A preflight membership denial is converted to the same Cubitus-marked XMLA
access-denied fault used by the connection-backed path, allowing the guarded
servlet to return HTTP `403`. Parsing, restriction, and catalog-resolution
faults retain their ordinary XMLA fault category and inherited HTTP behavior.

### 12.3 Catalog/data authorization result

The authorization result is:

```text
zero exact memberships
    -> close connection
    -> typed Cubitus access denial
    -> HTTP 403

one exact membership
    -> setRoleNames([role])

multiple exact memberships
    -> setRoleNames([all matched roles])
    -> Mondrian RoleImpl.union
```

The secured factory's typed denial extends `SecurityException`, which the
existing `XmlaHandler` already maps to an XMLA access-denied fault. A narrow
`GuardedMondrianXmlaServlet.handleFault` override recognizes only this Cubitus
denial marker and changes the HTTP status to `403` while retaining the
structural SOAP fault. Other XMLA faults retain inherited status behavior.

No membership result may fall through to schema `defaultRole`, Mondrian's root
role, or unrestricted access.

## 13. HTTP and XMLA Contract

After Phase 2:

```text
GET /health
    -> 200 OK
    -> public liveness

POST /xmla without bearer token
    -> 401 + WWW-Authenticate: Bearer

POST /xmla with malformed, invalid, expired, or unverifiable token
    -> 401 + WWW-Authenticate: Bearer

POST /xmla with valid token requesting approved provider-level metadata
    -> normal provider metadata without catalog membership

POST /xmla with valid token and zero exact memberships
    (for catalog-scoped metadata or a connection-backed request)
    -> 403 + XMLA access-denied SOAP fault

POST /xmla with valid token and memberships
    -> normal XMLA processing under all matching roles
```

Authentication wraps XMLA rather than replacing it. Authenticated requests
retain SOAP envelope, Discover, Execute, and ordinary XMLA response structure.
Malformed requests, including missing or invalid mandatory catalog
restrictions, retain normal XMLA request/protocol fault behavior rather than
being mislabeled as authorization failures.

BeginSession, Session, and EndSession remain supported. Every HTTP request,
including requests carrying an XMLA session header, must independently include
a valid bearer token. Cubitus does not store a bearer token in Mondrian's XMLA
session state.

## 14. SOAP Credentials and Client Role Selection

HTTP Bearer/OIDC is the only Cubitus authentication mechanism for `/xmla`.

`GuardedMondrianXmlaServlet` overrides the protected SOAP-header seam to
pre-scan for the inherited WS-Security `UsernameToken` element before the
parent handler can store credentials in session state. Its presence is
rejected with a deterministic SOAP client fault. Unrelated XMLA session
headers continue through the inherited implementation.

Defense in depth at the secured connection factory rejects request-level JDBC
username/password properties. SOAP credentials therefore cannot:

- authenticate a Cubitus identity;
- select a Mondrian role;
- override datasource credentials; or
- be forwarded to the relational database.

The XMLA `Roles` property is not implemented. Any inherited role-name input is
rejected by the secured factory. Effective roles originate only from exact
memberships of the validated subject.

## 15. OIDC Configuration

Configuration follows the existing JVM-property-over-environment convention.
The Phase 2 keys are:

| JVM property | Environment variable | Requirement |
|---|---|---|
| `cubitus.oidc.issuer` | `CUBITUS_OIDC_ISSUER` | Required exact trusted issuer URL |
| `cubitus.oidc.audience` | `CUBITUS_OIDC_AUDIENCE` | Required audience value |
| `cubitus.oidc.jwsAlgorithms` | `CUBITUS_OIDC_JWS_ALGORITHMS` | Required comma-separated allowlist; security profile uses `RS256` |
| `cubitus.oidc.jwksUri` | `CUBITUS_OIDC_JWKS_URI` | Optional retrieval override; does not change issuer validation |

JVM properties take precedence. Values are trimmed as configuration values,
then validated; blank or malformed required configuration fails servlet/filter
initialization. There is no `security.enabled=false` fallback.

The optional JWK-set URI solves the normal split-address case where a token's
public issuer is a Windows-accessible localhost URL while Cubitus retrieves
keys from the Keycloak Compose service name. When absent, the provider lazily
retrieves the issuer's OpenID Provider metadata and uses its `jwks_uri`.

Issuer metadata and JWK retrieval are deferred until the first authenticated
request. Configuration construction performs no Keycloak network call, so a
Keycloak outage does not block Cubitus startup or `/health`.

The default Compose service supplies development defaults so ordinary
`docker compose up` still deploys a live Cubitus application even when the
profiled Keycloak service is absent:

```text
issuer     = http://localhost:${KEYCLOAK_HOST_PORT:-18081}/realms/cubitus
audience   = cubitus
algorithms = RS256
jwks URI   = http://keycloak:8080/realms/cubitus/protocol/openid-connect/certs
```

With the profile disabled, no authentication network call occurs until a
client submits a bearer token; that request fails closed if the issuer/JWK
endpoint is unavailable. Non-Compose deployments must supply their own valid
configuration. Operator overrides replace these development values without
changing the application contracts.

## 16. JWT Validation Contract

The server uses `com.nimbusds:nimbus-jose-jwt:10.10` and validates:

- compact signed JWT syntax;
- JWS signature using a key obtained from the configured/discovered JWK set;
- an explicit server-side JWS algorithm allowlist;
- exact issuer;
- audience containing the configured audience;
- required expiration time and current time before `exp`;
- `nbf` when present;
- required nonblank subject with no surrounding whitespace; and
- a fixed 60-second clock skew for time comparisons.

Unsigned tokens, encrypted tokens, algorithms outside the allowlist, and a JWT
whose header merely claims an allowed-looking algorithm without a valid
signature are rejected. Keycloak roles and groups are not read.

The security profile pins `RS256`. Operators may configure another Nimbus-
supported asymmetric JWS algorithm deliberately, but symmetric algorithms and
`none` are not accepted by the Phase 2 provider.

## 17. JWK Discovery, Caching, and Failure Behavior

Nimbus's `JWKSourceBuilder`/JWT processor provide the retrieval and validation
foundation. Phase 2 configures:

- lazy metadata/JWK retrieval;
- 2-second connect timeout;
- 3-second read timeout;
- 64 KiB maximum metadata or JWK response size;
- one bounded retry for a transient retrieval failure;
- five-minute successful JWK cache lifetime;
- refresh ahead during the final 30 seconds;
- retrieval rate limiting consistent with Nimbus's 30-second default; and
- refresh when an otherwise valid token presents an unknown `kid`.

A key already present in a still-valid cache may continue validating tokens
during a Keycloak outage. Phase 2 does not enable indefinite stale-key outage
tolerance. If the required key is absent, expired from the bounded cache, or
cannot be refreshed, authentication fails closed with `401`.

Discovery metadata is cached after successful retrieval for the process
lifetime; the JWK set remains independently refreshable. Supplying
`CUBITUS_OIDC_JWKS_URI` skips discovery but not issuer, audience, time,
algorithm, or signature validation.

## 18. Dependency and License Boundary

Nimbus belongs only in `server/pom.xml` as a normal compile dependency because
server classes compile against it and the WAR must package it. Its version is
centralized in the root POM. `mondrian/pom.xml` remains unchanged.

Repository-external inspection of the published 10.10 POM established:

- base bytecode targets Java 7 with a Java 9 multi-release section, so it is
  compatible with Cubitus Java 17;
- Gson and JCIP annotations are shaded and relocated into the Nimbus JAR;
- Tink and Bouncy Castle artifacts are optional;
- remaining declared dependencies are test-only; and
- the license is Apache License 2.0.

The resulting default runtime footprint is exactly one new JAR:

```text
nimbus-jose-jwt-10.10.jar
```

No separate Gson, JCIP, Tink, or Bouncy Castle JAR is expected. The published
Nimbus JAR contains no `META-INF` license/notice entry, so the server adds a
specific Apache-2.0 license notice under the existing WAR license directory and
the Docker runtime license directory. The existing project and CUP notices
remain intact.

`verify-war.sh` must continue exact runtime-inventory comparison and positively
assert:

- Nimbus appears exactly once in the Maven runtime inventory;
- Nimbus appears exactly once in `WEB-INF/lib`;
- no unexpected companion JAR appears;
- the Nimbus Apache-2.0 notice is present;
- existing pgJDBC, CUP, JavaCC, Servlet/JSP, source-file, `jdeps`, project
  license, CUP license, and health-independence checks still pass.

The Docker/container verifier also proves the Nimbus JAR and notice reach the
deployed runtime image. A minimal Dockerfile notice copy is justified by the
new third-party license; no other image construction change is required.

## 19. Keycloak Development Profile

`compose.yaml` gains a `keycloak` service under the `security` profile.
Without a profile:

```text
docker compose up
    -> cubitus only
```

With temporary development credentials supplied:

```text
docker compose --profile security up
    -> cubitus + keycloak
```

The service contract is:

- image `quay.io/keycloak/keycloak:26.8.2`;
- command `start-dev --import-realm`;
- explicit documentation that `start-dev` is development/test-only;
- `KC_HOSTNAME` set to the complete Windows-facing localhost issuer URL;
- generated `KC_BOOTSTRAP_ADMIN_USERNAME` and
  `KC_BOOTSTRAP_ADMIN_PASSWORD` supplied only to the scoped development run;
- container HTTP port `8080`;
- localhost-only publication
  `127.0.0.1:${KEYCLOAK_HOST_PORT:-18081}:8080`;
- health enabled with the management endpoint on internal port `9000`;
- management port not published to the host;
- a service-native bounded healthcheck against `/health/ready` without adding
  an external HTTP client to the image;
- `mem_limit: 1g`, consistent with Keycloak's documented container guidance;
- no explicit global container name or network name;
- no restart policy;
- no persistent named volume; Keycloak development storage is disposable;
- no PostgreSQL service for Keycloak in Phase 2; and
- no `depends_on` from Cubitus to Keycloak.

The service mounts the committed credential-free realm fixture read-only at
`/opt/keycloak/data/import` and passes through only the temporary bootstrap and
test-password environment variables used by the fixture. Missing credentials
make profiled realm startup fail clearly; they do not affect profile-free
`docker compose up` because the Keycloak service is not selected.

The lack of `depends_on` is intentional: Cubitus starts and remains live when
Keycloak is unavailable. Authentication requests that require unavailable keys
fail closed.

Keycloak's exact image tag exists as a multi-architecture manifest. Digests
remain optional under the Phase 1 image policy; a version change is deliberate
and reviewed.

## 20. Development Addressing and Isolation

`KEYCLOAK_HOST_PORT` follows the Phase 1 host-port convention:

- default developer host port `18081`;
- explicit caller override supported;
- host IP fixed to `127.0.0.1`;
- container port fixed to `8080`;
- no `0.0.0.0` publication; and
- an occupied port fails clearly or acceptance selects another free bounded
  port without touching its owner.

Keycloak is configured to issue tokens with the Windows-facing issuer:

```text
http://localhost:<keycloak-host-port>/realms/cubitus
```

Cubitus validates that exact issuer but, in the Compose profile, retrieves keys
through the internal address:

```text
http://keycloak:8080/realms/cubitus/protocol/openid-connect/certs
```

The separate JWK retrieval URI changes transport routing only; it never changes
the required token issuer.

Compose project scoping remains the isolation boundary. Acceptance uses unique
project names and never stops, pauses, restarts, or reconfigures unrelated
containers.

## 21. Keycloak Realm and Client Fixture

A committed credential-free realm fixture defines:

- realm `cubitus`;
- a public acceptance client with client/audience value `cubitus`;
- an explicit audience protocol mapper so access tokens contain `aud=cubitus`;
- direct-access grants only for automated development acceptance;
- no Keycloak realm roles, client roles, or groups for OLAP authorization; and
- four users with stable IDs and no committed password values.

Stable acceptance subjects are:

| User | Subject/User ID | Membership |
|---|---|---|
| subject-a | `11111111-1111-1111-1111-111111111111` | WidgetAccess |
| subject-b | `22222222-2222-2222-2222-222222222222` | GadgetAccess |
| subject-c | `33333333-3333-3333-3333-333333333333` | WidgetAccess + GadgetAccess |
| subject-d | `44444444-4444-4444-4444-444444444444` | none |

The fixture uses Keycloak-supported environment substitution for credential
fields. The acceptance runner generates independent random bootstrap-admin and
test-user passwords for every run, exports them only to the scoped Compose
process, never prints them, and unsets them during cleanup. No `.env`, client
secret, password, token, or credential-bearing realm document is committed.

The public direct-grant client and development realm are acceptance aids, not
production Keycloak configuration.

## 22. Security Catalog Fixture

Phase 2 adds a separate security catalog based on the deterministic Phase 0.5
warehouse. The original `HelloWorld.xml`, SQL seed, requests, and expected
results remain intact.

The security catalog keeps schema `HelloWorld`, cube `Sales`, Product
hierarchy, Sales Amount, and Quantity, then adds:

```xml
<Role name="WidgetAccess">
  <RoleMember name="11111111-1111-1111-1111-111111111111"/>
  <RoleMember name="33333333-3333-3333-3333-333333333333"/>
  <SchemaGrant access="none">
    <CubeGrant cube="Sales" access="all">
      <HierarchyGrant hierarchy="[Product]" access="custom"
          rollupPolicy="partial">
        <MemberGrant member="[Product].[Widget]" access="all"/>
      </HierarchyGrant>
    </CubeGrant>
  </SchemaGrant>
</Role>

<Role name="GadgetAccess">
  <RoleMember name="22222222-2222-2222-2222-222222222222"/>
  <RoleMember name="33333333-3333-3333-3333-333333333333"/>
  <SchemaGrant access="none">
    <CubeGrant cube="Sales" access="all">
      <HierarchyGrant hierarchy="[Product]" access="custom"
          rollupPolicy="partial">
        <MemberGrant member="[Product].[Gadget]" access="all"/>
      </HierarchyGrant>
    </CubeGrant>
  </SchemaGrant>
</Role>
```

The exact XML must be validated against current Mondrian grant syntax before
container acceptance. The fixture has no `defaultRole`; access never relies on
one because Cubitus rejects zero matches before returning a connection.

Expected role-filtered outcomes are:

| Subject | Visible leaf products | Sales Amount | Quantity |
|---|---|---:|---:|
| A | Widget | 25.00 | 5 |
| B | Gadget | 60.00 | 7 |
| C | Widget, Gadget | 85.00 total | 12 total |
| D | none; request denied | n/a | n/a |

Subject C proves additive union. Member-level values remain Widget `25.00/5`
and Gadget `60.00/7`; its six-cell full query remains `85/12`, `25/5`, and
`60/7` in the existing multidimensional layout.

## 23. Membership Lifecycle

Role definitions, grants, and memberships remain catalog-backed. The supported
lifecycle is:

```text
edit catalog
    -> restart Cubitus
```

Phase 2 does not expose membership administration or cache invalidation.
Phase 3 may add model/security administration, and Phase 6 may later move
Cubitus metadata to PostgreSQL. Neither is anticipated in this implementation.

## 24. Future Operational Permissions

The conceptual future role model remains:

```text
Role
├── membership
├── Mondrian OLAP grants
└── Cubitus operational permissions
```

Phase 2 implements only identity, membership resolution, and Mondrian
query/data authorization. Future DDL/security-management permissions in Phase
3 and processing permissions in Phase 16 are Cubitus-enforced and additive
across roles. `mondrian.olap.Role` is not extended for them.

## 25. Unit and Component Test Strategy

### 25.1 Authentication configuration and filter

Tests cover:

- JVM-property precedence over environment values;
- missing or malformed required configuration;
- no Authorization header;
- duplicate Authorization values;
- wrong scheme;
- blank bearer value;
- provider failure mapping to `401` plus `WWW-Authenticate`;
- valid token producing an immutable request-local `SecurityContext`;
- no raw token in context, response, or log messages; and
- `/health` not passing through the filter.

### 25.2 Nimbus provider

Tests use JDK facilities and Nimbus itself with a local in-process metadata/JWK
endpoint; no live Keycloak or new testing framework is required. They cover:

- valid RS256 signature;
- malformed JWT;
- bad signature;
- wrong issuer;
- wrong audience;
- missing/expired `exp`;
- future `nbf`;
- unsupported or unsigned algorithm;
- missing, blank, and whitespace-bearing `sub`;
- valid subject creation;
- cached-key validation during a bounded endpoint outage;
- unknown `kid` refresh; and
- failed unknown-key refresh denying authentication.

### 25.3 Role resolver and secured factory

Tests cover:

- exact subject match;
- case-different subject does not match;
- no trimming of subject or membership;
- null/blank subject cannot enter resolution;
- one membership;
- multiple memberships in catalog order;
- duplicate membership does not duplicate a role;
- zero memberships closes the connection and denies access;
- `setRoleNames` receives all matches;
- no group input exists;
- inherited role-name input is rejected;
- request username/password properties are rejected; and
- scope cleanup occurs on success and every failure path.

### 25.4 Servlet/XMLA bridge

Tests cover:

- missing request context denied;
- context established before inherited processing and cleared afterward;
- every connectionless rowset still requires bearer authentication;
- `DISCOVER_PROPERTIES` and `DBSCHEMA_PROVIDER_TYPES` are the complete
  provider-level allowlist and permit an authenticated zero-membership
  subject;
- `MDSCHEMA_PROPERTIES` requires one valid `CATALOG_NAME`, resolves that
  catalog, and denies zero membership with `403`;
- missing, multiple-valued, and invalid `CATALOG_NAME` restrictions produce
  XMLA request/protocol faults rather than `401` or `403`;
- an unknown or newly added connectionless rowset fails closed until it is
  explicitly classified;
- current `DISCOVER_DATASOURCES` remains connection-backed because the active
  factory has no preconfigured response;
- Cubitus authorization denial becomes HTTP `403` with a SOAP fault;
- unrelated XMLA faults retain inherited behavior;
- SOAP UsernameToken rejected before credentials are stored or forwarded;
- BeginSession, Session, and EndSession remain accepted with bearer auth; and
- a session request without bearer authentication remains `401`.

## 26. Container Security Acceptance

A separate `verify-security.sh` acceptance uses:

- `compose.yaml` with profile `security`;
- the existing `compose.hello-world.yaml` PostgreSQL topology;
- the exact Keycloak image;
- the security catalog;
- existing deterministic SQL and XMLA request structures;
- unique Compose project and collision-safe localhost ports; and
- Python standard-library JSON/XML validation.

The runner:

1. validates host prerequisites without installing packages;
2. selects free bounded localhost ports for Cubitus and Keycloak, or validates
   caller-provided ports without disturbing their owners;
3. generates random bootstrap-admin and test-user passwords;
4. creates temporary credential-bearing datasource configuration outside the
   repository;
5. starts the project and waits for PostgreSQL and Keycloak through bounded
   service-native healthchecks;
6. proves Cubitus `/health` is `200 OK` independently;
7. obtains A, B, C, and D tokens from Keycloak without logging credentials or
   tokens;
8. confirms each token's subject equals its predetermined fixture user ID;
9. verifies unauthenticated Discover and Execute return `401`;
10. verifies a structurally invalid/tampered token returns `401`;
11. verifies subject D can access authenticated `DISCOVER_PROPERTIES` and
    `DBSCHEMA_PROVIDER_TYPES` without catalog membership;
12. verifies subject D receives `403` plus a SOAP access-denied fault for
    catalog-scoped `MDSCHEMA_PROPERTIES` and connection-backed Discover and
    Execute requests;
13. verifies missing and invalid `MDSCHEMA_PROPERTIES` `CATALOG_NAME`
    restrictions remain XMLA request/protocol faults, not authorization
    failures;
14. verifies A discovers and queries Widget only, with exact Decimal values
    `25.00` and `5`;
15. verifies B discovers and queries Gadget only, with exact Decimal values
    `60.00` and `7`;
16. verifies C discovers Widget and Gadget and executes under the union with
    exact totals `85.00` and `12` plus exact member values;
17. verifies a case-changed subject does not gain membership in component
    tests, since Keycloak's stable fixture subjects themselves are lowercase
    UUIDs;
18. verifies a valid bearer plus SOAP UsernameToken is explicitly rejected;
19. verifies client-supplied role-like properties cannot expand access;
20. exercises one bearer-authenticated BeginSession/Session/EndSession flow;
21. proves the deployed Nimbus and pgJDBC `42.7.14` JARs and license notices;
22. prints authoritative localhost endpoints reported by Compose; and
23. performs checked teardown on success, failure, and signals.

Response validation is structural. It rejects SOAP Faults where success is
expected, requires them for denial cases, compares cells with Python `Decimal`,
and never greps numeric XML fragments.

## 27. Regression Strategy

Phase 1 `verify-compose-config.sh` remains unchanged and must still prove the
default resolved service list is exactly `cubitus`. A separate profile-aware
static assertion proves enabling `security` adds exactly `keycloak`, retains
localhost-only publications, publishes no management port, and adds no named
volume or global network.

The authentication boundary necessarily changes unauthenticated Phase 0.5
runtime behavior. Regression is preserved as follows:

- original deterministic SQL, catalog, raw XMLA requests, and exact result
  definitions remain committed and unchanged;
- the Phase 2 security catalog is a separate derivative fixture;
- the configured security acceptance re-proves the full Phase 0.5 warehouse,
  MDX, SQL-backed totals, DISCOVER, and EXECUTE path using subject C;
- the degraded container verifier keeps `/health` and runtime/filesystem/
  license/cleanup assertions, adds unauthenticated `/xmla` `401`, and uses a
  valid acceptance bearer when it needs to prove the configured security layer
  still reaches the existing controlled datasource-unavailable `503` path;
- no verifier introduces an authentication bypass; and
- the existing Phase 0.5 script is updated only where bearer authentication is
  now inherently required, without weakening its data/result assertions.

If sharing Keycloak startup between acceptance scripts would couple otherwise
independent gates, the implementation plan should keep one Phase 2 orchestrator
and invoke the existing structural validators rather than duplicate topology or
assertion logic.

## 28. Secrets, Tokens, and Checked Teardown

Committed assets are credential-free. Runtime secrets include bootstrap-admin
password, test-user passwords, PostgreSQL password, datasource configuration,
access tokens, and token responses.

Acceptance must:

- use `umask 077` and a validated `/tmp` root;
- generate secrets with Python's `secrets` module;
- keep credential-bearing files mode `0600` and configuration directories
  non-world-accessible;
- avoid putting tokens or passwords in committed files, JVM arguments, image
  layers, normal diagnostics, or shell tracing;
- redact every generated secret and token from failure logs;
- avoid a committed `.env`;
- mount imported/configuration content read-only where applicable;
- use a unique Compose project name;
- run `down --volumes --remove-orphans` with a bounded timeout;
- verify no project-labelled container, network, or volume remains;
- remove temporary configs, responses, headers, token files, logs, and realm
  material; and
- unset secret environment variables before exit.

Cleanup failure changes an otherwise successful run to failure. Unrelated
containers are never inspected beyond what is required to select a free port,
and are never modified.

## 29. Logging and Error Handling

Security logs record only coarse events useful to operators:

- authentication succeeded/failed without token or claim content;
- JWK retrieval/refresh category without credentials;
- authorization membership count and denial without email/username; and
- configuration errors without secrets.

The validated subject is a stable identifier but still security-sensitive. It
may appear at debug level only when needed for diagnosis, never alongside a
token. Normal logs avoid it.

Malformed configuration fails deployment clearly. Keycloak network failure
does not terminate Cubitus, change `/health`, or produce access. Connection,
role-resolution, and SOAP failures close acquired resources.

## 30. Documentation Contract

Operator documentation must describe:

- default bearer requirement for `/xmla`;
- public liveness-only `/health`;
- issuer, audience, algorithm, and optional internal JWK URI configuration;
- exact subject-based catalog membership and restart lifecycle;
- authenticated provider-level metadata versus membership-protected
  catalog-scoped metadata, including mandatory `CATALOG_NAME` for
  `MDSCHEMA_PROPERTIES`;
- `401` versus `403` behavior;
- ignored Keycloak roles/groups and unsupported XMLA role selection;
- optional `security` profile startup and its `start-dev` limitation;
- `KEYCLOAK_HOST_PORT` and Windows localhost access;
- management health remaining internal;
- generated credential handling and teardown;
- Keycloak outage/cache behavior; and
- production deployment needing a separately designed production Keycloak
  configuration rather than this development profile.

The root README receives only a concise security/profile summary and links to
the operator document; it does not duplicate the full contract.

## 31. Expected Repository Surfaces

Likely modified files:

```text
pom.xml
server/pom.xml
compose.yaml
server/src/main/webapp/WEB-INF/web.xml
server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java
server/src/test/scripts/verify-war.sh
server/src/test/scripts/verify-container.sh
server/src/test/scripts/verify-hello-world.sh
Dockerfile
docs/docker-xmla-server.md
README.md
```

Likely new boundaries:

```text
server/src/main/java/org/cubitus/server/security/**
server/src/test/java/org/cubitus/server/security/**
server/src/test/resources/security/keycloak/cubitus-realm.json
server/src/test/resources/security/HelloWorldSecurity.xml
server/src/test/resources/security/expected-results.json
server/src/test/scripts/verify-security.sh
server/src/test/scripts/verify-security-response.py
server/src/main/webapp/META-INF/licenses/NIMBUS-JOSE-JWT-APACHE-2.0-LICENSE.txt
```

The implementation plan may refine filenames, but must preserve the boundaries
and behavior above.

## 32. Files and Boundaries Expected to Remain Unchanged

No Phase 2 requirement justifies modifying:

```text
mondrian/**
server/src/test/resources/hello-world/init.sql
server/src/test/resources/hello-world/HelloWorld.xml
server/src/test/resources/hello-world/discover-members.xml
server/src/test/resources/hello-world/execute-sales.xml
server/src/test/resources/hello-world/expected-results.json
server/src/test/scripts/verify-compose-config.sh
.vscode/**
docs/architecture/**
master
```

The MDX parser/evaluator, Mondrian Role/Grant implementation, ROLAP SQL engine,
XMLA request parser, and `/health` implementation remain unchanged. Any need to
change them is a material architecture conflict requiring user review.

## 33. Complete Verification Contract

Before Phase 2 can be considered locally complete, verification must prove:

1. all server unit/component tests pass on Java 17;
2. all authentication failure modes return `401`;
3. valid exact subject produces `SecurityContext`;
4. case-different and whitespace-bearing subjects cannot match;
5. approved provider-level rowsets accept an authenticated zero-membership
   subject without constructing a fake/default catalog;
6. catalog-scoped and connection-backed zero membership returns `403`, never
   default/root access;
7. `MDSCHEMA_PROPERTIES` requires and authorizes exactly one valid catalog;
8. malformed catalog restrictions remain XMLA protocol errors;
9. every current connectionless rowset is explicitly classified and an
   unclassified future rowset fails closed;
10. one and multiple memberships resolve correctly;
11. Mondrian union is additive for subject C;
12. SOAP credentials are rejected and never reach JDBC;
13. standard authenticated Discover, Execute, and XMLA sessions work;
14. Nimbus 10.10 appears exactly once and optional crypto dependencies do not
    appear unexpectedly;
15. all existing WAR/CUP/pgJDBC/Servlet/JSP/license checks pass;
16. default Compose still resolves to only Cubitus;
17. security profile resolves to Cubitus plus Keycloak;
18. Keycloak uses the exact image, localhost-only main port, internal-only
    management health, no persistent volume, and `1g` memory limit;
19. Cubitus starts and `/health` passes while Keycloak is absent;
20. cached known-key and unknown-key outage behavior fails safely;
21. subject A, B, C, and D container outcomes match the exact matrix;
22. Phase 0.5 deterministic OLAP totals remain exact under subject C;
23. Phase 1 static Compose contract remains green;
24. no credentials are committed or leaked in diagnostics;
25. unrelated products remain untouched; and
26. checked teardown leaves no project resources or temporary secret files.

Host Maven execution, if later required by the implementation plan, must use
the established disposable `/tmp` user-home and repository isolation and must
not read or use historical Maven user configuration.

## 34. Risks and Mitigations

| Risk | Mitigation |
|---|---|
| Inherited membership grants case-insensitive or default/root access | Do not populate `authenticatedUser`; resolve exact memberships in Cubitus and reject empty results. |
| A token chooses its own algorithm | Enforce an asymmetric server-side allowlist before signature validation. |
| Key rotation causes prolonged denial | Cache bounded keys and refresh on unknown `kid` with bounded retry/timeouts. |
| Keycloak outage causes startup failure | Defer all discovery/JWK network work until an authenticated request. |
| Stale keys fail open indefinitely | Keep a five-minute cache and do not enable indefinite outage tolerance. |
| Public issuer is unreachable from the Cubitus container | Validate the public issuer but allow a separately configured internal JWK retrieval URI. |
| SOAP credentials override JDBC credentials | Reject UsernameToken early and reject request credentials again at the secured factory. |
| XMLA session bypasses bearer auth | Authenticate every HTTP request; never store bearer tokens in XMLA session state. |
| Provider metadata accidentally becomes anonymous | Keep all `/xmla` requests behind the bearer filter; provider-level classification waives only catalog membership. |
| Connectionless catalog metadata bypasses role resolution | Classify `MDSCHEMA_PROPERTIES` as catalog-scoped and require catalog authorization before inherited processing. |
| New connectionless rowset silently bypasses authorization | Use an explicit provider-level allowlist and fail closed for every unclassified request type. |
| Malformed catalog request is mislabeled as forbidden | Validate request structure and catalog identity before membership resolution; retain XMLA protocol faults. |
| Keycloak consumes shared WSL memory | Profile-only startup and explicit `1g` development memory limit. |
| Profile breaks lightweight default | Keep Keycloak behind `security` and retain Phase 1 exact default-model verification. |
| Acceptance leaks passwords or tokens | Generated per-run secrets, no shell tracing, redaction, restrictive files, checked teardown. |
| New JAR lacks embedded license | Package and verify an explicit Nimbus Apache-2.0 notice in WAR and image. |
| Security work drifts into later phases | Preserve explicit exclusions and treat Mondrian-core, metadata, gateway, REST, and operational permissions as approval boundaries. |

## 35. Builder Discretion and Approval Boundary

The builder may make minor choices that do not alter the approved architecture,
including exact package-private helper names, test fixture helper layout, and
whether the security XML validator extends or imports existing Python parsing
helpers.

The following are not builder discretion and require renewed approval:

- changing the identity key away from exact validated `sub`;
- accepting multiple issuers;
- allowing Keycloak roles/groups to grant OLAP access;
- allowing zero membership to reach a default/root role;
- adding a provider-level rowset to the membership-free allowlist;
- changing `MDSCHEMA_PROPERTIES` from catalog-scoped or removing its mandatory
  `CATALOG_NAME` rule;
- allowing an unclassified connectionless rowset to proceed;
- adding an authentication-disable switch;
- changing the `401`/`403` contract;
- using a symmetric or token-selected algorithm;
- modifying Mondrian core;
- publishing Keycloak management or PostgreSQL ports;
- adding persistent Keycloak/PostgreSQL infrastructure;
- adding a gateway, REST API, Redis, metadata database, or operational
  permissions; or
- weakening existing XMLA, WAR, container, cleanup, or deterministic-result
  assertions.

### Approved connectionless-rowset policy

The user resolved the builder question as follows:

- every `/xmla` request requires valid bearer authentication;
- `DISCOVER_PROPERTIES` and `DBSCHEMA_PROVIDER_TYPES` are provider-level and
  need no catalog membership after authentication;
- `MDSCHEMA_PROPERTIES` is catalog-scoped, requires `CATALOG_NAME`, and denies
  zero matching catalog roles with `403`;
- malformed or unresolved mandatory catalog input remains an XMLA
  request/protocol fault rather than an authorization denial;
- current connection-backed DISCOVER/EXECUTE stays fail-closed; and
- every future or unclassified connectionless rowset fails closed until
  explicitly classified.

This policy creates no fake/default catalog for provider-level metadata and
does not alter exact subject matching, role union, SOAP credential rejection,
client-role rejection, Mondrian core, or future Cubitus operational-permission
extensibility. No material design question remains.

## 36. External Selection Evidence

The dependency and image decisions were checked against primary sources on
2026-11-16:

- Maven Central POM for `com.nimbusds:nimbus-jose-jwt:10.10`;
- Nimbus/Connect2id JWT validation and enhanced JWK retrieval documentation;
- Keycloak 26.8.2 container, health, management-interface, and import
  documentation; and
- the Quay repository API for tag `26.8.2`.

These checks confirm the selected versions and design-time behavior. They do
not replace implementation-time Maven dependency resolution, WAR verification,
container pull, unit tests, or acceptance.

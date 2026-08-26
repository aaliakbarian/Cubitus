# Cubitus Docker XMLA Server Design

**Date:** 2026-08-26

**Branch:** `build/docker-xmla-server`

**Base:** `build/standalone-maven` at `c331a0de4725038bef8f9a504ed1530ccdba110d`

**Status:** Approved design; implementation not started

## Goal

Package Cubitus as a minimal Dockerized XMLA OLAP server. The container runs the existing Mondrian engine on Tomcat 10.1 and Java 17, exposes XMLA at `/xmla`, and exposes an application-liveness endpoint at `/health`.

The container and web application must deploy successfully without a datasource configuration. In that state, health remains successful and XMLA requests fail with a controlled HTTP 503 response. Supplying configuration requires a container restart; hot reload is not part of this milestone.

## Scope

This milestone adds one `server` WAR module and Docker/Compose packaging. The Maven reactor contains only:

- the existing `mondrian` engine module;
- the new `server` module.

The existing coordinates and Java packages of the Mondrian engine remain unchanged. Workbench and assemblies remain in the repository but outside the reactor and Docker build context.

The milestone does not add:

- Workbench, assemblies, Pentaho Server, or a client/demo application;
- a database-specific JDBC driver;
- a database container or external database integration;
- FoodMart;
- a successful configured XMLA request or MDX query acceptance test;
- migration of the legacy `-DrunITs` flow;
- Java package or existing Maven-coordinate renaming;
- authentication, authorization, TLS termination, or reverse-proxy configuration;
- a container-native Docker health check;
- datasource or catalog hot reload.

## Repository Findings

The standalone Maven Central milestone builds only `mondrian` on Java 17. `mondrian.xmla.impl.MondrianXmlaServlet` already uses Jakarta Servlet APIs and is compatible with a Servlet 6 container.

`XmlaServlet.init(ServletConfig)` immediately calls `createConnectionFactory(ServletConfig)`. The existing `MondrianXmlaServlet` cannot initialize without a datasource location because `UrlRepositoryContentFinder` rejects a null URL. Therefore, degraded startup requires a server-module guard before inherited Mondrian server creation.

The generated Mondrian parser extends `java_cup.runtime.lr_parser`. The four CUP 10k runtime classes are required at runtime, while the CUP generator and JavaCC are build tools. The full `edu.princeton.cup:java-cup:10k` artifact contains generator and example classes and must not be copied into the runtime WAR.

## Application Architecture

The `server` module produces a normal WAR build artifact. The image build expands that WAR and installs it as Tomcat's `webapps/ROOT/` application, with two servlets:

| Endpoint | Component | Purpose |
| --- | --- | --- |
| `GET /health` | Health servlet | Web-application liveness/deployment check |
| `POST /xmla` | Guarded `MondrianXmlaServlet` subclass | Existing Mondrian XMLA behavior or controlled degraded response |

Both servlets use positive `load-on-startup` values. Health initializes first and guarded XMLA second, for example values 1 and 2. This ensures the XMLA servlet resolves configuration and establishes a fixed state during deployment rather than on its first request.

The new module owns only HTTP hosting policy, datasource-path resolution, degraded-mode behavior, WAR assembly, and container packaging. It does not change the Mondrian engine servlet or OLAP behavior.

### Guarded XMLA Servlet Lifecycle

The guarded subclass overrides `createConnectionFactory(ServletConfig)` and `doPost(HttpServletRequest, HttpServletResponse)`.

During `createConnectionFactory` it resolves the datasource path using the configuration contract below.

If the resolved value is absent, blank after precedence processing, nonexistent, not a regular file, or unreadable, the servlet:

1. records an unconfigured state;
2. does not call `super.createConnectionFactory(...)`;
3. does not construct a `MondrianServer` or `XmlaHandler`;
4. returns an inert `XmlaHandler.ConnectionFactory`, allowing servlet initialization to complete.

The inert factory implements the complete interface:

- `getConnection(...)` throws a clear `SQLException` stating that Cubitus datasource configuration is unavailable;
- `getPreConfiguredDiscoverDatasourcesResponse()` returns `null`;
- neither method performs filesystem, network, JDBC, or database work.

The inert factory is a defensive invariant. Unconfigured `doPost` returns before inherited processing and therefore never invokes it or constructs an `XmlaHandler`.

If the resolved file is a readable regular file, the servlet delegates to `super.createConnectionFactory(...)`. It sets configured state only after that call returns successfully. If inherited initialization fails, the exception propagates normally and configured state is not established.

The state is fixed for the servlet lifecycle. A restart is required after mounting, replacing, or changing datasource configuration.

### Resolved Servlet Configuration

Normal Mondrian initialization receives a small `ServletConfig` adapter. The adapter:

- delegates `getServletName()`;
- delegates `getServletContext()`;
- preserves every unrelated initialization parameter and its enumeration;
- overrides only `DataSourcesConfig` with the resolved datasource file URI;
- includes `DataSourcesConfig` in the parameter enumeration even if it was absent from the original configuration.

The URI is produced programmatically from the resolved filesystem path, equivalent to:

```java
path.toAbsolutePath().normalize().toUri().toString()
```

Operators supply filesystem paths, not manually constructed `file:` URIs.

### XMLA Endpoint

In unconfigured state, `POST /xmla` returns:

- HTTP 503 Service Unavailable;
- `text/plain; charset=UTF-8`;
- the fixed message `Cubitus XMLA service is unavailable: datasource configuration is missing or unreadable.`

The response contains no resolved path, XML content, credentials, or stack trace. It does not enter inherited XMLA processing.

In configured state, `doPost` delegates directly to `super.doPost(...)`. Existing Mondrian XMLA/SOAP content negotiation, callbacks, responses, and faults remain unchanged. Other HTTP methods retain inherited/default servlet semantics.

### Health Endpoint

`GET /health` returns:

- HTTP 200;
- `text/plain; charset=UTF-8`;
- the fixed body `OK`.

Health is explicitly a liveness and deployment endpoint, not a readiness or database-health endpoint. It does not inspect or access datasource configuration, catalog XML, Mondrian state, JDBC drivers, or database connectivity. It exposes no version or configuration data.

## Configuration Contract

The guarded XMLA servlet uses the first nonblank value in this order:

1. JVM system property `cubitus.datasources`;
2. environment variable `CUBITUS_DATASOURCES`;
3. `/opt/cubitus/config/datasources.xml`.

Blank values are treated as unset. The selected value is interpreted as a filesystem path and must identify a readable regular file.

Only missing or inaccessible files enter degraded mode. If a readable file exists, normal Mondrian initialization is used. A malformed datasource document or any other genuine Mondrian initialization failure is not converted into missing-configuration degraded mode. If Mondrian defers parsing until an XMLA request, that later error also follows existing Mondrian behavior rather than the guard's 503 response.

### Datasource and Catalog Mounts

The image contains no `datasources.xml` and no catalog/schema XML. Operators mount them read-only.

The default layout is:

```text
/opt/cubitus/config/datasources.xml
/opt/cubitus/config/catalogs/*.xml
```

Datasource paths are converted to URIs by the server. Datasource catalog definitions should likewise use file URIs derived from normalized external paths, such as `file:/opt/cubitus/config/catalogs/Sales.xml`. A bare catalog path beginning with `/` is not recommended because the existing `ServletContextCatalogLocator` interprets it as a WAR resource.

Catalog/schema XML must not contain database credentials.

### Credentials and Secrets

The datasource path is nonsecret and may be supplied through an environment variable. Credential-bearing datasource contents are secret.

When `datasources.xml` contains JDBC credentials, it is an operator-owned external secret. It must not be:

- committed to Git;
- placed in the repository or Docker build context;
- copied into an image layer;
- printed in logs;
- translated into JVM command-line properties.

The preferred mechanism is a Docker Compose secret or an equivalent read-only external secret file. `CUBITUS_DATASOURCES` may point to a path such as `/run/secrets/cubitus_datasources`, or Compose may target the secret at the default datasource location.

File-backed Compose secrets are bind mounts and may not honor requested UID, GID, or mode remapping. Acceptance therefore verifies actual readability and non-writability from the running container's normal non-root identity.

No JDBC driver is packaged in this milestone. JDBC-driver strategy and configured XMLA/MDX verification belong to the next database-integration milestone.

## Maven and WAR Packaging

The root POM adds `server` after `mondrian`; it does not add Workbench or assemblies. The server module uses WAR packaging and depends on the reactor-built Mondrian artifact.

Jakarta Servlet and JSP APIs are container-provided and absent from `WEB-INF/lib`. The complete CUP and JavaCC artifacts are also excluded from the WAR.

### Minimal CUP Runtime

The build stage may resolve and execute the complete `edu.princeton.cup:java-cup:10k` artifact for parser generation. The server WAR extracts and packages only:

```text
java_cup/runtime/Scanner.class
java_cup/runtime/Symbol.class
java_cup/runtime/lr_parser.class
java_cup/runtime/virtual_parse_stack.class
```

These classes live under `WEB-INF/classes`. The full CUP JAR, `java_cup.Main`, generator implementation, examples, and other tooling classes are absent.

The WAR preserves the complete CUP 0.10k copyright, permission, and warranty disclaimer under `META-INF/licenses/`. Acceptance performs bytecode dependency analysis against the current built Mondrian JAR and the extracted runtime classes. The packaged set is accepted only if every `java_cup.runtime` reference closes over those four classes.

JavaCC-generated Mondrian parser classes are ordinary engine runtime classes and remain in the Mondrian JAR. The JavaCC tool and its classes are absent from the WAR and runtime image.

Cubitus `LICENSE.TXT` remains in the engine JAR and is also installed conspicuously in `/opt/cubitus/licenses/LICENSE.TXT` in the image. The CUP notice is installed alongside it.

Removing Tomcat's default applications does not remove or replace the Tomcat/Temurin license and provenance material supplied by the official runtime image. Acceptance preserves and verifies those base-image notices in addition to the Cubitus and CUP notices.

## Docker Image

The multi-stage Dockerfile uses exact official image tags:

- builder: `maven:3.9.16-eclipse-temurin-17-noble`;
- runtime: `tomcat:10.1.59-jre17-temurin-noble`.

The tags must not float. If either exact tag becomes unavailable before implementation, the implementation plan must re-verify Docker Official Images and deliberately choose another exact tag.

The builder runs exactly:

```text
mvn -pl server -am clean package
```

It uses ordinary Maven defaults and Maven Central only. It does not use the prohibited bootstrap settings or local repository and declares no Pentaho/Hitachi repository.

The Dockerfile copies only root build metadata, the license/readme material required by the build, the `mondrian` build files and source tree, and the new `server` build files and source tree. It does not copy the repository wholesale.

The runtime stage:

- removes Tomcat default/example applications and `webapps.dist`;
- copies only the build-time-expanded server application into `webapps/ROOT/`;
- does not retain `ROOT.war` in the runtime image;
- copies Cubitus and CUP notices into `/opt/cubitus/licenses/`;
- creates an empty `/opt/cubitus/config` mount point;
- uses `catalina.sh run` as the foreground PID 1 execution path;
- contains no Maven cache, source tree, generated-source tree, Workbench, assemblies, demo/client, Pentaho Server, full CUP generator, or JavaCC tool.

### Non-Root Runtime and Filesystem Policy

The runtime image creates a dedicated numeric UID and GID, `10001:10001`, and switches to that identity before the inherited Tomcat command executes.

The following are non-writable by that identity:

- Tomcat `bin/`;
- Tomcat `lib/`;
- Tomcat `conf/`;
- Tomcat `webapps/`;
- the deployed `webapps/ROOT/` tree;
- application `WEB-INF/classes/`;
- application `WEB-INF/lib/`;
- `/opt/cubitus/licenses/`;
- the unmounted `/opt/cubitus/config/` directory;
- external configuration and secret mounts.

Tomcat receives writes only where demonstrated necessary:

- `work/`;
- `temp/`;
- `logs/`, if Tomcat requires internal write access.

The WAR is expanded in the Maven builder stage using JDK tooling, then copied into the runtime stage as an already-exploded application. Tomcat performs no runtime WAR unpacking. The deployed application and its containing `webapps/` directory are owned by root and readable/executable, but not writable, by UID 10001.

The source WAR is not needed after expansion and is omitted from the runtime image. If a later provenance requirement retains it, it must live outside every runtime-writable directory and remain non-writable by UID 10001.

Application and normal Tomcat operational logs must be visible on container stdout/stderr through `docker compose logs`. Persistent in-container log files are not an operational dependency.

## Docker Build Context

The `.dockerignore` excludes at least:

```text
.git/
.vscode/
**/target/
workbench/
assemblies/
demo/
.env
.env.*
**/datasources.xml
secrets/
.secrets/
local-config/
```

Any project-local directory later designated for operator secrets or local configuration must also be excluded. Ignoring `datasources.xml` does not guarantee that credentials under arbitrary filenames are excluded; operational secrets and configuration should reside outside the repository and Docker build context.

## Docker Compose

The committed Compose service:

- builds the Dockerfile;
- publishes `127.0.0.1:8080:8080` by default;
- starts successfully without a datasource mount;
- does not define a database container;
- does not require a dummy or empty datasource file;
- permits optional read-only configuration or secret mounts.

No `curl`, `wget`, or other HTTP client is installed solely for a Docker health check. Acceptance probes `/health` from the host. A native container health check may be designed in a later milestone if it does not unnecessarily expand the image.

Because this milestone has no authentication, authorization, or TLS, a configured XMLA service must not be exposed to an untrusted network without later reverse-proxy and security hardening.

## Logging and Error Handling

During servlet initialization, the guarded servlet emits exactly one concise application-level message describing its mode:

- configured mode: an informational message that may include the nonsecret normalized datasource path;
- degraded mode: a warning that configuration is missing or unreadable, without a stack trace.

It never logs datasource XML contents or credentials. Repeated degraded `/xmla` requests do not generate warning or stack-trace floods.

Configured-mode failures propagate normally. The guard does not catch and reclassify malformed XML, Mondrian initialization errors, or later engine errors as missing configuration.

Inherited `MondrianXmlaServlet.destroy()` behavior is preserved. A configured server shuts down its `MondrianServer`; degraded mode has no server to close.

## Verification Strategy

### Server-Module Tests

Tests cover:

- system-property, environment-variable, and default-path precedence;
- blank-value fallback;
- missing, directory, non-regular, and unreadable paths;
- normalized absolute path-to-URI conversion;
- full `ServletConfig` delegation and the single overridden parameter;
- both inert `ConnectionFactory` methods and their lack of external work;
- degraded initialization without inherited factory creation;
- configured state only after successful inherited initialization;
- normal propagation of configured initialization failure;
- exact unconfigured 503 response without `XmlaHandler` construction;
- direct configured `doPost` delegation;
- independent exact health response.

Test seams may abstract environment access and filesystem predicates so precedence and unreadable-file cases remain deterministic across operating systems and privileged CI users.

No server-module test requires FoodMart, JDBC, a database, or a catalog.

### WAR Inspection

After `mvn -pl server -am clean package`, automated inspection proves:

- the Mondrian engine and runtime dependencies are present;
- Servlet/JSP API JARs are absent;
- the complete CUP JAR is absent;
- JavaCC artifacts and classes are absent;
- exactly the four approved CUP runtime classes are present;
- all CUP generator, tool, and example classes are absent;
- bytecode dependency closure requires no additional CUP runtime class;
- Cubitus and CUP notices are present;
- source and generated-source files are absent from runtime artifacts.

### Clean Image and Compose Acceptance

Acceptance uses a genuinely clean build equivalent to:

```text
docker build --pull --no-cache ...
```

It then verifies:

1. the container process runs as UID 10001, not UID 0;
2. Java reports version 17;
3. Tomcat reports version 10.1.59;
4. Tomcat starts and serves the build-time-expanded `webapps/ROOT/` application;
5. health initializes before guarded XMLA;
6. `GET /health` returns HTTP 200, the declared content type, and exact body `OK`;
7. unconfigured `POST /xmla` returns HTTP 503, the declared content type, and the fixed nonsecret message;
8. logs contain one degraded initialization warning without request-time warning or stack-trace flooding;
9. operational logs are visible through `docker compose logs`;
10. Maven, JavaCC, CUP generators, source trees, Workbench, assemblies, demos, Pentaho Server, and client artifacts are absent;
11. exactly the approved CUP runtime subset and required license notices are present;
12. the runtime image contains the expanded application and no retained WAR artifact;
13. `webapps/`, `webapps/ROOT/`, `WEB-INF/classes/`, and `WEB-INF/lib/` are non-writable by UID 10001;
14. `work/`, `temp/`, and `logs/` when required remain functional and writable by UID 10001;
15. immutable and writable paths otherwise match the filesystem policy;
16. default configuration paths and optional mounts behave correctly.

Compose secret permissions are tested using an ephemeral host file outside the repository and a temporary Compose override. From the running container under UID 10001, the file must be readable and not writable. The probe is not named or used as `datasources.xml` and is not passed to the servlet.

Static scans cover active Maven configuration, Docker files, Compose files, and executable commands and must find no use of:

- `repo.orl.eng.hitachivantara.com`;
- Pentaho/Hitachi Maven repositories or Docker registries;
- `settings-cubitus-bootstrap.xml`;
- `repository-cubitus-bootstrap`.

Design and verification documentation may name these strings only to state or test the prohibition; such negative assertions are not active repository or registry configuration.

## Acceptance Boundary

The milestone is complete when a clean, public-only Docker build succeeds; the non-root Tomcat/Cubitus container deploys without datasource configuration; `/health` returns 200; `/xmla` is mapped and returns the controlled degraded 503; Compose starts the service; runtime contents and permissions pass inspection; and required license/provenance notices are present.

A JDBC driver, real datasource, catalog, database, configured XMLA success response, FoodMart setup, and MDX integration test remain explicit follow-up work.

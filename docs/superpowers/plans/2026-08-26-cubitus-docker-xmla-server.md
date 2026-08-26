# Cubitus Docker XMLA Server Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a minimal non-root Tomcat 10.1 container that serves Cubitus XMLA at `/xmla`, reports application liveness at `/health`, and starts in a controlled degraded mode without datasource configuration.

**Architecture:** Add one `server` WAR module beside the existing `mondrian` engine. A guarded subclass prevents Mondrian server creation when the resolved datasource file is unavailable, while a separate health servlet remains independent. A multi-stage Docker build expands the finished WAR at image-build time and installs an immutable `webapps/ROOT/` application into an official Tomcat JRE 17 image.

**Tech Stack:** Java 17, Jakarta Servlet 6, Maven 3.9.16, Maven WAR Plugin 3.5.1, Maven Dependency Plugin 3.11.0, JUnit 4.13.2, Mockito 5.10.0, Tomcat 10.1.59, Docker, and Docker Compose.

**Spec:** `docs/superpowers/specs/2026-08-26-cubitus-docker-xmla-server-design.md`

## Global Constraints

- Preserve the existing `pentaho:mondrian:11.1.0.0-SNAPSHOT` engine coordinates and all existing Mondrian Java packages.
- Keep the Maven reactor limited to `mondrian` and `server`; never add Workbench or assemblies.
- Do not modify `mondrian.xmla.impl.MondrianXmlaServlet` or other engine Java sources.
- Build with Java 17 and `mvn -pl server -am clean package` using ordinary Maven defaults and Maven Central only.
- Run every host-side Maven invocation with `MAVEN_ARGS` unset, `MAVEN_OPTS=-Duser.home=/tmp/cubitus-docker-maven-home`, and `-Dmaven.repo.local=/tmp/cubitus-docker-m2`; never inherit or inspect the user's Maven settings/cache.
- Keep the Dockerfile builder command exactly `mvn -pl server -am clean package`; the clean official builder image is isolated independently and must not receive host Maven settings or caches.
- Do not use `~/.m2/settings-cubitus-bootstrap.xml`, `~/.m2/repository-cubitus-bootstrap`, Pentaho/Hitachi repositories, or Pentaho/Hitachi Docker registries.
- Do not read, modify, rename, or delete `~/.m2/settings.xml`, `~/.m2/settings-cubitus-bootstrap.xml`, or `~/.m2/repository-cubitus-bootstrap` during implementation or verification.
- Use exact builder image `maven:3.9.16-eclipse-temurin-17-noble` and runtime image `tomcat:10.1.59-jre17-temurin-noble`; re-verify Docker Official Images before deliberately changing either exact tag.
- Deploy an exploded application at `$CATALINA_HOME/webapps/ROOT/`; do not retain the WAR in the runtime image.
- Run as numeric UID/GID `10001:10001` with immutable Tomcat application, binary, library, configuration, and license trees.
- Allow runtime writes only to Tomcat `work/`, `temp/`, and `logs/` when required.
- Resolve datasource paths in this order: JVM property `cubitus.datasources`, environment variable `CUBITUS_DATASOURCES`, default `/opt/cubitus/config/datasources.xml`.
- Missing, blank, nonexistent, non-regular, or unreadable datasource paths produce successful degraded initialization, `/health` 200, and `POST /xmla` 503.
- Readable datasource configuration delegates to normal Mondrian initialization; do not mask malformed XML or genuine Mondrian failures as degraded mode.
- Package exactly `java_cup.runtime.Scanner`, `Symbol`, `lr_parser`, and `virtual_parse_stack`; exclude the full CUP JAR, generator classes, examples, JavaCC, and container-provided Servlet/JSP APIs.
- Preserve Cubitus, CUP, Tomcat, and Temurin license/provenance notices.
- Keep datasource/catalog files external and read-only; keep credential-bearing `datasources.xml` outside Git and the Docker build context.
- Do not add JDBC drivers, a database, FoodMart, configured XMLA success tests, MDX integration tests, a client, authentication, TLS, or a Docker-native health check.
- Every new Java file must use the repository's current Business Source License header and must not copy or alter existing Mondrian packages.
- Preserve the user-owned untracked `.vscode/` directory.

## File Structure

| Path | Responsibility |
| --- | --- |
| `pom.xml` | Add `server` to the reactor and pin server-specific Maven/JUnit versions. |
| `server/pom.xml` | Define WAR dependencies, provided APIs, CUP extraction, tests, and WAR resources. |
| `server/src/main/java/org/cubitus/server/DatasourceConfigResolver.java` | Resolve the approved datasource path contract and availability state. |
| `server/src/main/java/org/cubitus/server/ResolvedServletConfig.java` | Delegate `ServletConfig` while overriding only `DataSourcesConfig`. |
| `server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java` | Establish configured/degraded state and guard XMLA POST handling. |
| `server/src/main/java/org/cubitus/server/HealthServlet.java` | Return the fixed liveness response. |
| `server/src/main/resources/log4j2.xml` | Send Cubitus application logs to container stdout without enabling debug logging. |
| `server/src/main/webapp/WEB-INF/web.xml` | Servlet 6 mappings and health-before-XMLA startup order. |
| `server/src/main/webapp/META-INF/licenses/CUP-10k-LICENSE.txt` | Preserve the complete CUP 0.10k notice verbatim. |
| `server/src/test/java/org/cubitus/server/*Test.java` | Unit-test resolution, adapter, lifecycle guard, and health behavior. |
| `server/src/test/scripts/verify-war.sh` | Prove positive runtime dependency representation, CUP closure, health independence, exclusions, and notices. |
| `server/src/test/scripts/verify-container.sh` | Exercise clean image, Compose, endpoints, PID/signals, logs, permissions, and secret mounts. |
| `.dockerignore` | Exclude unrelated modules, outputs, IDE files, and local secrets/configuration. |
| `Dockerfile` | Build the reactor, expand the WAR, and assemble the immutable non-root runtime. |
| `compose.yaml` | Start the localhost-only service without a datasource or database. |
| `docs/docker-xmla-server.md` | Document configuration, secrets, security boundary, and milestone limitations. |
| `README.md` | Link the standalone engine and Docker server workflows. |

---

### Task 0: Establish an Isolated Central-Only Host Maven Environment

**Files:**
- Inspect if present: `.mvn/maven.config`
- Inspect if present: `.mvn/jvm.config`
- Create outside the repository: `/tmp/cubitus-docker-maven-home/`
- Create outside the repository: `/tmp/cubitus-docker-m2/`

**Interfaces:**
- Consumes: Host `mvn`, repository-local Maven configuration when present, and the public Maven Central repository.
- Produces: A disposable Maven user home, disposable local repository, effective-settings evidence, and the mandatory invocation prefix used by every host Maven command in Tasks 0–9.

- [ ] **Step 1: Inspect repository-local Maven configuration without accessing user Maven files**

Run from the repository root:

```bash
for config in .mvn/maven.config .mvn/jvm.config; do
  if test -e "$config"; then
    test -f "$config"
    sed -n '1,240p' "$config"
    if rg -ni 'repo\.orl\.eng\.hitachivantara\.com|pentaho|hitachi|settings-cubitus-bootstrap\.xml|repository-cubitus-bootstrap|maven\.repo\.local|user\.home|(^|[[:space:]])(-s|--settings)(=|[[:space:]]|$)' "$config"; then
      echo "Prohibited Maven configuration in $config" >&2
      exit 1
    fi
  fi
done
```

Expected in the current repository: neither file exists. If either is added before execution, inspect it and stop if it can override settings, user home, local-repository isolation, or Central-only repository selection. Do not inspect any file under `~/.m2`.

- [ ] **Step 2: Initialize the disposable Maven paths exactly**

Run only against these explicit temporary paths:

```bash
rm -rf /tmp/cubitus-docker-maven-home /tmp/cubitus-docker-m2
mkdir -p /tmp/cubitus-docker-maven-home
test ! -e /tmp/cubitus-docker-maven-home/.m2/settings.xml
mkdir -p /tmp/cubitus-docker-maven-home/evidence
```

Do not create, pass with `-s`, read, modify, rename, or delete any user or bootstrap Maven settings/repository path.

- [ ] **Step 3: Generate isolated effective-settings and download-host evidence**

Run the first Maven invocation with the mandatory isolated environment and preserve its empty-cache download transcript:

```bash
set -o pipefail
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  --batch-mode help:effective-settings \
  -Doutput=/tmp/cubitus-docker-maven-home/evidence/effective-settings.xml \
  2>&1 | tee /tmp/cubitus-docker-maven-home/evidence/effective-settings.log
```

Do not pass `-s`. The disposable user home has no user settings file, and the disposable repository is empty before this command.

- [ ] **Step 4: Prove the isolated settings and first downloads are Central-only**

Run:

```bash
evidence=/tmp/cubitus-docker-maven-home/evidence
test ! -e /tmp/cubitus-docker-maven-home/.m2/settings.xml
test -s "$evidence/effective-settings.xml"
test -s "$evidence/effective-settings.log"

if rg -ni 'repo\.orl\.eng\.hitachivantara\.com|pentaho.*(repository|registry)|hitachi.*(repository|registry)|settings-cubitus-bootstrap\.xml|repository-cubitus-bootstrap' \
  "$evidence/effective-settings.xml" "$evidence/effective-settings.log"; then
  echo "Prohibited Maven infrastructure detected" >&2
  exit 1
fi

if rg -n 'Downloading from|Downloaded from' "$evidence/effective-settings.log" \
  | rg -v ' from central: https://repo\.maven\.apache\.org/maven2/'; then
  echo "Non-Central Maven download detected" >&2
  exit 1
fi

rg -q 'Downloading from central: https://repo\.maven\.apache\.org/maven2/' \
  "$evidence/effective-settings.log"
```

Expected: PASS, with at least one download from Maven Central and no other remote artifact host.

- [ ] **Step 5: Preserve the host Maven invocation contract for all later tasks**

Every host Maven command below repeats this prefix rather than relying on a shell alias or inherited function:

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am validate
```

The temporary Maven home, repository, and evidence remain outside Git. Task 0 creates no commit. The Dockerfile does not use this prefix: its exact builder command remains `mvn -pl server -am clean package` inside the clean official Maven image.

---

### Task 1: Add the Minimal Server WAR Module and Runtime Dependency Boundary

**Files:**
- Modify: `pom.xml`
- Create: `server/pom.xml`
- Create: `server/src/main/webapp/WEB-INF/web.xml`
- Create: `server/src/main/webapp/META-INF/licenses/CUP-10k-LICENSE.txt`

**Interfaces:**
- Consumes: Existing reactor parent `pentaho:pentaho-mondrian-parent-pom:11.1.0.0-SNAPSHOT` and engine artifact `pentaho:mondrian:11.1.0.0-SNAPSHOT`.
- Produces: Maven module directory `server`, artifact `pentaho:cubitus-xmla-server:11.1.0.0-SNAPSHOT`, and a WAR containing only the four CUP runtime classes under `WEB-INF/classes/java_cup/runtime/`.

- [ ] **Step 1: Record the missing-module failure**

Run:

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am validate
```

Expected: FAIL because the reactor has no project named `server`.

- [ ] **Step 2: Add exact server build versions and the module**

Add these root properties without changing existing engine versions:

```xml
<maven-war-plugin.version>3.5.1</maven-war-plugin.version>
<maven-dependency-plugin.version>3.11.0</maven-dependency-plugin.version>
<junit4.version>4.13.2</junit4.version>
```

Change the module list to exactly:

```xml
<modules>
  <module>mondrian</module>
  <module>server</module>
</modules>
```

- [ ] **Step 3: Create the server POM**

Create `server/pom.xml` with packaging `war`, artifact ID `cubitus-xmla-server`, and these dependency rules:

```xml
<dependency>
  <groupId>pentaho</groupId>
  <artifactId>mondrian</artifactId>
  <version>${project.version}</version>
  <exclusions>
    <exclusion>
      <groupId>edu.princeton.cup</groupId>
      <artifactId>java-cup</artifactId>
    </exclusion>
    <exclusion>
      <groupId>net.java.dev.javacc</groupId>
      <artifactId>javacc</artifactId>
    </exclusion>
    <exclusion>
      <groupId>jakarta.servlet</groupId>
      <artifactId>jakarta.servlet-api</artifactId>
    </exclusion>
    <exclusion>
      <groupId>jakarta.servlet.jsp</groupId>
      <artifactId>jakarta.servlet.jsp-api</artifactId>
    </exclusion>
  </exclusions>
</dependency>
<dependency>
  <groupId>jakarta.servlet</groupId>
  <artifactId>jakarta.servlet-api</artifactId>
  <version>${jakarta.servlet.version}</version>
  <scope>provided</scope>
</dependency>
<dependency>
  <groupId>jakarta.servlet.jsp</groupId>
  <artifactId>jakarta.servlet.jsp-api</artifactId>
  <version>${jakarta.servlet.jsp.version}</version>
  <scope>provided</scope>
</dependency>
<dependency>
  <groupId>junit</groupId>
  <artifactId>junit</artifactId>
  <version>${junit4.version}</version>
  <scope>test</scope>
</dependency>
<dependency>
  <groupId>org.mockito</groupId>
  <artifactId>mockito-core</artifactId>
  <version>${mockito.version}</version>
  <scope>test</scope>
</dependency>
```

Configure one `maven-dependency-plugin` execution at `process-classes` to resolve `edu.princeton.cup:java-cup:10k` as a build input and unpack only:

```xml
<includes>java_cup/runtime/Scanner.class,java_cup/runtime/Symbol.class,java_cup/runtime/lr_parser.class,java_cup/runtime/virtual_parse_stack.class</includes>
<outputDirectory>${project.build.outputDirectory}</outputDirectory>
```

Add a second `maven-dependency-plugin` execution using the `list` goal at `prepare-package`, with `includeScope=runtime`, `outputAbsoluteArtifactFilename=true`, and output file `${project.build.directory}/runtime-dependencies.txt`. This target-only evidence file is not a WAR resource; Task 6 compares its Maven-derived compile/runtime artifact set with `WEB-INF/lib`.

Configure `maven-war-plugin` 3.5.1 with `failOnMissingWebXml=true` and a web resource that copies root `LICENSE.TXT` to `META-INF/licenses/LICENSE.TXT`. Do not declare repositories or plugin repositories.

Also declare `maven-compiler-plugin` `${maven-compiler-plugin.version}` and `maven-surefire-plugin` `${maven-surefire-plugin.version}` in the server build so Java 17 compilation and the selected JUnit tests do not fall back to Maven Super POM plugin versions.

- [ ] **Step 4: Add a valid minimal Servlet 6 descriptor**

Create a descriptor with no servlet declarations yet:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<web-app xmlns="https://jakarta.ee/xml/ns/jakartaee"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    xsi:schemaLocation="https://jakarta.ee/xml/ns/jakartaee https://jakarta.ee/xml/ns/jakartaee/web-app_6_0.xsd"
    version="6.0">
  <display-name>Cubitus XMLA Server</display-name>
</web-app>
```

- [ ] **Step 5: Preserve the CUP notice verbatim**

Copy the complete unmodified “CUP Parser Generator Copyright Notice, License, and Disclaimer” from the authoritative CUP 0.10k distribution page at `https://www.cs.princeton.edu/~appel/modern/java/CUP/#LICENSE` into `CUP-10k-LICENSE.txt`. Include its copyright, permission conditions, warranty disclaimer, and statement that the license covers the runtime linked with generated parsers. Do not paraphrase legal text.

- [ ] **Step 6: Build the new reactor and inspect the first WAR**

Run:

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am clean package
jar tf server/target/cubitus-xmla-server-11.1.0.0-SNAPSHOT.war | sort
```

Expected: BUILD SUCCESS; the WAR exists; its listing contains the four approved CUP runtime classes and both license files; it contains no `java-cup-10k.jar`, JavaCC JAR, Servlet API JAR, or JSP API JAR.

- [ ] **Step 7: Commit the module boundary**

```bash
git add pom.xml server/pom.xml server/src/main/webapp/WEB-INF/web.xml server/src/main/webapp/META-INF/licenses/CUP-10k-LICENSE.txt
git commit -m "build: add minimal XMLA server WAR"
```

---

### Task 2: Implement Datasource Configuration Resolution

**Files:**
- Create: `server/src/main/java/org/cubitus/server/DatasourceConfigResolver.java`
- Create: `server/src/test/java/org/cubitus/server/DatasourceConfigResolverTest.java`

**Interfaces:**
- Consumes: JVM property supplier, environment-variable supplier, default `Path`, and readable-regular-file predicate.
- Produces: `DatasourceConfigResolver.Resolution resolve()`, with `Path path()`, `Source source()`, `boolean available()`, and `String uri()`.

- [ ] **Step 1: Write resolver tests first**

Create tests that use injected suppliers and predicates rather than mutating process-wide environment state:

```java
@Test
public void systemPropertyWinsOverEnvironment() {
    Path propertyPath = Paths.get("/property/datasources.xml");
    DatasourceConfigResolver resolver = resolver(
        " /property/datasources.xml ",
        "/environment/datasources.xml",
        path -> true);

    DatasourceConfigResolver.Resolution result = resolver.resolve();

    assertEquals(propertyPath, result.path());
    assertEquals(DatasourceConfigResolver.Source.SYSTEM_PROPERTY, result.source());
    assertTrue(result.available());
}

@Test
public void blankPropertyFallsBackToEnvironment() {
    DatasourceConfigResolver.Resolution result = resolver(
        "  ", "/environment/datasources.xml", path -> true).resolve();

    assertEquals(Paths.get("/environment/datasources.xml"), result.path());
    assertEquals(DatasourceConfigResolver.Source.ENVIRONMENT, result.source());
}

@Test
public void blankOverridesFallBackToDefault() {
    DatasourceConfigResolver.Resolution result = resolver(
        null, "\t", path -> true).resolve();

    assertEquals(Paths.get("/opt/cubitus/config/datasources.xml"), result.path());
    assertEquals(DatasourceConfigResolver.Source.DEFAULT, result.source());
}

@Test
public void inaccessibleSelectionIsUnavailable() {
    DatasourceConfigResolver.Resolution result = resolver(
        "/missing/datasources.xml", null, path -> false).resolve();

    assertFalse(result.available());
}

@Test
public void availablePathProducesNormalizedFileUri() {
    Path relative = Paths.get("config", "..", "config", "datasources.xml");
    DatasourceConfigResolver.Resolution result = new DatasourceConfigResolver(
        () -> relative.toString(), () -> null,
        Paths.get("/opt/cubitus/config/datasources.xml"), path -> true).resolve();

    assertEquals(relative.toAbsolutePath().normalize().toUri().toString(), result.uri());
}
```

Add production-predicate tests using a temporary regular file, a temporary directory, and a missing path. Add an injected-false-predicate case to represent unreadability deterministically when tests run as root.

- [ ] **Step 2: Run the focused tests and verify failure**

Run:

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am -Dtest=DatasourceConfigResolverTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Expected: FAIL because `DatasourceConfigResolver` does not exist.

- [ ] **Step 3: Implement the resolver**

Use these exact constants and record shape:

```java
final class DatasourceConfigResolver {
    static final String SYSTEM_PROPERTY = "cubitus.datasources";
    static final String ENVIRONMENT_VARIABLE = "CUBITUS_DATASOURCES";
    static final Path DEFAULT_PATH =
        Paths.get("/opt/cubitus/config/datasources.xml");

    enum Source {
        SYSTEM_PROPERTY,
        ENVIRONMENT,
        DEFAULT
    }

    record Resolution(Path path, Source source, boolean available) {
        String uri() {
            if (!available) {
                throw new IllegalStateException(
                    "Datasource configuration is unavailable");
            }
            return path.toAbsolutePath().normalize().toUri().toString();
        }
    }
}
```

Provide `static DatasourceConfigResolver runtime()` using `System.getProperty`, `System.getenv`, and `Files.isRegularFile(path) && Files.isReadable(path)`. The injected constructor accepts `Supplier<String>`, `Supplier<String>`, `Path`, and `Predicate<Path>`. Trim candidates, treat blank as unset, select once by precedence, and apply the predicate exactly once to the selected path.

- [ ] **Step 4: Run resolver tests**

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am -Dtest=DatasourceConfigResolverTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Expected: PASS for precedence, blank fallback, file classification, deterministic unreadability, and URI conversion.

- [ ] **Step 5: Commit the resolver**

```bash
git add server/src/main/java/org/cubitus/server/DatasourceConfigResolver.java server/src/test/java/org/cubitus/server/DatasourceConfigResolverTest.java
git commit -m "feat: resolve external XMLA datasource configuration"
```

---

### Task 3: Add the ServletConfig Adapter

**Files:**
- Create: `server/src/main/java/org/cubitus/server/ResolvedServletConfig.java`
- Create: `server/src/test/java/org/cubitus/server/ResolvedServletConfigTest.java`

**Interfaces:**
- Consumes: Original `ServletConfig` and resolved datasource URI string.
- Produces: `ResolvedServletConfig(ServletConfig delegate, String dataSourcesUri)` implementing every `ServletConfig` method and overriding only `XmlaServlet.PARAM_DATASOURCES_CONFIG`.

- [ ] **Step 1: Write adapter tests**

Use a mock delegate with servlet name `xmla`, a mock `ServletContext`, an existing `Callbacks` value, an obsolete original `DataSourcesConfig` value, and an enumeration containing both names. Assert:

```java
ResolvedServletConfig resolved =
    new ResolvedServletConfig(delegate, "file:///opt/cubitus/config/datasources.xml");

assertEquals("xmla", resolved.getServletName());
assertSame(context, resolved.getServletContext());
assertEquals("callback.Class", resolved.getInitParameter("Callbacks"));
assertEquals(
    "file:///opt/cubitus/config/datasources.xml",
    resolved.getInitParameter(XmlaServlet.PARAM_DATASOURCES_CONFIG));
assertEquals(
    Set.of("Callbacks", XmlaServlet.PARAM_DATASOURCES_CONFIG),
    Collections.list(resolved.getInitParameterNames()).stream()
        .collect(Collectors.toSet()));
```

Add a second test where the delegate enumeration omits `DataSourcesConfig`; the adapter must add it exactly once.

- [ ] **Step 2: Verify the tests fail**

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am -Dtest=ResolvedServletConfigTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Expected: FAIL because the adapter does not exist.

- [ ] **Step 3: Implement complete delegation**

Implement:

```java
final class ResolvedServletConfig implements ServletConfig {
    private final ServletConfig delegate;
    private final String dataSourcesUri;

    ResolvedServletConfig(ServletConfig delegate, String dataSourcesUri) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.dataSourcesUri =
            Objects.requireNonNull(dataSourcesUri, "dataSourcesUri");
    }

    public String getServletName() {
        return delegate.getServletName();
    }

    public ServletContext getServletContext() {
        return delegate.getServletContext();
    }

    public String getInitParameter(String name) {
        return XmlaServlet.PARAM_DATASOURCES_CONFIG.equals(name)
            ? dataSourcesUri
            : delegate.getInitParameter(name);
    }

    public Enumeration<String> getInitParameterNames() {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        delegate.getInitParameterNames().asIterator().forEachRemaining(names::add);
        names.add(XmlaServlet.PARAM_DATASOURCES_CONFIG);
        return Collections.enumeration(names);
    }
}
```

- [ ] **Step 4: Run adapter and resolver tests**

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am -Dtest=DatasourceConfigResolverTest,ResolvedServletConfigTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Expected: PASS.

- [ ] **Step 5: Commit the adapter**

```bash
git add server/src/main/java/org/cubitus/server/ResolvedServletConfig.java server/src/test/java/org/cubitus/server/ResolvedServletConfigTest.java
git commit -m "feat: adapt resolved XMLA servlet configuration"
```

---

### Task 4: Implement the Guarded Mondrian XMLA Servlet

**Files:**
- Create: `server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java`
- Create: `server/src/test/java/org/cubitus/server/GuardedMondrianXmlaServletTest.java`
- Create: `server/src/main/resources/log4j2.xml`

**Interfaces:**
- Consumes: `DatasourceConfigResolver`, `ResolvedServletConfig`, and existing `MondrianXmlaServlet` protected extension points.
- Produces: `GuardedMondrianXmlaServlet`, fixed message constant `UNAVAILABLE_MESSAGE`, and protected test seams `createConfiguredConnectionFactory(ServletConfig)` and `doConfiguredPost(HttpServletRequest, HttpServletResponse)`.

- [ ] **Step 1: Write degraded initialization tests**

Create a test subclass that exposes `createConnectionFactory`, overrides `createConfiguredConnectionFactory` to count calls, and exposes `doPost`. For an unavailable resolution, assert:

```java
XmlaHandler.ConnectionFactory factory = servlet.initialize(servletConfig);

assertFalse(servlet.isConfigured());
assertEquals(0, servlet.configuredFactoryCalls());
assertNull(factory.getPreConfiguredDiscoverDatasourcesResponse());
try {
    factory.getConnection(null, null, null, new Properties());
    fail("Expected SQLException");
} catch (SQLException error) {
    assertEquals(
        "Cubitus datasource configuration is unavailable.",
        error.getMessage());
}
```

Mock a response backed by `StringWriter`, invoke unconfigured POST, and assert status 503, content type `text/plain; charset=UTF-8`, the exact fixed message, zero configured-delegate calls, and `xmlaHandler == null` through a package-private test accessor on the subclass.

- [ ] **Step 2: Write configured and failure-propagation tests**

For an available resolution, make the configured-factory seam return a mock factory and capture its `ServletConfig`. Assert configured state becomes true only after return, `DataSourcesConfig` is the normalized URI, unrelated parameters survive, and POST invokes the configured-delegate seam exactly once.

Then make the configured-factory seam throw a specific `ServletException` and assert:

```java
try {
    servlet.initialize(servletConfig);
    fail("Expected ServletException");
} catch (ServletException actual) {
    assertSame(expectedFailure, actual);
    assertFalse(servlet.isConfigured());
}
```

- [ ] **Step 3: Run the tests and verify failure**

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am -Dtest=GuardedMondrianXmlaServletTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Expected: FAIL because the guarded servlet does not exist.

- [ ] **Step 4: Implement guarded initialization and POST handling**

Use a public no-argument constructor calling `this(DatasourceConfigResolver.runtime())` for Tomcat and a package-private resolver constructor for tests. Define a class-owned logger so the `org.cubitus.server` Log4j configuration applies, plus a package-private state accessor used only by tests:

```java
private static final Logger LOGGER =
    LogManager.getLogger(GuardedMondrianXmlaServlet.class);

boolean isConfigured() {
    return configured;
}
```

Implement the factory skeleton exactly as follows:

```java
@Override
protected XmlaHandler.ConnectionFactory createConnectionFactory(
    ServletConfig servletConfig) throws ServletException {
    DatasourceConfigResolver.Resolution resolution = resolver.resolve();
    if (!resolution.available()) {
        LOGGER.warn(
            "Cubitus XMLA datasource configuration is missing or unreadable; XMLA endpoint is in degraded mode.");
        return UNAVAILABLE_CONNECTION_FACTORY;
    }

    XmlaHandler.ConnectionFactory factory =
        createConfiguredConnectionFactory(
            new ResolvedServletConfig(servletConfig, resolution.uri()));
    configured = true;
    LOGGER.info(
        "Cubitus XMLA datasource configuration initialized from {}.",
        resolution.path().toAbsolutePath().normalize());
    return factory;
}

protected XmlaHandler.ConnectionFactory createConfiguredConnectionFactory(
    ServletConfig servletConfig) throws ServletException {
    return super.createConnectionFactory(servletConfig);
}
```

Use a static inert factory implementing both methods. Its `getConnection` always throws the exact `SQLException` from the test; its discovery method returns `null`.

Implement POST without `sendError`, which could replace the fixed body:

```java
@Override
protected void doPost(
    HttpServletRequest request,
    HttpServletResponse response) throws ServletException, IOException {
    if (!configured) {
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setContentType("text/plain; charset=UTF-8");
        response.getWriter().write(UNAVAILABLE_MESSAGE);
        return;
    }
    doConfiguredPost(request, response);
}

protected void doConfiguredPost(
    HttpServletRequest request,
    HttpServletResponse response) throws ServletException, IOException {
    super.doPost(request, response);
}
```

Keep `configured` false by default and `volatile` for safe request-thread visibility after container initialization. Do not override `destroy`; inherited shutdown behavior must remain intact.

- [ ] **Step 5: Configure application logging to stdout**

Create a Log4j 2 configuration with a console appender, an `org.cubitus.server` logger at INFO, and root logger at WARN:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<Configuration status="WARN">
  <Appenders>
    <Console name="Console" target="SYSTEM_OUT">
      <PatternLayout pattern="%d{ISO8601} %-5p %c - %m%n"/>
    </Console>
  </Appenders>
  <Loggers>
    <Logger name="org.cubitus.server" level="info" additivity="false">
      <AppenderRef ref="Console"/>
    </Logger>
    <Root level="warn">
      <AppenderRef ref="Console"/>
    </Root>
  </Loggers>
</Configuration>
```

- [ ] **Step 6: Run all server tests**

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am test
```

Expected: PASS. The configured and degraded log messages are emitted only from factory initialization, never per request.

- [ ] **Step 7: Commit the guard**

```bash
git add server/src/main/java/org/cubitus/server/GuardedMondrianXmlaServlet.java server/src/test/java/org/cubitus/server/GuardedMondrianXmlaServletTest.java server/src/main/resources/log4j2.xml
git commit -m "feat: guard XMLA startup without datasource configuration"
```

---

### Task 5: Add Health and Servlet Deployment Metadata

**Files:**
- Create: `server/src/main/java/org/cubitus/server/HealthServlet.java`
- Create: `server/src/test/java/org/cubitus/server/HealthServletTest.java`
- Modify: `server/src/main/webapp/WEB-INF/web.xml`

**Interfaces:**
- Consumes: Jakarta `HttpServlet` and guarded servlet from Task 4.
- Produces: Exact `GET /health` liveness response and eager mappings `/health` then `/xmla`.

- [ ] **Step 1: Write the health servlet test**

Use a mocked response and `StringWriter`:

```java
HealthServlet servlet = new HealthServlet();
servlet.doGet(request, response);

verify(response).setStatus(HttpServletResponse.SC_OK);
verify(response).setContentType("text/plain; charset=UTF-8");
assertEquals("OK", body.toString());
```

Do not construct resolver, Mondrian, or JDBC mocks in the test. The no-argument construction and exact response test cover servlet behavior without coupling to its internal field layout. Task 6 adds a bytecode dependency check proving `HealthServlet` has no datasource, Mondrian, olap4j, or JDBC dependency.

- [ ] **Step 2: Verify the health test fails**

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am -Dtest=HealthServletTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Expected: FAIL because `HealthServlet` does not exist.

- [ ] **Step 3: Implement the fixed liveness response**

```java
public final class HealthServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;

    @Override
    protected void doGet(
        HttpServletRequest request,
        HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("text/plain; charset=UTF-8");
        response.getWriter().write("OK");
    }
}
```

- [ ] **Step 4: Replace the minimal descriptor with final mappings**

Keep the Servlet 6 header and add:

```xml
<servlet>
  <servlet-name>HealthServlet</servlet-name>
  <servlet-class>org.cubitus.server.HealthServlet</servlet-class>
  <load-on-startup>1</load-on-startup>
</servlet>
<servlet>
  <servlet-name>GuardedMondrianXmlaServlet</servlet-name>
  <servlet-class>org.cubitus.server.GuardedMondrianXmlaServlet</servlet-class>
  <load-on-startup>2</load-on-startup>
</servlet>
<servlet-mapping>
  <servlet-name>HealthServlet</servlet-name>
  <url-pattern>/health</url-pattern>
</servlet-mapping>
<servlet-mapping>
  <servlet-name>GuardedMondrianXmlaServlet</servlet-name>
  <url-pattern>/xmla</url-pattern>
</servlet-mapping>
```

Do not add `DataSourcesConfig`; the guarded servlet supplies it through the adapter only when configuration is available.

- [ ] **Step 5: Run tests and package the WAR**

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am clean package
```

Expected: BUILD SUCCESS; all server tests pass; the descriptor contains health load order 1, XMLA load order 2, `/health`, and `/xmla`.

- [ ] **Step 6: Commit the endpoints**

```bash
git add server/src/main/java/org/cubitus/server/HealthServlet.java server/src/test/java/org/cubitus/server/HealthServletTest.java server/src/main/webapp/WEB-INF/web.xml
git commit -m "feat: expose XMLA and health endpoints"
```

---

### Task 6: Prove the WAR Runtime Contents and CUP Closure

**Files:**
- Create: `server/src/test/scripts/verify-war.sh`

**Interfaces:**
- Consumes: `server/target/cubitus-xmla-server-11.1.0.0-SNAPSHOT.war`, Maven-generated `server/target/runtime-dependencies.txt`, JDK `jar` and `jdeps`, Bash, and standard Unix tools.
- Produces: A zero-exit artifact acceptance check proving positive runtime dependency representation, CUP closure, health independence, source/tool exclusions, and notice constraints.

- [ ] **Step 1: Write a verification script that initially exposes any packaging gap**

The script must use `set -euo pipefail`, `mktemp -d`, and a cleanup trap. Expand the WAR with JDK `jar`, then compare the complete CUP class set to this exact file:

```text
java_cup/runtime/Scanner.class
java_cup/runtime/Symbol.class
java_cup/runtime/lr_parser.class
java_cup/runtime/virtual_parse_stack.class
```

Use checks equivalent to:

```bash
test -f "$expanded/WEB-INF/classes/java_cup/runtime/Scanner.class"
test -f "$expanded/WEB-INF/classes/java_cup/runtime/Symbol.class"
test -f "$expanded/WEB-INF/classes/java_cup/runtime/lr_parser.class"
test -f "$expanded/WEB-INF/classes/java_cup/runtime/virtual_parse_stack.class"
test -z "$(find "$expanded/WEB-INF/lib" -type f \( -iname '*java-cup*' -o -iname '*javacc*' -o -iname '*servlet-api*' -o -iname '*jsp-api*' \) -print)"
test -z "$(find "$expanded" -type f \( -name '*.java' -o -name '*.cup' -o -name '*.jj' \) -print)"
test -f "$expanded/META-INF/licenses/LICENSE.TXT"
test -f "$expanded/META-INF/licenses/CUP-10k-LICENSE.txt"
```

Require the Maven-generated `server/target/runtime-dependencies.txt` from Task 1. Normalize the absolute artifact filename at the end of each compile/runtime dependency record to its JAR basename, sort uniquely, and compare it byte-for-byte with the sorted JAR basenames actually present under `WEB-INF/lib`. Also assert exactly one `mondrian-11.1.0.0-SNAPSHOT.jar` is present. A comparison failure must print the missing or unexpected dependency names.

Use checks equivalent to:

```bash
runtime_dependencies=server/target/runtime-dependencies.txt
test -s "$runtime_dependencies"

awk -F: '
  /^[[:space:]]*[[:alnum:]_.-]+:/ {
    path = $NF
    sub(/^[[:space:]]+/, "", path)
    if (path ~ /\.jar$/) {
      count = split(path, parts, "/")
      print parts[count]
    }
  }
' "$runtime_dependencies" | sort -u > "$tmp/expected-runtime-jars"

find "$expanded/WEB-INF/lib" -maxdepth 1 -type f -name '*.jar' \
  -printf '%f\n' | sort -u > "$tmp/actual-runtime-jars"

cmp "$tmp/expected-runtime-jars" "$tmp/actual-runtime-jars"
test "$(find "$expanded/WEB-INF/lib" -maxdepth 1 -type f \
  -name 'mondrian-11.1.0.0-SNAPSHOT.jar' | wc -l)" -eq 1
```

Inspect every packaged JAR and fail if it contains JavaCC tool packages such as `org/javacc/` or `javacc/`. The existing Mondrian classes whose names describe a JavaCC-generated parser are engine runtime output and are not JavaCC tool classes.

Collect the `java_cup.runtime.*` class dependencies from both the Mondrian JAR and the extracted CUP classes using:

```bash
jdeps --ignore-missing-deps --multi-release 17 -verbose:class \
  --class-path "$expanded/WEB-INF/classes:$expanded/WEB-INF/lib/*" \
  "$mondrian_jar" "$expanded/WEB-INF/classes"
```

Normalize nested-class suffixes if present, convert class names to class-file paths, sort uniquely, and compare the result to the exact four-line expected set. Fail if dependency analysis names any fifth CUP runtime class or if any expected class is absent.

Run a second focused `jdeps --ignore-missing-deps -verbose:class` inspection on `WEB-INF/classes/org/cubitus/server/HealthServlet.class`. The ignore flag permits the intentionally container-provided Jakarta Servlet API to remain outside the WAR. Fail if dependency output contains `mondrian.`, `org.olap4j.`, `java.sql.`, `javax.sql.`, or `org.cubitus.server.DatasourceConfigResolver`; Jakarta Servlet and Java base/I/O dependencies are allowed. This proves health independence without asserting an exact Java field layout.

- [ ] **Step 2: Run the script before adjusting overlooked packaging**

```bash
chmod +x server/src/test/scripts/verify-war.sh
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am clean package
server/src/test/scripts/verify-war.sh
```

Expected: PASS if Task 1's filters are complete; otherwise FAIL with the exact unexpected JAR, class, source, or notice path.

- [ ] **Step 3: Correct only proven artifact gaps**

If the script fails, change `server/pom.xml` filters/resources to satisfy the named failure. Do not add another CUP class unless `jdeps` proves the current built engine or one of the approved runtime classes references it; if that occurs, stop and reconcile the result with the approved spec before proceeding.

- [ ] **Step 4: Re-run clean packaging and artifact proof**

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am clean package
server/src/test/scripts/verify-war.sh
```

Expected: both commands PASS.

- [ ] **Step 5: Commit artifact verification**

```bash
git add server/pom.xml server/src/test/scripts/verify-war.sh
git commit -m "test: verify XMLA WAR runtime contents"
```

---

### Task 7: Build the Immutable Non-Root Tomcat Image

**Files:**
- Create: `.dockerignore`
- Create: `Dockerfile`

**Interfaces:**
- Consumes: The exact builder/runtime images, root and module build files, server WAR, and license files.
- Produces: Local image `cubitus-xmla-server:local` running as `10001:10001` with exploded `webapps/ROOT/` and no retained WAR.

- [ ] **Step 1: Record the missing-image-build failure**

```bash
docker build --pull --no-cache -t cubitus-xmla-server:local .
```

Expected: FAIL because `Dockerfile` does not exist.

- [ ] **Step 2: Create the hardened build context**

Create `.dockerignore` containing at least:

```text
.git/
.vscode/
.agents/
.codex/
**/target/
**/src/generated/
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

Do not add tracked datasource, catalog, environment, or secret examples containing credentials.

- [ ] **Step 3: Create the selective multi-stage Dockerfile**

Use this structure and exact tags:

```dockerfile
FROM maven:3.9.16-eclipse-temurin-17-noble AS builder

WORKDIR /workspace
COPY pom.xml LICENSE.TXT README.md ./
COPY mondrian/pom.xml mondrian/build.xml mondrian/build-standalone.xml mondrian/README.txt mondrian/
COPY mondrian/src/main/ mondrian/src/main/
COPY server/pom.xml server/
COPY server/src/main/ server/src/main/
COPY server/src/test/java/ server/src/test/java/

RUN mvn -pl server -am clean package
RUN mkdir -p /tmp/cubitus-root \
    && cd /tmp/cubitus-root \
    && jar -xf /workspace/server/target/cubitus-xmla-server-11.1.0.0-SNAPSHOT.war

FROM tomcat:10.1.59-jre17-temurin-noble

ARG CUBITUS_UID=10001
ARG CUBITUS_GID=10001

RUN rm -rf "$CATALINA_HOME/webapps" "$CATALINA_HOME/webapps.dist" \
    && mkdir -p "$CATALINA_HOME/webapps/ROOT" \
        "$CATALINA_HOME/work" "$CATALINA_HOME/temp" "$CATALINA_HOME/logs" \
        /opt/cubitus/config /opt/cubitus/licenses \
    && groupadd --gid "$CUBITUS_GID" cubitus \
    && useradd --uid "$CUBITUS_UID" --gid "$CUBITUS_GID" \
        --home-dir /nonexistent --no-create-home \
        --shell /usr/sbin/nologin cubitus

COPY --from=builder --chown=0:0 /tmp/cubitus-root/ "$CATALINA_HOME/webapps/ROOT/"
COPY --from=builder --chown=0:0 /workspace/LICENSE.TXT /opt/cubitus/licenses/LICENSE.TXT
COPY --from=builder --chown=0:0 /workspace/server/src/main/webapp/META-INF/licenses/CUP-10k-LICENSE.txt /opt/cubitus/licenses/CUP-10k-LICENSE.txt

RUN chown -R root:root "$CATALINA_HOME/bin" "$CATALINA_HOME/lib" \
        "$CATALINA_HOME/conf" "$CATALINA_HOME/webapps" \
        /opt/cubitus/config /opt/cubitus/licenses \
    && chmod -R go-w "$CATALINA_HOME/bin" "$CATALINA_HOME/lib" \
        "$CATALINA_HOME/conf" "$CATALINA_HOME/webapps" \
        /opt/cubitus/config /opt/cubitus/licenses \
    && find "$CATALINA_HOME/webapps" -type d -exec chmod 0555 {} + \
    && find "$CATALINA_HOME/webapps" -type f -exec chmod 0444 {} + \
    && chmod 0555 /opt/cubitus/config /opt/cubitus/licenses \
    && chown -R "$CUBITUS_UID:$CUBITUS_GID" \
        "$CATALINA_HOME/work" "$CATALINA_HOME/temp" "$CATALINA_HOME/logs" \
    && chmod 0750 "$CATALINA_HOME/work" "$CATALINA_HOME/temp" "$CATALINA_HOME/logs"

USER 10001:10001
EXPOSE 8080
CMD ["catalina.sh", "run"]
```

Do not add an entrypoint wrapper, daemonization, `curl`, `wget`, datasource file, catalog, JDBC driver, or retained WAR.

Statically capture and compare the stage boundary before building:

```bash
evidence=/tmp/cubitus-docker-maven-home/evidence
mkdir -p "$evidence"
printf '%s\n' \
  'FROM maven:3.9.16-eclipse-temurin-17-noble AS builder' \
  'FROM tomcat:10.1.59-jre17-temurin-noble' \
  'COPY --from=builder --chown=0:0 /tmp/cubitus-root/ "$CATALINA_HOME/webapps/ROOT/"' \
  'COPY --from=builder --chown=0:0 /workspace/LICENSE.TXT /opt/cubitus/licenses/LICENSE.TXT' \
  'COPY --from=builder --chown=0:0 /workspace/server/src/main/webapp/META-INF/licenses/CUP-10k-LICENSE.txt /opt/cubitus/licenses/CUP-10k-LICENSE.txt' \
  > "$evidence/expected-docker-boundary"

rg '^(FROM |COPY --from=builder)' Dockerfile \
  > "$evidence/actual-docker-boundary"
cmp "$evidence/expected-docker-boundary" \
  "$evidence/actual-docker-boundary"
! rg -n '^(COPY|ADD)[[:space:]]+\.[[:space:]]' Dockerfile
```

Also verify every required `.dockerignore` entry explicitly:

```bash
printf '%s\n' \
  '.git/' '.vscode/' '.agents/' '.codex/' '**/target/' \
  '**/src/generated/' 'workbench/' 'assemblies/' 'demo/' \
  '.env' '.env.*' '**/datasources.xml' 'secrets/' '.secrets/' \
  'local-config/' > "$evidence/required-dockerignore"

while IFS= read -r required_entry; do
  rg -Fxq "$required_entry" .dockerignore || {
    echo "Missing .dockerignore entry: $required_entry" >&2
    exit 1
  }
done < "$evidence/required-dockerignore"
```

These static checks prove the pinned stages, selective build boundary, and build-context policy; final-image history cannot prove discarded builder-stage contents.

- [ ] **Step 4: Build from scratch**

```bash
set -o pipefail
docker build --pull --no-cache --progress=plain \
  -t cubitus-xmla-server:local . \
  2>&1 | tee /tmp/cubitus-docker-maven-home/evidence/docker-build.log

build_log=/tmp/cubitus-docker-maven-home/evidence/docker-build.log
test -s "$build_log"
rg -Fq 'maven:3.9.16-eclipse-temurin-17-noble' "$build_log"
rg -Fq 'tomcat:10.1.59-jre17-temurin-noble' "$build_log"
rg -Fq 'mvn -pl server -am clean package' "$build_log"
if rg -n 'Downloading from|Downloaded from' "$build_log" \
  | rg -v ' from central: https://repo\.maven\.apache\.org/maven2/'; then
  echo 'Non-Central Maven download detected in Docker build' >&2
  exit 1
fi
```

Expected: PASS. The transcript names both exact pinned images, shows the builder executing the literal `mvn -pl server -am clean package`, and shows only Maven Central as a Maven download host. Preserve this transcript as the builder-stage evidence; do not expect `docker history` on the final image to reconstruct the discarded builder stage.

- [ ] **Step 5: Verify image identity, versions, contents, and permissions**

Run read-only checks:

```bash
docker run --rm --entrypoint sh cubitus-xmla-server:local -c '
  test "$(id -u)" = 10001
  test "$(id -g)" = 10001
  java -version
  catalina.sh version
  test -d "$CATALINA_HOME/webapps/ROOT/WEB-INF/classes"
  test -d "$CATALINA_HOME/webapps/ROOT/WEB-INF/lib"
  test -z "$(find "$CATALINA_HOME" -type f -name "*.war" -print)"
  test ! -w "$CATALINA_HOME/webapps"
  test ! -w "$CATALINA_HOME/webapps/ROOT"
  test ! -w "$CATALINA_HOME/webapps/ROOT/WEB-INF/classes"
  test ! -w "$CATALINA_HOME/webapps/ROOT/WEB-INF/lib"
  test ! -w "$CATALINA_HOME/bin"
  test ! -w "$CATALINA_HOME/lib"
  test ! -w "$CATALINA_HOME/conf"
  test ! -w /opt/cubitus/licenses
  test ! -w /opt/cubitus/config
  test -f "$CATALINA_HOME/LICENSE"
  test -f "$CATALINA_HOME/NOTICE"
  test -d /opt/java/openjdk/legal
  test -w "$CATALINA_HOME/work"
  test -w "$CATALINA_HOME/temp"
  test -w "$CATALINA_HOME/logs"
  ! command -v mvn
'
```

Expected: PASS; output reports Java 17 and Tomcat 10.1.59.

- [ ] **Step 6: Smoke-test the exploded application without configuration**

Start the image on a Docker-assigned ephemeral localhost port, discover the port, wait with a bounded retry loop, and perform byte-exact endpoint assertions:

```bash
set -euo pipefail
tmp=$(mktemp -d)
container_id=
cleanup() {
  if test -n "$container_id"; then
    docker rm -f "$container_id" >/dev/null 2>&1 || true
  fi
  rm -rf "$tmp"
}
trap cleanup EXIT

container_id=$(docker run -d -p 127.0.0.1::8080 \
  cubitus-xmla-server:local)
published=$(docker port "$container_id" 8080/tcp)
case "$published" in
  127.0.0.1:*) port=${published##*:} ;;
  *) echo "Unexpected published endpoint: $published" >&2; exit 1 ;;
esac

deadline=$((SECONDS + 60))
until curl --fail --silent --output /dev/null \
  "http://127.0.0.1:$port/health"; do
  if (( SECONDS >= deadline )); then
    docker logs "$container_id" > "$tmp/container.log" 2>&1 || true
    cat "$tmp/container.log" >&2
    exit 1
  fi
  sleep 1
done

printf '%s' 'OK' > "$tmp/expected-health-body"
health_status=$(curl --silent --show-error \
  --output "$tmp/health-body" --dump-header "$tmp/health-headers" \
  --write-out '%{http_code}' "http://127.0.0.1:$port/health")
test "$health_status" = 200
rg -qi '^content-type:[[:space:]]*text/plain;[[:space:]]*charset=UTF-8[[:space:]]*\r?$' \
  "$tmp/health-headers"
cmp "$tmp/expected-health-body" "$tmp/health-body"

printf '%s' \
  'Cubitus XMLA service is unavailable: datasource configuration is missing or unreadable.' \
  > "$tmp/expected-xmla-body"
xmla_status=$(curl --silent --show-error \
  --output "$tmp/xmla-body" --dump-header "$tmp/xmla-headers" \
  --write-out '%{http_code}' --request POST \
  "http://127.0.0.1:$port/xmla")
test "$xmla_status" = 503
rg -qi '^content-type:[[:space:]]*text/plain;[[:space:]]*charset=UTF-8[[:space:]]*\r?$' \
  "$tmp/xmla-headers"
cmp "$tmp/expected-xmla-body" "$tmp/xmla-body"

docker logs "$container_id" > "$tmp/container.log" 2>&1
test "$(rg -c 'XMLA endpoint is in degraded mode' \
  "$tmp/container.log")" -eq 1
```

Expected: exact health status, headers, and body; exact XMLA status, headers, and body; logs showing deployment from the exploded ROOT directory and exactly one degraded warning. The trap removes the container and every response/log temporary file.

- [ ] **Step 7: Commit the image**

```bash
git add .dockerignore Dockerfile
git commit -m "build: add non-root Tomcat XMLA image"
```

---

### Task 8: Add Compose and Full Container Acceptance

**Files:**
- Create: `compose.yaml`
- Create: `server/src/test/scripts/verify-container.sh`

**Interfaces:**
- Consumes: `Dockerfile`, image `cubitus-xmla-server:local`, host Docker/Compose/curl, and an ephemeral secret outside the repository.
- Produces: Localhost-only Compose service and one repeatable end-to-end acceptance command.

- [ ] **Step 1: Create the default Compose service**

Create:

```yaml
services:
  cubitus:
    image: cubitus-xmla-server:local
    build:
      context: .
      dockerfile: Dockerfile
    ports:
      - "127.0.0.1:8080:8080"
```

Do not add a healthcheck, database, datasource mount, dummy file, open network binding, or credential environment variable.

- [ ] **Step 2: Write the acceptance script**

The Bash script must:

1. use `set -euo pipefail`;
2. choose a unique Compose project name;
3. create its temporary directory with `mktemp -d` outside the repository;
4. trap cleanup that runs Compose down and removes the temporary directory;
5. preflight `127.0.0.1:8080` before Compose startup and fail with a clear message if a listener already owns it;
6. run `docker compose --progress plain build --pull --no-cache`, preserve its transcript under `/tmp/cubitus-docker-maven-home/evidence/`, and run `docker compose up -d`;
7. inspect the running container's published `8080/tcp` mapping and require exactly `127.0.0.1:8080`;
8. wait with short retries and a bounded timeout until host `GET /health` succeeds;
9. assert exact health status and a case-insensitive `text/plain` media type with `charset=UTF-8`, then compare the body byte-for-byte with a no-newline `OK` file using `cmp`;
10. copy the deployed `WEB-INF/web.xml` from the container and prove the Health servlet has load-on-startup 1, guarded XMLA has load-on-startup 2, and their mappings are `/health` and `/xmla`;
11. inspect `/proc/1/status` and `/proc/1/cmdline` from inside the container to prove PID 1 is UID 10001 and is the expected Java/Tomcat Bootstrap foreground process;
12. capture baseline Compose logs and counts for the single degraded warning, WARN/ERROR lines, exceptions, and stack frames;
13. send two empty POST requests to `/xmla`, asserting exact status 503, content-type/charset semantics, and byte-exact fixed body with `cmp` for each response;
14. capture Compose logs again and prove the degraded-warning, WARN/ERROR, exception, and stack-frame counts did not grow after those requests;
15. assert UID/GID, Java/Tomcat versions, exploded-app presence, no WAR, and non-writable `bin/`, `lib/`, `conf/`, `webapps/`, deployed application, configuration, and license locations;
16. create and remove a probe file in each of Tomcat `work/`, `temp/`, and `logs/` as UID 10001, proving actual runtime writes rather than checking permission bits alone;
17. assert only the four approved CUP runtime class files exist and Cubitus, CUP, Tomcat, and Temurin notices are present;
18. assert Maven, JavaCC tooling, CUP generators/examples, source, Workbench, assemblies, demos, Pentaho Server, and client artifacts are absent from `/usr/local/tomcat` and `/opt/cubitus`;
19. use `docker stop --time 20` on the service container, require that it exits before forced-kill status 137, and require `OOMKilled=false`; the secret phase in Step 3 starts/recreates it afterward.

Start the script with deterministic temporary state and cleanup:

```bash
set -euo pipefail
project="cubitus-acceptance-$$-$RANDOM"
tmp=$(mktemp -d)
override="$tmp/compose.secret.yaml"
cleanup() {
  compose_files=(-f compose.yaml)
  if test -f "$override"; then
    compose_files+=(-f "$override")
  fi
  docker compose -p "$project" "${compose_files[@]}" down \
    --volumes --remove-orphans >/dev/null 2>&1 || true
  rm -rf "$tmp"
}
trap cleanup EXIT
```

Use port-preflight, binding, and bounded startup checks equivalent to:

```bash
if (exec 3<>/dev/tcp/127.0.0.1/8080) 2>/dev/null; then
  exec 3>&- 3<&-
  echo 'Host port 127.0.0.1:8080 is already in use' >&2
  exit 1
fi

set -o pipefail
docker compose --progress plain -p "$project" build --pull --no-cache \
  2>&1 | tee /tmp/cubitus-docker-maven-home/evidence/compose-build.log
docker compose -p "$project" up -d
container_id=$(docker compose -p "$project" ps -q cubitus)
test -n "$container_id"

published=$(docker inspect --format \
  '{{(index (index .NetworkSettings.Ports "8080/tcp") 0).HostIp}}:{{(index (index .NetworkSettings.Ports "8080/tcp") 0).HostPort}}' \
  "$container_id")
test "$published" = '127.0.0.1:8080'

deadline=$((SECONDS + 60))
until curl --fail --silent --output /dev/null \
  http://127.0.0.1:8080/health; do
  if (( SECONDS >= deadline )); then
    docker compose -p "$project" logs --no-color > "$tmp/startup.log" \
      2>&1 || true
    cat "$tmp/startup.log" >&2
    exit 1
  fi
  sleep 1
done
```

After the bounded health wait, use host-side response checks equivalent to:

```bash
printf '%s' 'OK' > "$tmp/expected-health-body"
health_status=$(curl --silent --show-error --output "$tmp/health-body" \
  --dump-header "$tmp/health-headers" --write-out '%{http_code}' \
  http://127.0.0.1:8080/health)
test "$health_status" = 200
rg -qi '^content-type:[[:space:]]*text/plain;[[:space:]]*charset=UTF-8[[:space:]]*\r?$' \
  "$tmp/health-headers"
cmp "$tmp/expected-health-body" "$tmp/health-body"

printf '%s' \
  'Cubitus XMLA service is unavailable: datasource configuration is missing or unreadable.' \
  > "$tmp/expected-xmla-body"
```

Copy and inspect the deployed descriptor without changing the container:

```bash
docker cp "$container_id:/usr/local/tomcat/webapps/ROOT/WEB-INF/web.xml" \
  "$tmp/web.xml"
awk 'BEGIN { RS = "</servlet>"; found = 0 }
  /<servlet-name>HealthServlet<\/servlet-name>/ &&
  /<load-on-startup>1<\/load-on-startup>/ { found = 1 }
  END { exit(found ? 0 : 1) }' "$tmp/web.xml"
awk 'BEGIN { RS = "</servlet>"; found = 0 }
  /<servlet-name>GuardedMondrianXmlaServlet<\/servlet-name>/ &&
  /<load-on-startup>2<\/load-on-startup>/ { found = 1 }
  END { exit(found ? 0 : 1) }' "$tmp/web.xml"
awk 'BEGIN { RS = "</servlet-mapping>"; health = 0; xmla = 0 }
  /<servlet-name>HealthServlet<\/servlet-name>/ &&
  /<url-pattern>\/health<\/url-pattern>/ { health = 1 }
  /<servlet-name>GuardedMondrianXmlaServlet<\/servlet-name>/ &&
  /<url-pattern>\/xmla<\/url-pattern>/ { xmla = 1 }
  END { exit(health && xmla ? 0 : 1) }' "$tmp/web.xml"
```

Prove PID 1 identity/process and exercise actual writable-directory operations:

```bash
docker compose -p "$project" exec -T cubitus sh -c '
  set -eu
  test "$(awk '\''/^Uid:/ { print $2 }'\'' /proc/1/status)" = 10001
  pid_one=$(tr "\000" " " < /proc/1/cmdline)
  case "$pid_one" in
    *java*org.apache.catalina.startup.Bootstrap*start*) ;;
    *) echo "Unexpected PID 1 command: $pid_one" >&2; exit 1 ;;
  esac
  for directory in work temp logs; do
    probe="$CATALINA_HOME/$directory/.cubitus-write-probe-$$"
    : > "$probe"
    test -f "$probe"
    rm "$probe"
    test ! -e "$probe"
  done
'
```

Capture the logging baseline before the repeated POSTs, then require unchanged diagnostic counts afterward:

```bash
docker compose -p "$project" logs --no-color > "$tmp/logs-before"
test "$(grep -Fc 'XMLA endpoint is in degraded mode' \
  "$tmp/logs-before")" -eq 1

for request_number in 1 2; do
  xmla_status=$(curl --silent --show-error \
    --output "$tmp/xmla-body-$request_number" \
    --dump-header "$tmp/xmla-headers-$request_number" \
    --write-out '%{http_code}' --request POST \
    http://127.0.0.1:8080/xmla)
  test "$xmla_status" = 503
  rg -qi '^content-type:[[:space:]]*text/plain;[[:space:]]*charset=UTF-8[[:space:]]*\r?$' \
    "$tmp/xmla-headers-$request_number"
  cmp "$tmp/expected-xmla-body" "$tmp/xmla-body-$request_number"
done

docker compose -p "$project" logs --no-color > "$tmp/logs-after"
for pattern in \
  'XMLA endpoint is in degraded mode' \
  'WARN|ERROR' \
  'Exception|(^|[|])[[:space:]]+at[[:space:]]'; do
  before=$(grep -Eic "$pattern" "$tmp/logs-before" || true)
  after=$(grep -Eic "$pattern" "$tmp/logs-after" || true)
  test "$after" -eq "$before"
done

docker stop --time 20 "$container_id"
test "$(docker inspect --format '{{.State.Running}}' \
  "$container_id")" = false
test "$(docker inspect --format '{{.State.OOMKilled}}' \
  "$container_id")" = false
test "$(docker inspect --format '{{.State.ExitCode}}' \
  "$container_id")" -ne 137
```

- [ ] **Step 3: Add the ephemeral Compose-secret permission phase**

After baseline endpoint and clean-stop checks, create `$tmp/cubitus_probe` containing a nonsecret sentinel and mode 0444. Generate the temporary Compose override outside the repository with the probe's actual absolute path:

```bash
secret_file="$tmp/cubitus_probe"
printf '%s' 'cubitus-secret-permission-probe' > "$secret_file"
chmod 0444 "$secret_file"
printf '%s\n' \
  'services:' \
  '  cubitus:' \
  '    secrets:' \
  '      - source: cubitus_probe' \
  '        target: cubitus_probe' \
  'secrets:' \
  '  cubitus_probe:' \
  "    file: $secret_file" \
  > "$override"
```

Recreate the service with both Compose files, then run as its normal configured user:

```bash
docker compose -p "$project" -f compose.yaml -f "$override" \
  up -d --force-recreate cubitus
docker compose -p "$project" -f compose.yaml -f "$override" exec -T cubitus sh -c '
  test "$(id -u)" = 10001
  test -r /run/secrets/cubitus_probe
  test ! -w /run/secrets/cubitus_probe
  test "$(cat /run/secrets/cubitus_probe)" = cubitus-secret-permission-probe
'
```

The probe must not be named `datasources.xml`, passed through `CUBITUS_DATASOURCES`, or copied into the repository/image.

- [ ] **Step 4: Run complete Compose acceptance**

```bash
chmod +x server/src/test/scripts/verify-container.sh
server/src/test/scripts/verify-container.sh
```

Expected: PASS. The service binds only to `127.0.0.1`, runs without datasource configuration, serves both endpoints from the immutable exploded application, and the secret permission probe is readable but not writable.

- [ ] **Step 5: Commit Compose acceptance**

```bash
git add compose.yaml server/src/test/scripts/verify-container.sh
git commit -m "test: verify Docker XMLA server runtime"
```

---

### Task 9: Document Operations and Run Final Clean Verification

**Files:**
- Create: `docs/docker-xmla-server.md`
- Modify: `README.md`

**Interfaces:**
- Consumes: Approved path contract, Compose workflow, secret mount behavior, endpoint semantics, and milestone exclusions.
- Produces: Operator documentation and final evidence that the implementation matches the spec.

- [ ] **Step 1: Write operator documentation**

Document these exact sections:

- Build: `docker compose build --pull --no-cache`.
- Start: `docker compose up -d` and logs: `docker compose logs -f cubitus`.
- Default endpoints: `http://127.0.0.1:8080/health` and `/xmla`.
- Degraded behavior: health 200 and XMLA POST 503 without datasource configuration.
- Datasource precedence: `cubitus.datasources` system property, `CUBITUS_DATASOURCES`, default path.
- External read-only datasource and catalog mounts under `/opt/cubitus/config`.
- Docker Compose secret example pointing `CUBITUS_DATASOURCES` to `/run/secrets/cubitus_datasources`, using an operator-owned file outside the repository.
- Catalog definitions should use normalized file URIs; catalog XML contains no credentials.
- Security warning: localhost default; no auth/TLS; do not expose to untrusted networks.
- Explicit next milestone: JDBC driver, real datasource/catalog, database, FoodMart, and XMLA/MDX verification.

Do not include a sample credential, dummy datasource, empty datasource, or fake catalog.

- [ ] **Step 2: Link the Docker workflow from README**

Add a short “Docker XMLA server” section linking `docs/docker-xmla-server.md`. State that `mvn clean package` now builds the two-module `mondrian` + `server` reactor, while an engine-only build uses `mvn -pl mondrian clean package`.

- [ ] **Step 3: Run unit and WAR verification**

```bash
env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  -pl server -am clean package
server/src/test/scripts/verify-war.sh
```

Expected: PASS.

- [ ] **Step 4: Run clean Docker/Compose acceptance**

```bash
server/src/test/scripts/verify-container.sh
```

Expected: PASS from a `--pull --no-cache` build with Java 17, Tomcat 10.1.59, non-root UID 10001, immutable exploded application, working endpoints, correct logs, and verified secret permissions.

- [ ] **Step 5: Generate final isolated Maven provenance**

Regenerate effective settings and produce root/server effective POMs under the same disposable Maven environment. Preserve the command transcript:

```bash
set -o pipefail
evidence=/tmp/cubitus-docker-maven-home/evidence
: > "$evidence/final-maven-provenance.log"

env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  --batch-mode help:effective-settings \
  -Doutput="$evidence/effective-settings.xml" \
  2>&1 | tee -a "$evidence/final-maven-provenance.log"

env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  --batch-mode help:effective-pom \
  -Doutput="$evidence/root-effective-pom.xml" \
  2>&1 | tee -a "$evidence/final-maven-provenance.log"

env -u MAVEN_ARGS \
  MAVEN_OPTS="-Duser.home=/tmp/cubitus-docker-maven-home" \
  mvn -Dmaven.repo.local=/tmp/cubitus-docker-m2 \
  --batch-mode -f server/pom.xml help:effective-pom \
  -Doutput="$evidence/server-effective-pom.xml" \
  2>&1 | tee -a "$evidence/final-maven-provenance.log"
```

Expected: all three XML evidence files are nonempty, no `-s` option is used, and the temporary user home still has no `.m2/settings.xml`.

- [ ] **Step 6: Scan final Maven and download evidence**

Scan effective settings/POMs for exact prohibited infrastructure strings, then extract only repository and plugin-repository blocks and require their unique URL set to be Maven Central:

```bash
evidence=/tmp/cubitus-docker-maven-home/evidence
test ! -e /tmp/cubitus-docker-maven-home/.m2/settings.xml
for xml in effective-settings.xml root-effective-pom.xml server-effective-pom.xml; do
  test -s "$evidence/$xml"
done

if rg -ni 'repo\.orl\.eng\.hitachivantara\.com|settings-cubitus-bootstrap\.xml|repository-cubitus-bootstrap' \
  "$evidence/effective-settings.xml" \
  "$evidence/root-effective-pom.xml" \
  "$evidence/server-effective-pom.xml"; then
  echo 'Prohibited Maven provenance detected' >&2
  exit 1
fi

for xml in \
  "$evidence/effective-settings.xml" \
  "$evidence/root-effective-pom.xml" \
  "$evidence/server-effective-pom.xml"; do
  sed -n \
    -e '/<repositories>/,/<\/repositories>/p' \
    -e '/<pluginRepositories>/,/<\/pluginRepositories>/p' \
    "$xml"
done > "$evidence/repository-blocks.xml"

if rg -ni 'pentaho|hitachi|repo\.orl\.eng\.hitachivantara\.com' \
  "$evidence/repository-blocks.xml"; then
  echo 'Pentaho/Hitachi repository configuration detected' >&2
  exit 1
fi

sed -n 's:.*<url>\(.*\)</url>.*:\1:p' \
  "$evidence/repository-blocks.xml" | sed 's:/*$::' | sort -u \
  > "$evidence/actual-repository-urls"
printf '%s\n' 'https://repo.maven.apache.org/maven2' \
  > "$evidence/expected-repository-urls"
cmp "$evidence/expected-repository-urls" \
  "$evidence/actual-repository-urls"

for log in \
  "$evidence/effective-settings.log" \
  "$evidence/final-maven-provenance.log" \
  "$evidence/docker-build.log" \
  "$evidence/compose-build.log"; do
  test -s "$log"
  if rg -n 'Downloading from|Downloaded from' "$log" \
    | rg -v ' from central: https://repo\.maven\.apache\.org/maven2/'; then
    echo "Non-Central Maven download in $log" >&2
    exit 1
  fi
done

rg -q 'Downloading from central: https://repo\.maven\.apache\.org/maven2/' \
  "$evidence/effective-settings.log"
```

Expected: the effective repository URL set contains only Maven Central, and every recorded Maven download line uses `repo.maven.apache.org/maven2`.

- [ ] **Step 7: Scan active project/container configuration**

Run:

```bash
if rg -ni 'repo\.orl\.eng\.hitachivantara\.com|settings-cubitus-bootstrap\.xml|repository-cubitus-bootstrap|pentaho.*(repository|registry)|hitachi.*(repository|registry)' \
  pom.xml mondrian/pom.xml server/pom.xml Dockerfile compose.yaml; then
  echo 'Prohibited active project/container configuration detected' >&2
  exit 1
fi

for config in .mvn/maven.config .mvn/jvm.config; do
  if test -e "$config"; then
    test -f "$config"
    if rg -ni 'repo\.orl\.eng\.hitachivantara\.com|pentaho|hitachi|settings-cubitus-bootstrap\.xml|repository-cubitus-bootstrap|maven\.repo\.local|user\.home|(^|[[:space:]])(-s|--settings)(=|[[:space:]]|$)' "$config"; then
      echo "Prohibited Maven configuration in $config" >&2
      exit 1
    fi
  fi
done
```

Expected: no prohibited matches and a successful scan block.

Also verify the reactor exactly:

```bash
rg -n '<module>' pom.xml
```

Expected: only `<module>mondrian</module>` and `<module>server</module>`.

- [ ] **Step 8: Verify Docker provenance and final-image history within their real limits**

Regenerate the current Dockerfile boundary, compare it with the saved exact boundary, and recheck every required `.dockerignore` entry. Then inspect the preserved clean build transcripts for both pinned `FROM` images and the literal builder command. Use final-image history only to inspect retained runtime layers:

```bash
evidence=/tmp/cubitus-docker-maven-home/evidence
rg '^(FROM |COPY --from=builder)' Dockerfile \
  > "$evidence/final-actual-docker-boundary"
cmp "$evidence/expected-docker-boundary" \
  "$evidence/final-actual-docker-boundary"
while IFS= read -r required_entry; do
  rg -Fxq "$required_entry" .dockerignore || {
    echo "Missing .dockerignore entry: $required_entry" >&2
    exit 1
  }
done < "$evidence/required-dockerignore"

rg -Fq 'maven:3.9.16-eclipse-temurin-17-noble' \
  "$evidence/docker-build.log"
rg -Fq 'tomcat:10.1.59-jre17-temurin-noble' \
  "$evidence/docker-build.log"
rg -Fq 'mvn -pl server -am clean package' \
  "$evidence/docker-build.log"

docker history --no-trunc cubitus-xmla-server:local \
  > "$evidence/final-image-history.txt"
test -s "$evidence/final-image-history.txt"
! rg -ni 'datasources\.xml|settings-cubitus-bootstrap\.xml|repository-cubitus-bootstrap' \
  "$evidence/final-image-history.txt"
```

Expected: static Dockerfile checks prove both stage definitions and intended `COPY --from=builder` boundary; clean build transcripts prove the builder ran; runtime inspection proves final contents; `docker history` is used only for retained final-image layer metadata.

- [ ] **Step 9: Stage and whitespace-check only the documentation changes**

```bash
git add README.md docs/docker-xmla-server.md
git diff --cached --check
printf '%s\n' README.md docs/docker-xmla-server.md \
  > /tmp/cubitus-docker-maven-home/evidence/expected-doc-paths
git diff --cached --name-only \
  > /tmp/cubitus-docker-maven-home/evidence/actual-doc-paths
cmp /tmp/cubitus-docker-maven-home/evidence/expected-doc-paths \
  /tmp/cubitus-docker-maven-home/evidence/actual-doc-paths
test -z "$(git diff --cached --name-only | rg '^\.vscode/' || true)"
git diff --cached -- README.md docs/docker-xmla-server.md
```

Expected: no cached whitespace errors; only `README.md` and `docs/docker-xmla-server.md` are staged for this commit; `.vscode/` remains untracked and untouched.

- [ ] **Step 10: Commit documentation**

```bash
git commit -m "docs: describe Docker XMLA server operation"
```

- [ ] **Step 11: Review final Git state and record evidence without broadening scope**

Run:

```bash
git diff --check
git status --short
```

Report the exact passing commands, image tags, container UID/GID, endpoint statuses/bodies, WAR/CUP inspection result, filesystem permission result, secret-mount result, license locations, and remaining explicit database-integration exclusions. Do not claim configured XMLA, JDBC, database, FoodMart, or MDX success.

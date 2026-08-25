# Standalone Maven Central Engine Build Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make `pentaho:mondrian:11.1.0.0-SNAPSHOT` build with `mvn clean package` on JDK 17 using dependencies and plugins available from Maven Central, without Pentaho/Hitachi build infrastructure.

**Architecture:** Convert the root POM into a standalone local parent and single-module aggregator for `mondrian`. Keep the existing Ant source-generation implementation and its `mondrian/src/generated` output paths, while declaring the dependency versions and Maven lifecycle behavior that the corporate parent previously supplied.

**Tech Stack:** Maven 3, JDK 17, Maven AntRun, Apache Ant, `build-helper-maven-plugin:3.6.1`, Java CUP, JavaCC, and the Hydromatic Eigenbase generators.

**Spec:** The user-approved design and constraints in the conversation that produced this plan. A separate spec file was not authorized before this plan was saved.

## Global Constraints

- Preserve the engine coordinates `pentaho:mondrian:11.1.0.0-SNAPSHOT`.
- Keep all `mondrian` Java packages unchanged.
- Keep `mondrian/build.xml` unchanged.
- Keep generated output under `mondrian/src/generated/java` and `mondrian/src/generated/resources`.
- Configure `maven-clean-plugin` to remove `${project.basedir}/src/generated` during `mvn clean`.
- Build only the `mondrian` engine module.
- Do not build or modify Workbench or assemblies.
- Compile for Java 17 and run the build on JDK 17.
- Define no Pentaho/Hitachi Maven repositories or plugin repositories.
- Do not inherit from `pentaho-parent-pom`, `pentaho-ce-parent-pom`, or `pentaho-ce-jar-parent-pom`.
- Do not add publishing infrastructure, `license-helper-maven-plugin`, or Hitachi Karaf tooling.
- Use `org.codehaus.mojo:build-helper-maven-plugin:3.6.1`.
- Replace the legacy Eigenbase dependencies with:

```text
net.hydromatic:eigenbase-properties:1.1.6
net.hydromatic:eigenbase-xom:1.3.7
net.hydromatic:eigenbase-resgen:1.3.7
```

- Do not support `-DrunITs`, Docker/FoodMart, or the CmdRunner Maven execution profile in this milestone.
- Leave normal Maven Surefire unit-test execution enabled. There is currently no `mondrian/src/test/java` tree, so the accepted package build is also verified through generated output and JAR contents.
- Defer `org.olap4j:olap4j-xmla` and `org.olap4j:olap4j-tck`, which are used only by `mondrian/src/it` and are not part of the package milestone.
- Do not add or remove a runtime `org.olap4j:olap4j-xmlaserver` dependency speculatively. The engine POM does not currently declare it and the main sources do not import its APIs; retain its `1.2.0` version property for a later explicit requirement.
- Do not use, modify, or delete `~/.m2/settings-cubitus-bootstrap.xml` or `~/.m2/repository-cubitus-bootstrap`.
- `~/.m2/settings.xml` exists in the acceptance environment. Do not modify or delete it; report that Maven loads it automatically and that it can influence mirrors, proxies, profiles, authentication, or repository routing.
- The final acceptance command must not pass `-s` and must use only `/tmp/cubitus-m2` as its local artifact repository.

---

### Task 1: Replace the Corporate Root Parent with a Standalone Engine Reactor

**Files:**

- Modify: `pom.xml`

**Interfaces:**

- Consumes: Maven's standard Super POM with no project-declared repositories; ambient `~/.m2/settings.xml` may still route Maven's network access as disclosed in Task 4.
- Produces: Local parent `pentaho:pentaho-mondrian-parent-pom:11.1.0.0-SNAPSHOT`, an unconditional `mondrian` module, Java 17 properties, and version properties consumed by Task 2.

- [ ] **Step 1: Record the baseline failure**

Run:

```bash
mvn -o validate
```

Expected: FAIL while parsing or resolving `org.pentaho:pentaho-ce-jar-parent-pom:11.1.0.0-SNAPSHOT`. This proves that the baseline cannot construct its Maven model independently.

- [ ] **Step 2: Remove the corporate parent and repository declarations**

Delete the root `<parent>` element that names `org.pentaho:pentaho-ce-jar-parent-pom`. Delete the complete `<repositories>` and `<pluginRepositories>` elements. Do not add replacement repository declarations because Maven Central is Maven's default repository.

Keep these existing project coordinates:

```xml
<groupId>pentaho</groupId>
<artifactId>pentaho-mondrian-parent-pom</artifactId>
<version>11.1.0.0-SNAPSHOT</version>
<packaging>pom</packaging>
```

- [ ] **Step 3: Replace profile-selected modules with one engine module**

Delete the `mondrian`, `workbench`, and `assemblies` profiles and add:

```xml
<modules>
  <module>mondrian</module>
</modules>
```

Do not edit the Workbench or assembly directories or their POMs.

- [ ] **Step 4: Declare standalone Java and build properties**

Add these properties to the root POM:

```xml
<maven.compiler.release>17</maven.compiler.release>
<release.jdk.version>17</release.jdk.version>
<project.build.debug>true</project.build.debug>
<project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
<project.reporting.outputEncoding>UTF-8</project.reporting.outputEncoding>
<copyright.year>2026</copyright.year>
```

Retain the existing engine metadata properties such as `schema.version`, `project.version.major`, `project.version.minor`, and the driver version properties in the engine POM.

- [ ] **Step 5: Declare all dependency versions needed by the engine**

Use the following root properties, replacing obsolete or incorrectly named inherited properties where necessary:

| Property | Value |
|---|---:|
| `xml-apis.version` | `1.4.01` |
| `commons-collections.version` | `3.2.2` |
| `commons-dbcp2.version` | `2.9.0` |
| `commons-lang3.version` | `3.18.0` |
| `commons-io.version` | `2.18.0` |
| `commons-logging.version` | `1.3.5` |
| `guava.version` | `32.1.2-jre` |
| `log4j.version` | `2.25.5` |
| `commons-math.version` | `1.1` |
| `commons-pool2.version` | `2.11.1` |
| `commons-vfs2.version` | `2.10.0` |
| `dom4j.version` | `2.1.4` |
| `jakarta.validation.version` | `3.1.1` |
| `olap4j.version` | `1.2.0` |
| `olap4j-xmlaserver.version` | `1.2.0` |
| `xerces.version` | `2.12.2` |
| `jakarta.servlet.version` | `6.0.0` |
| `jakarta.servlet.jsp.version` | `3.1.1` |
| `junit.version` | `3.8.1` |
| `xmlunit.version` | `1.1` |
| `mockito.version` | `5.10.0` |
| `mysql-connector-j.version` | `8.3.0` |
| `eigenbase-properties.version` | `1.1.6` |
| `eigenbase-xom.version` | `1.3.7` |
| `eigenbase-resgen.version` | `1.3.7` |

Remove `olap4j-xmla.version`, `olap4j-tck.version`, the unused legacy `validation-api.version`, `servlet-api.version`, and `jsp-api.version`, and rename `mockito-all.version` to `mockito.version`.

- [ ] **Step 6: Declare explicit plugin versions**

Add these root properties:

```xml
<maven-clean-plugin.version>3.4.1</maven-clean-plugin.version>
<maven-resources-plugin.version>3.3.1</maven-resources-plugin.version>
<maven-compiler-plugin.version>3.14.0</maven-compiler-plugin.version>
<maven-surefire-plugin.version>3.2.5</maven-surefire-plugin.version>
<maven-jar-plugin.version>3.4.2</maven-jar-plugin.version>
<maven-antrun-plugin.version>3.0.0</maven-antrun-plugin.version>
<build-helper-maven-plugin.version>3.6.1</build-helper-maven-plugin.version>
```

- [ ] **Step 7: Validate only the root model**

Run:

```bash
mvn -N validate
```

Expected: PASS with `BUILD SUCCESS` and no attempt to resolve a Pentaho parent.

- [ ] **Step 8: Scan the root POM for forbidden infrastructure**

Run:

```bash
rg -n 'pentaho-parent-pom|pentaho-ce-parent-pom|pentaho-ce-jar-parent-pom|repo\.orl\.eng\.hitachivantara\.com|license-helper-maven-plugin|org\.hitachivantara\.karaf\.tooling' pom.xml
```

Expected: no output and `rg` exit status `1`.

- [ ] **Step 9: Commit the standalone root reactor**

```bash
git add pom.xml
git commit -m "build: replace Pentaho parent with standalone reactor"
```

---

### Task 2: Make the Engine POM Central-only and Preserve Source Generation

**Files:**

- Modify: `mondrian/pom.xml`
- Preserve unchanged: `mondrian/build.xml`

**Interfaces:**

- Consumes: The local root parent and properties created by Task 1.
- Produces: A Central-resolvable engine model, clean regeneration under `src/generated`, and `mondrian/target/mondrian-11.1.0.0-SNAPSHOT.jar`.

- [ ] **Step 1: Confirm the intermediate reactor still fails for engine-specific reasons**

Run:

```bash
mvn -Dmaven.repo.local=/tmp/cubitus-m2-dev clean package
```

Expected: FAIL because the child still contains inherited-version assumptions, legacy Eigenbase coordinates, or the deferred non-Central olap4j dependencies.

- [ ] **Step 2: Make the engine parent explicitly local**

Keep the parent coordinates and add the relative path:

```xml
<parent>
  <groupId>pentaho</groupId>
  <artifactId>pentaho-mondrian-parent-pom</artifactId>
  <version>11.1.0.0-SNAPSHOT</version>
  <relativePath>../pom.xml</relativePath>
</parent>
```

Keep the engine artifact ID and version unchanged.

- [ ] **Step 3: Replace the three legacy Eigenbase dependency coordinates**

Use:

```xml
<dependency>
  <groupId>net.hydromatic</groupId>
  <artifactId>eigenbase-xom</artifactId>
  <version>${eigenbase-xom.version}</version>
</dependency>
<dependency>
  <groupId>net.hydromatic</groupId>
  <artifactId>eigenbase-properties</artifactId>
  <version>${eigenbase-properties.version}</version>
</dependency>
<dependency>
  <groupId>net.hydromatic</groupId>
  <artifactId>eigenbase-resgen</artifactId>
  <version>${eigenbase-resgen.version}</version>
</dependency>
```

Do not change the `org.eigenbase` imports in Java or Ant task class names; the Hydromatic artifacts intentionally provide those namespaces.

- [ ] **Step 4: Remove the deferred olap4j dependencies**

Remove these dependency declarations:

```text
org.olap4j:olap4j-xmla
org.olap4j:olap4j-tck
```

Do not add `org.olap4j:olap4j-xmlaserver`; no current main-engine source requires it.

- [ ] **Step 5: Make remaining dependency versions explicit**

Add root-property-backed versions to dependencies that previously relied on corporate dependency management:

```text
xml-apis:xml-apis                         ${xml-apis.version}
commons-io:commons-io                     ${commons-io.version}
commons-logging:commons-logging           ${commons-logging.version}
com.google.guava:guava                    ${guava.version}
org.apache.logging.log4j:log4j-core       ${log4j.version}
org.apache.commons:commons-vfs2           ${commons-vfs2.version}
org.dom4j:dom4j                            ${dom4j.version}
xerces:xercesImpl                         ${xerces.version}
```

Change the Mockito dependency to `${mockito.version}`. Keep the existing Central-resolvable test dependencies and their test scopes. Do not add `<skipTests>true</skipTests>` or `-DskipTests`.

- [ ] **Step 6: Configure clean removal of generated output**

Replace the inherited-version clean configuration with this explicit plugin:

```xml
<plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-clean-plugin</artifactId>
  <version>${maven-clean-plugin.version}</version>
  <configuration>
    <filesets>
      <fileset>
        <directory>${project.basedir}/src/generated</directory>
        <followSymlinks>false</followSymlinks>
      </fileset>
    </filesets>
  </configuration>
</plugin>
```

This fileset must cover both generated Java and generated resources without moving either location.

- [ ] **Step 7: Preserve the AntRun generation behavior**

Keep the existing `generate-sources` execution and the target order:

```text
def
generate.properties
generate.resources
parser
version
```

Set the plugin version to `${maven-antrun-plugin.version}`. Keep all existing Ant properties, directory creation, target names, and output paths unchanged.

- [ ] **Step 8: Register generated Java and resources with build-helper 3.6.1**

Set:

```xml
<version>${build-helper-maven-plugin.version}</version>
```

Preserve the `add-source` execution for `src/generated/java` and the `add-resource` execution for `src/generated/resources` and the existing packaged README/license resources.

- [ ] **Step 9: Declare the standard package lifecycle plugins explicitly**

Declare these plugins with their root version properties:

```text
org.apache.maven.plugins:maven-resources-plugin
org.apache.maven.plugins:maven-compiler-plugin
org.apache.maven.plugins:maven-surefire-plugin
org.apache.maven.plugins:maven-jar-plugin
```

Surefire remains enabled. Do not register `src/it/java` as a test source.

- [ ] **Step 10: Remove features deferred beyond the package milestone**

Remove:

- `xml-maven-plugin` site generation.
- `maven-failsafe-plugin` integration-test execution.
- `load-mondrian-properties`.
- `embedded-mysql`.
- `load-foodmart`.
- `cmdrunner`.
- The now-empty `<profiles>` element.

Do not modify or delete any Java source, integration-test source, integration-test resource, `mondrian.properties` support code, or `mondrian/build.xml`.

- [ ] **Step 11: Run a development package build**

Run:

```bash
mvn -Dmaven.repo.local=/tmp/cubitus-m2-dev clean package
```

Expected: PASS with `BUILD SUCCESS`.

If it fails, stop implementation and invoke `superpowers:systematic-debugging`. Trace the exact model, resolution, generation, or compilation failure before proposing any Java-source change.

- [ ] **Step 12: Confirm representative source generation**

Run each check:

```bash
test -f mondrian/src/generated/java/mondrian/olap/MondrianDef.java
test -f mondrian/src/generated/java/mondrian/xmla/DataSourcesConfig.java
test -f mondrian/src/generated/java/mondrian/olap/Parser.java
test -f mondrian/src/generated/java/mondrian/olap/ParserSym.java
test -f mondrian/src/generated/java/mondrian/parser/MdxParserImpl.java
test -f mondrian/src/generated/java/mondrian/resource/MondrianResource.java
test -f mondrian/src/generated/resources/VERSION.txt
```

Expected: every command exits successfully.

- [ ] **Step 13: Commit the engine build configuration**

```bash
git add mondrian/pom.xml
git commit -m "build: make Mondrian engine resolve from Maven Central"
```

---

### Task 3: Document the Standalone Package Milestone

**Files:**

- Modify: `README.md`
- Modify: `mondrian/README.md`

**Interfaces:**

- Consumes: The supported command and scope established by Tasks 1 and 2.
- Produces: Build instructions that do not direct developers to corporate repositories, Docker infrastructure, integration-test profiles, or bootstrap Maven settings.

- [ ] **Step 1: Add the supported root build instructions**

Document this content in the root README, adapting the surrounding prose without changing its meaning:

````markdown
## Building the engine

Requirements:

- JDK 17
- Maven 3.8 or newer

Build the core Mondrian engine from the repository root:

```bash
mvn clean package
```

The reactor builds only the `mondrian` module. Workbench, assemblies,
integration tests, Docker/FoodMart setup, and CmdRunner execution are
deferred to later milestones.
````

- [ ] **Step 2: Replace the engine README's corporate integration quick start**

Make `mvn clean package` the only supported build command for this milestone. State that integration-test migration is deferred and remove active instructions requiring:

```text
embedded-mysql
load-foodmart
runITs
pentaho.docker.pull.host
repo.orl.eng.hitachivantara.com
```

Do not document `settings-cubitus-bootstrap.xml` or `repository-cubitus-bootstrap` as supported build inputs.

- [ ] **Step 3: Scan the revised documentation**

Run:

```bash
rg -n 'repo\.orl\.eng\.hitachivantara\.com|pentaho\.docker\.pull\.host|-DrunITs|embedded-mysql|load-foodmart|settings-cubitus-bootstrap|repository-cubitus-bootstrap' README.md mondrian/README.md
```

Expected: no output and `rg` exit status `1`.

- [ ] **Step 4: Commit the documentation**

```bash
git add README.md mondrian/README.md
git commit -m "docs: describe standalone engine build"
```

---

### Task 4: Verify the Build from a Fresh Maven Repository

**Files:**

- No tracked files modified.
- Temporary verification paths: `/tmp/cubitus-m2`, `/tmp/cubitus-root-effective.xml`, and `/tmp/cubitus-engine-effective.xml`.

**Interfaces:**

- Consumes: The completed standalone reactor and engine build.
- Produces: Evidence of fresh dependency resolution, clean regeneration, expected JAR contents, reactor scope, and absence of forbidden corporate infrastructure from both effective POMs.

- [ ] **Step 1: Report the Maven and settings environment without changing it**

Run:

```bash
mvn --version
stat ~/.m2/settings.xml
stat ~/.m2/settings-cubitus-bootstrap.xml
stat ~/.m2/repository-cubitus-bootstrap
```

Expected:

- Maven reports Java 17.
- `~/.m2/settings.xml` exists. Report that Maven loads it automatically and that it may influence mirrors, proxies, profiles, authentication, or repository routing.
- The two bootstrap paths exist, but are not read, modified, deleted, passed to Maven, or used as a local repository.

Do not run `mvn help:effective-settings`, because the project-level acceptance evidence does not require exposing ambient settings content.

- [ ] **Step 2: Seed a stale generated marker**

Run:

```bash
mkdir -p mondrian/src/generated
touch mondrian/src/generated/stale-marker
```

This marker directly tests the explicit Maven Clean fileset.

- [ ] **Step 3: Run the exact fresh-repository acceptance command**

Run exactly:

```bash
rm -rf /tmp/cubitus-m2
mvn -Dmaven.repo.local=/tmp/cubitus-m2 clean package
```

Expected: PASS with `BUILD SUCCESS`.

Do not pass:

```text
-s ~/.m2/settings-cubitus-bootstrap.xml
```

Do not use:

```text
~/.m2/repository-cubitus-bootstrap
```

The fresh `/tmp/cubitus-m2` repository proves that no manually preinstalled Pentaho parent or dependency is needed. The acceptance report must separately disclose that ambient `~/.m2/settings.xml` can influence Maven's network routing even though Cubitus does not require or supply custom settings.

- [ ] **Step 4: Prove clean removed stale generated output**

Run:

```bash
test ! -e mondrian/src/generated/stale-marker
```

Expected: success.

- [ ] **Step 5: Verify representative regenerated files**

Run:

```bash
test -f mondrian/src/generated/java/mondrian/olap/MondrianDef.java
test -f mondrian/src/generated/java/mondrian/xmla/DataSourcesConfig.java
test -f mondrian/src/generated/java/mondrian/olap/Parser.java
test -f mondrian/src/generated/java/mondrian/olap/ParserSym.java
test -f mondrian/src/generated/java/mondrian/parser/MdxParserImpl.java
test -f mondrian/src/generated/java/mondrian/resource/MondrianResource.java
test -f mondrian/src/generated/resources/VERSION.txt
test -f mondrian/target/mondrian-11.1.0.0-SNAPSHOT.jar
```

Expected: every command exits successfully.

- [ ] **Step 6: Verify representative JAR contents**

Run:

```bash
jar tf mondrian/target/mondrian-11.1.0.0-SNAPSHOT.jar | rg -x 'mondrian/olap/MondrianDef\.class|mondrian/xmla/DataSourcesConfig\.class|mondrian/olap/Connection\.class'
```

Expected output, in any order:

```text
mondrian/olap/MondrianDef.class
mondrian/xmla/DataSourcesConfig.class
mondrian/olap/Connection.class
```

- [ ] **Step 7: Generate the root and engine effective POMs**

Run:

```bash
mvn -N -Dmaven.repo.local=/tmp/cubitus-m2 help:effective-pom -Doutput=/tmp/cubitus-root-effective.xml
mvn -f mondrian/pom.xml -Dmaven.repo.local=/tmp/cubitus-m2 help:effective-pom -Doutput=/tmp/cubitus-engine-effective.xml
```

Expected: both commands succeed without a custom `-s` argument.

- [ ] **Step 8: Scan both effective POMs for forbidden infrastructure**

Run:

```bash
rg -n 'pentaho-parent-pom|pentaho-ce-parent-pom|pentaho-ce-jar-parent-pom|repo\.orl\.eng\.hitachivantara\.com|license-helper-maven-plugin|org\.hitachivantara\.karaf\.tooling' /tmp/cubitus-root-effective.xml /tmp/cubitus-engine-effective.xml
```

Expected: no output and `rg` exit status `1`.

- [ ] **Step 9: Verify reactor scope**

Run:

```bash
rg -n '<module>(workbench|assemblies)</module>' /tmp/cubitus-root-effective.xml
```

Expected: no output and `rg` exit status `1`.

Run:

```bash
rg -n '<module>mondrian</module>' /tmp/cubitus-root-effective.xml
```

Expected: exactly one match.

- [ ] **Step 10: Prove corporate parents were not installed into the fresh repository**

Run:

```bash
test ! -e /tmp/cubitus-m2/org/pentaho/pentaho-parent-pom
test ! -e /tmp/cubitus-m2/org/pentaho/pentaho-ce-parent-pom
test ! -e /tmp/cubitus-m2/org/pentaho/pentaho-ce-jar-parent-pom
```

Expected: every command succeeds.

- [ ] **Step 11: Review the final tracked changes**

Run:

```bash
git status --short
git diff --check
git diff --stat
```

Expected:

- Only the intended root POM, engine POM, and documentation changes are tracked.
- Generated files remain ignored.
- `git diff --check` reports no whitespace errors.
- The two bootstrap paths remain untouched outside the repository.

---

## Deferred Follow-up Milestones

The following work is deliberately excluded from this plan:

- Restore and support `mvn verify -DrunITs`.
- Replace or otherwise resolve the non-Central olap4j TCK dependency.
- Decide whether `olap4j-xmla` or Central-published `olap4j-xmlaserver` is required by the migrated integration/runtime boundary.
- Use a standard public MySQL Docker image.
- Make FoodMart setup reproducible with Docker Compose.
- Restore the CmdRunner Maven execution profile if it remains useful.
- Rename Maven coordinates and Java packages from Mondrian/Pentaho to Cubitus.

## Execution Handoff

After this plan is approved for implementation, use one of these workflows:

1. **Subagent-Driven Development (recommended):** invoke `superpowers:subagent-driven-development`, execute one task at a time, and perform requirements and quality review between tasks.
2. **Inline Execution:** invoke `superpowers:executing-plans`, execute in batches, and stop at its review checkpoints.

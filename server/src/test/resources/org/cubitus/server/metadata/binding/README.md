# Security binding PostgreSQL upgrade acceptance

From the repository root, build the current reactor with the operator-approved isolated Maven home and pre-populated dependency repository, then run:

```sh
: "${CUBITUS_MAVEN_HOME:?set this to the approved isolated Maven home}"
: "${CUBITUS_MAVEN_REPO:?set this to the approved isolated Maven repository}"
env -u MAVEN_ARGS MAVEN_OPTS="-Duser.home=$CUBITUS_MAVEN_HOME" \
  mvn -Dmaven.repo.local="$CUBITUS_MAVEN_REPO" -pl server -am clean package
python3 -B server/src/test/scripts/test_verify_security_binding_upgrade.py
bash server/src/test/scripts/verify-security-binding-upgrade.sh
```

The probe requires a local Docker daemon, the cached `postgres:17.11-alpine3.24` image, a JDK, and access from the host JVM to the container's internal bridge address. It uses the current server classes and the packaged runtime dependencies from the exploded WAR; it does not pull an image, publish a host port, mount host data, use an existing Compose project, or access a production database. It creates a uniquely named internal network and disposable PostgreSQL container. On exit it checks ownership labels before removal and confirms absence through a successful exact-name/ID inventory; an inspection or inventory failure fails cleanup instead of assuming absence.

The probe runs the actual migration runner through V012 against a fresh database and a populated V009 upgrade, verifies empty versus absent sets and stable identities, tests model/security JDBC roundtrips, and checks unsafe legacy aliases, hierarchy, case, malformed literals and ambiguous dotted names fail closed. The legacy NameColumn remains present with an unknown (NULL) authored type; V012 cannot reconstruct a value that was never stored. For each negative case, V010 remains committed while V011's schema changes and trigger state roll back. The dummy credential exists solely to satisfy the fixture's real deferred foreign key; the JDBC probe does not decrypt it.

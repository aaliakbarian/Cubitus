# Welcome to Mondrian
Mondrian is an Online Analytical Processing (OLAP) server that enables business users to analyze large quantities of data in real-time.

## Sub modules
  * **mondrian** - the core mondrian java library
  * **server** - the Dockerized XMLA web application
  * **workbench** - A desktop GUI for generating Mondrian schemas

## Building

Requirements:

- JDK 17
- Maven 3.8 or newer

Build the default reactor from the repository root:

```bash
mvn clean package
```

The default reactor builds the two modules `mondrian` and `server`. To build
only the core Mondrian engine, run:

```bash
mvn -pl mondrian clean package
```

Workbench, assemblies, integration tests, database/FoodMart setup, and
CmdRunner execution are deferred to later milestones.

## Docker XMLA server

The `server` module can be built and run as a localhost-only Docker Compose
service. The default managed topology is Cubitus plus its internal PostgreSQL
metadata store; PostgreSQL has no host-published port. Cubitus remains reachable
from Windows through the configurable localhost-only `CUBITUS_HOST_PORT`.
Operator-created password and metadata-master-key files stay outside Git and are
mounted through Compose secrets. The optional `security` profile adds Keycloak
and its separate durable PostgreSQL database; Keycloak's development endpoint is
also localhost-only. External `datasources.xml` and Mondrian catalogs remain a
read-only compatibility mode used by inherited and acceptance regressions, not a
second managed metadata source.

See the [Docker XMLA server operator guide](docs/docker-xmla-server.md) for the
required secret files, managed startup, migrations and backup responsibilities,
external-catalog compatibility mode, bearer/OIDC configuration, endpoints, and
checked verification commands.

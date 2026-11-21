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
service. `docker compose up` starts Cubitus alone. The optional development
security topology is selected explicitly with `docker compose --profile
security up`; both Cubitus and Keycloak publish localhost-only endpoints, with
configurable `CUBITUS_HOST_PORT` and `KEYCLOAK_HOST_PORT` host ports. The
Keycloak profile is for local development and acceptance, not production.
See the [Docker XMLA server operator guide](docs/docker-xmla-server.md) for
build, startup, bearer/OIDC configuration, datasource secret mounts, endpoint,
and checked-verification details.

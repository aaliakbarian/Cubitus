# Docker XMLA server operations

The Docker Compose service runs the Cubitus XMLA web application on Tomcat 10.1
and Java 17. It starts without a datasource file in a controlled degraded mode.

## Build

Build from a clean, freshly pulled pair of builder and runtime images:

```bash
docker compose build --pull --no-cache
```

## Start and logs

Start the service in the background:

```bash
docker compose up -d
```

Follow its logs with:

```bash
docker compose logs -f cubitus
```

Changes to datasource or catalog configuration require a container restart;
hot reload is not supported.

## Default endpoints

Compose publishes the service on the local host only:

- Health: `http://127.0.0.1:8080/health`
- XMLA: `http://127.0.0.1:8080/xmla`

`GET /health` is an application-liveness check. It returns HTTP 200 with a
plain-text `OK` body whether or not datasource configuration is available. It
does not check a datasource, catalog, or database connection.

When datasource configuration is missing or unreadable, the application stays
up in degraded mode. `POST /xmla` returns HTTP 503 with the plain-text body:

```text
Cubitus XMLA service is unavailable: datasource configuration is missing or unreadable.
```

## Datasource configuration

The server uses the first nonblank datasource path in this precedence order:

1. JVM system property `cubitus.datasources`
2. Environment variable `CUBITUS_DATASOURCES`
3. Default path `/opt/cubitus/config/datasources.xml`

The first nonblank value selects a filesystem path regardless of whether that
path is available. For configured operation, the selected path must identify a
readable regular file; otherwise, the XMLA endpoint stays in degraded mode. An
unreadable higher-precedence value does not fall through to a lower-precedence
value or the default. The server normalizes an available selected path and
converts it to a file URI before passing it to Mondrian.

The image contains no datasource or catalog configuration. Keep operator-owned
files outside the repository and Docker build context, and mount them read-only
under `/opt/cubitus/config`. For example, an operator can add a local Compose
override with mounts shaped like these:

```yaml
services:
  cubitus:
    volumes:
      - /srv/cubitus/config/datasources.xml:/opt/cubitus/config/datasources.xml:ro
      - /srv/cubitus/config/catalogs:/opt/cubitus/config/catalogs:ro
```

Catalog definitions should use normalized file URIs for externally mounted
catalog XML, such as `file:/opt/cubitus/config/catalogs/Sales.xml`. Do not put
credentials in catalog XML.

## Docker Compose secret

If the datasource file contains credentials, treat the complete file as an
operator-managed secret. Do not commit it, put it in the repository or Docker
build context, copy it into an image, print it in logs, or translate its values
into JVM command-line properties.

An operator-owned file outside the repository can be mounted as a Compose
secret, with `CUBITUS_DATASOURCES` pointing to the mounted path:

```yaml
services:
  cubitus:
    environment:
      CUBITUS_DATASOURCES: /run/secrets/cubitus_datasources
    secrets:
      - cubitus_datasources

secrets:
  cubitus_datasources:
    file: /srv/cubitus/secrets/datasources.xml
```

File-backed Compose secrets are bind mounts, so requested ownership or mode
remapping may not be honored. Ensure the mounted file is readable but not
writable by the container's numeric runtime identity, UID and GID
`10001:10001`.

## Security warning

The default `127.0.0.1:8080` publication is intentionally localhost-only. This
milestone provides no authentication, authorization, or TLS termination. Do
not expose the service to untrusted networks.

## Hello-World OLAP validation

Run the configured end-to-end acceptance from the repository root with Docker,
Docker Compose, curl, Python 3, and ripgrep available:

```bash
server/src/test/scripts/verify-hello-world.sh
```

The verifier selects the first free localhost port in 18080–18089, beginning at
18080. To select another free port, run
`CUBITUS_HOST_PORT=<free-port> server/src/test/scripts/verify-hello-world.sh`.
An occupied explicit port fails clearly. Use the authoritative
`Cubitus verification endpoint: http://localhost:<port>` printed after Compose
confirms its mapping; the container still listens on port 8080.

The committed `compose.hello-world.yaml` test override replaces only the test
host mapping and adds internal PostgreSQL `postgres:17.11-alpine3.24`, with no
host-published database port. Default `compose.yaml` remains unchanged.
pgJDBC `42.7.14` is a server runtime dependency packaged in the WAR.

Each run generates a password and credential-bearing datasource configuration
in a temporary directory outside the repository, mounts the configuration and
catalog read-only, and removes the directory, responses, logs, containers,
network, and data volume through checked teardown on success, failure, or
interruption. No credential-bearing fixture is committed.

The real `/xmla` endpoint must return HTTP 200 without a SOAP Fault for HelloWorld
`MDSCHEMA_MEMBERS`, discovering exactly `[Product].[Widget]` and
`[Product].[Gadget]` at `[Product].[Product]`. Multidimensional MDX EXECUTE against
the `Sales` cube must return exactly `Sales Amount` and `Quantity` for these
three Product members:

| Product member | Sales Amount | Quantity |
| --- | ---: | ---: |
| All Products | 85.00 | 12 |
| Widget | 25.00 | 5 |
| Gadget | 60.00 | 7 |

Structural XML validation checks all six raw cell values with Decimal arithmetic,
independently of tuple order and formatted values. This proves configured
catalog loading, JDBC connectivity, relational aggregation, and XMLA/MDX results.
`/health` remains an application-liveness check.

The configured verifier and `server/src/test/scripts/verify-container.sh` remain
independent: the latter separately verifies unconfigured `/health` HTTP 200 and
controlled `/xmla` HTTP 503 behavior using the default localhost:8080 mapping.
The disposable warehouse is test infrastructure, not production topology or the
Cubitus metadata architecture. Authentication, authorization, and TLS remain
outside this gate.

#!/usr/bin/env bash

set +x
set -euo pipefail
umask 077

fail() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }

test "$#" -eq 0 || fail 'This verifier takes no arguments.'
cd "$(dirname "${BASH_SOURCE[0]}")/../../../.."
for command in docker curl python3 rg cmp mktemp mkdir rm chmod cp sleep; do
  command -v "$command" >/dev/null || fail "Missing prerequisite: $command"
done
for file in compose.yaml compose.hello-world.yaml \
  server/src/test/scripts/verify-hello-world-response.py \
  server/src/test/resources/hello-world/{init.sql,HelloWorld.xml,discover-members.xml,execute-sales.xml,expected-results.json}; do
  test -s "$file" || fail "Missing required file: $file"
done
docker compose version >/dev/null
docker info >/dev/null
CUBITUS_HOST_PORT=$(python3 -B - <<'PY'
import os
import socket
requested = os.environ.get('CUBITUS_HOST_PORT')
if requested is not None and (not requested.isascii() or not requested.isdecimal()
                              or not 1 <= int(requested) <= 65535):
    raise SystemExit('CUBITUS_HOST_PORT must be an integer from 1 to 65535')
ports = [int(requested)] if requested is not None else range(18080, 18090)
for port in ports:
    with socket.socket() as listener:
        try:
            listener.bind(('127.0.0.1', port))
        except OSError:
            if requested is not None:
                raise SystemExit(f'Host port 127.0.0.1:{port} is already in use')
            continue
        print(port)
        break
else:
    raise SystemExit('No free localhost port in configured acceptance range 18080-18089')
PY
)
export CUBITUS_HOST_PORT

project="cubitus-hello-world-$$-$RANDOM"
[[ "$project" =~ ^cubitus-hello-world-[0-9]+-[0-9]+$ ]] || fail 'Invalid project name.'
tmp=$(mktemp -d /tmp/cubitus-hello-world.XXXXXXXX)
[[ "$tmp" =~ ^/tmp/cubitus-hello-world\.[[:alnum:]]{8}$ ]] && \
  test -d "$tmp" && test ! -L "$tmp" || fail 'Invalid temporary root.'
started=0
export HELLO_WORLD_DB_NAME=hello_world HELLO_WORLD_DB_USER=cubitus_test
export HELLO_WORLD_CONFIG_DIR="$tmp/config"

compose() {
  docker compose --project-name "$project" \
    -f compose.yaml -f compose.hello-world.yaml "$@"
}

# Every emitted diagnostic is filtered before it is captured or displayed.
redact() {
  python3 -u -c 'import os, sys
secret = os.environ.get("HELLO_WORLD_DB_PASSWORD", "")
for line in sys.stdin:
    sys.stdout.write(line.replace(secret, "[REDACTED]") if secret else line)'
}

cleanup() {
  local status=$? cleanup_failed=0 kind remaining
  trap - EXIT
  trap '' INT TERM
  set +e
  if (( status != 0 )); then
    printf 'Failure diagnostics for %s:\n' "$project" >&2
    if (( started )); then
      compose logs --no-color 2>&1 | redact > "$tmp/container.log"
    fi
    for diagnostic in "$tmp"/*.log "$tmp"/*-headers "$tmp"/*-body; do
      if test -f "$diagnostic"; then
        printf '%s:\n' "${diagnostic##*/}" >&2
        redact < "$diagnostic" >&2
      fi
    done
  fi
  if (( started )); then
    compose down --volumes --remove-orphans --timeout 20 2>&1 | redact
    if test "$?" -ne 0; then cleanup_failed=1; fi
    for kind in container network volume; do
      case "$kind" in
        container) remaining=$(docker ps -aq --filter "label=com.docker.compose.project=$project");;
        network) remaining=$(docker network ls -q --filter "label=com.docker.compose.project=$project");;
        volume) remaining=$(docker volume ls -q --filter "label=com.docker.compose.project=$project");;
      esac
      if test "$?" -ne 0 || test -n "$remaining"; then
        printf 'Cleanup failed: project %s resources remain or could not be checked.\n' "$kind" >&2
        cleanup_failed=1
      fi
    done
  fi
  # Only the validated mktemp root is ever removed; restore its config permissions first.
  if test -d "$tmp/config"; then chmod 0700 "$tmp/config" || cleanup_failed=1; fi
  rm -rf -- "$tmp" || cleanup_failed=1
  if test -e "$tmp" || test -L "$tmp"; then cleanup_failed=1; fi
  unset HELLO_WORLD_DB_PASSWORD
  if (( cleanup_failed )); then
    printf 'FAIL: checked teardown failed for %s.\n' "$project" >&2
    if (( status == 0 )); then status=1; fi
  elif (( status == 0 )); then
    printf 'PASS: configured XMLA OLAP flow; checked teardown removed %s and %s.\n' "$project" "$tmp"
  else
    printf 'Checked teardown removed %s and %s (status %s).\n' "$project" "$tmp" "$status" >&2
  fi
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

printf 'Configured acceptance project=%s temporary-root=%s\n' "$project" "$tmp"
HELLO_WORLD_DB_PASSWORD=$(python3 -B -c 'import secrets; print(secrets.token_hex(32))')
export HELLO_WORLD_DB_PASSWORD
mkdir "$tmp/config"
validator=server/src/test/scripts/verify-hello-world-response.py
fixtures=server/src/test/resources/hello-world
python3 -B "$validator" write-datasource "$tmp/config/datasources.xml"
cp "$fixtures/HelloWorld.xml" "$tmp/config/HelloWorld.xml"
chmod 0444 "$tmp/config/datasources.xml" "$tmp/config/HelloWorld.xml"
chmod 0555 "$tmp/config"

printf 'Building clean Cubitus image (--pull --no-cache).\n'
compose --progress plain build --pull --no-cache 2>&1 | redact > "$tmp/build.log"
printf 'Clean build PASS.\n'
started=1
compose up -d --wait --wait-timeout 90 2>&1 | redact > "$tmp/startup.log"
postgres_id=$(compose ps -q postgres)
cubitus_id=$(compose ps -q cubitus)
test -n "$postgres_id" && test -n "$cubitus_id"
test "$(docker inspect --format '{{.State.Health.Status}}' "$postgres_id")" = healthy
test "$(compose exec -T postgres psql -U "$HELLO_WORLD_DB_USER" -d "$HELLO_WORLD_DB_NAME" \
  -Atqc 'SELECT count(*) FROM dim_product')" = 2
printf 'PostgreSQL healthy; exact two-row seed query PASS.\n'
published=$(compose port cubitus 8080)
test "$published" = "127.0.0.1:$CUBITUS_HOST_PORT" || fail 'Unexpected authoritative Cubitus publication.'
endpoint="http://$published"
printf 'Cubitus verification endpoint: http://localhost:%s\n' "${published##*:}"

docker inspect --format '{{json .NetworkSettings.Ports}}' "$cubitus_id" \
  > "$tmp/cubitus-ports.json"
docker inspect --format '{{json .NetworkSettings.Ports}}' "$postgres_id" \
  > "$tmp/postgres-ports.json"
python3 -B - "$tmp" "$CUBITUS_HOST_PORT" <<'PY'
import json
import sys
from pathlib import Path
root = Path(sys.argv[1])
cubitus = json.loads((root / 'cubitus-ports.json').read_text())
postgres = json.loads((root / 'postgres-ports.json').read_text())
assert cubitus == {'8080/tcp': [{'HostIp': '127.0.0.1', 'HostPort': sys.argv[2]}]}, 'Unexpected Cubitus publication'
assert all(not bindings for bindings in postgres.values()), 'PostgreSQL has a published port'
PY
printf 'Publication PASS: Cubitus %s; PostgreSQL internal only.\n' "$published"
compose exec -T cubitus sh -c '
  set -eu
  jar=/usr/local/tomcat/webapps/ROOT/WEB-INF/lib/postgresql-42.7.14.jar
  test -r "$jar"
  test "$(find /usr/local/tomcat/webapps/ROOT/WEB-INF/lib -name "postgresql*.jar" -print)" = "$jar"
  test -r /opt/cubitus/config/datasources.xml
  test ! -w /opt/cubitus/config/datasources.xml
  test -r /opt/cubitus/config/HelloWorld.xml
  test ! -w /opt/cubitus/config/HelloWorld.xml
'
printf 'Runtime pgJDBC PASS: exactly postgresql-42.7.14.jar; config readable and read-only.\n'

ready=0
for ((attempt=1; attempt<=30; attempt++)); do
  if health_status=$(curl --silent --show-error --connect-timeout 2 --max-time 3 \
      --output "$tmp/health-body" --dump-header "$tmp/health-headers" \
      --write-out '%{http_code}' "$endpoint/health" 2> "$tmp/health-curl.log") && \
      test "$health_status" = 200; then
    ready=1
    break
  fi
  sleep 1
done
test "$ready" = 1 || fail '/health did not become HTTP 200 within 30 bounded attempts.'
printf '%s' OK > "$tmp/expected-health"
cmp "$tmp/expected-health" "$tmp/health-body"
rg -qi '^content-type:[[:space:]]*text/plain;[[:space:]]*charset=UTF-8[[:space:]]*\r?$' \
  "$tmp/health-headers"
printf '/health PASS: HTTP 200, exact OK, text/plain;charset=UTF-8.\n'

for operation in discover execute; do
  case "$operation" in
    discover) request=discover-members.xml;;
    execute) request=execute-sales.xml;;
  esac
  status=$(curl --silent --show-error --connect-timeout 2 --max-time 30 \
    --request POST --header 'Content-Type: text/xml; charset=UTF-8' \
    --data-binary "@$fixtures/$request" --output "$tmp/$operation-body" \
    --dump-header "$tmp/$operation-headers" --write-out '%{http_code}' \
    "$endpoint/xmla")
  test "$status" != 503 || fail 'Configured /xmla returned degraded HTTP 503.'
  test "$status" = 200 || fail "$operation returned HTTP $status."
  python3 -B "$validator" "$operation" "$tmp/$operation-body" "$fixtures/expected-results.json"
  printf '%s HTTP 200 and structural validation PASS.\n' "$operation"
done
printf 'Exact members Widget/Gadget; measures Sales Amount/Quantity; six Decimal cells 85/12, 25/5, 60/7 PASS.\n'

#!/usr/bin/env bash

set +x
set -euo pipefail
umask 077

fail() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }

hello_world_only=0
case "$#:$*" in
  0:) ;;
  1:--hello-world-only) hello_world_only=1 ;;
  *) fail 'Usage: verify-security.sh [--hello-world-only]' ;;
esac

cd "$(dirname "${BASH_SOURCE[0]}")/../../../.."
for command in docker curl python3 grep cmp mktemp mkdir rm chmod cp sleep timeout; do
  command -v "$command" >/dev/null || fail "Missing prerequisite: $command"
done
for file in compose.yaml compose.hello-world.yaml \
  server/src/test/scripts/verify-security-response.py \
  server/src/test/scripts/verify-hello-world-response.py \
  server/src/test/resources/hello-world/init.sql \
  server/src/test/resources/security/{HelloWorldSecurity.xml,expected-results.json,discover-provider-properties.xml,discover-provider-types.xml,discover-catalog-properties.xml,discover-catalog-properties-missing.xml,discover-members.xml,execute-sales.xml,execute-soap-credentials.xml,begin-session.xml,session-execute.xml,end-session.xml} \
  server/src/test/resources/security/keycloak/cubitus-realm.json; do
  test -s "$file" || fail "Missing required file: $file"
done
python3 -B - server/src/test/resources/security/HelloWorldSecurity.xml <<'PY'
import sys
import xml.etree.ElementTree as ET

root = ET.parse(sys.argv[1]).getroot()
for role in root.findall("Role"):
    children = [child.tag for child in role]
    grants = [index for index, tag in enumerate(children) if tag == "SchemaGrant"]
    members = [index for index, tag in enumerate(children) if tag == "RoleMember"]
    assert len(grants) == 1, f'{role.get("name")}: expected one SchemaGrant'
    assert members, f'{role.get("name")}: expected RoleMember fixtures'
    assert grants[0] < members[0], (
        f'{role.get("name")}: SchemaGrant must precede RoleMember for Mondrian parsing')
PY
docker compose version >/dev/null
docker info >/dev/null

read -r CUBITUS_HOST_PORT KEYCLOAK_HOST_PORT < <(python3 -B - <<'PY'
import os
import socket

def requested(name):
    value = os.environ.get(name)
    if value is None:
        return None
    if not value.isascii() or not value.isdecimal() or not 1 <= int(value) <= 65535:
        raise SystemExit(f'{name} must be an integer from 1 to 65535')
    return int(value)

def free(name, value, candidates, excluded):
    for port in ([value] if value is not None else candidates):
        if port in excluded:
            if value is not None:
                raise SystemExit(f'{name} duplicates another selected port')
            continue
        with socket.socket() as listener:
            try:
                listener.bind(('127.0.0.1', port))
            except OSError:
                if value is not None:
                    raise SystemExit(f'Host port 127.0.0.1:{port} is already in use')
                continue
            return port
    raise SystemExit(f'No free localhost port for {name}')

cubitus = free('CUBITUS_HOST_PORT', requested('CUBITUS_HOST_PORT'), range(18080, 18100), set())
keycloak = free('KEYCLOAK_HOST_PORT', requested('KEYCLOAK_HOST_PORT'), range(18081, 18120), {cubitus})
print(cubitus, keycloak)
PY
)
export CUBITUS_HOST_PORT KEYCLOAK_HOST_PORT

project="cubitus-security-$$-$RANDOM"
[[ "$project" =~ ^cubitus-security-[0-9]+-[0-9]+$ ]] || fail 'Invalid project name.'
tmp=$(mktemp -d /tmp/cubitus-security.XXXXXXXX)
[[ "$tmp" =~ ^/tmp/cubitus-security\.[[:alnum:]]{8}$ ]] && test -d "$tmp" && test ! -L "$tmp" \
  || fail 'Invalid temporary root.'
chmod 0700 "$tmp"
started=0
export HELLO_WORLD_DB_NAME=hello_world HELLO_WORLD_DB_USER=cubitus_test
export HELLO_WORLD_CONFIG_DIR="$tmp/config"

compose() {
  docker compose --project-name "$project" -f compose.yaml -f compose.hello-world.yaml "$@"
}

redact() {
  python3 -u -c 'import os, sys
from pathlib import Path
values = [os.environ.get(name, "") for name in (
    "HELLO_WORLD_DB_PASSWORD",
    "CUBITUS_TEST_SUBJECT_A_PASSWORD", "CUBITUS_TEST_SUBJECT_B_PASSWORD",
    "CUBITUS_TEST_SUBJECT_C_PASSWORD", "CUBITUS_TEST_SUBJECT_D_PASSWORD")]
root = Path(sys.argv[1])
for name in (
    "CUBITUS_METADATA_PASSWORD_FILE", "CUBITUS_KEYCLOAK_DB_PASSWORD_FILE",
    "CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE", "CUBITUS_BOOTSTRAP_PASSWORD_FILE",
    "CUBITUS_KEYCLOAK_DB_PASSWORD_REDACTION_FILE",
    "CUBITUS_KEYCLOAK_ADMIN_PASSWORD_REDACTION_FILE",
    "CUBITUS_TEST_SUBJECT_A_PASSWORD_FILE", "CUBITUS_TEST_SUBJECT_B_PASSWORD_FILE",
    "CUBITUS_TEST_SUBJECT_C_PASSWORD_FILE", "CUBITUS_TEST_SUBJECT_D_PASSWORD_FILE"):
    path = os.environ.get(name)
    if path:
        try:
            value = Path(path).read_text(encoding="utf-8").removesuffix("\n").removesuffix("\r")
        except (OSError, UnicodeError):
            continue
        if value:
            values.append(value)
for path in root.glob("token-*"):
    if not path.is_file() or path.name.endswith("-response.json"):
        continue
    try:
        value = path.read_text(encoding="utf-8").strip()
    except (OSError, UnicodeError):
        continue
    if value:
        values.append(value)
for line in sys.stdin:
    for value in values:
        if value:
            line = line.replace(value, "[REDACTED]")
    sys.stdout.write(line)' "$tmp"
}

cleanup() {
  local status=$? cleanup_failed=0 kind remaining command_status
  trap - EXIT
  trap '' INT TERM
  set +e
  if (( status != 0 )); then
    printf 'Failure diagnostics for %s:\n' "$project" >&2
    if (( started )); then
      timeout --foreground --signal=TERM --kill-after=10s 30s \
        docker compose --project-name "$project" -f compose.yaml -f compose.hello-world.yaml \
        --profile security logs --no-color 2>&1 | redact > "$tmp/container.log" \
        || cleanup_failed=1
    fi
    for diagnostic in "$tmp"/*.log "$tmp"/*-headers; do
      if test -f "$diagnostic"; then
        printf '%s:\n' "${diagnostic##*/}" >&2
        redact < "$diagnostic" >&2
      fi
    done
  fi
  if (( started )); then
    timeout --foreground --signal=TERM --kill-after=10s 60s \
      docker compose --project-name "$project" -f compose.yaml -f compose.hello-world.yaml \
      --profile security down --volumes --remove-orphans --timeout 20 2>&1 | redact \
      || cleanup_failed=1
    for kind in container network volume; do
      command_status=0
      case "$kind" in
        container) remaining=$(timeout --foreground --signal=TERM --kill-after=5s 15s \
          docker ps -aq --filter "label=com.docker.compose.project=$project") || command_status=$?;;
        network) remaining=$(timeout --foreground --signal=TERM --kill-after=5s 15s \
          docker network ls -q --filter "label=com.docker.compose.project=$project") || command_status=$?;;
        volume) remaining=$(timeout --foreground --signal=TERM --kill-after=5s 15s \
          docker volume ls -q --filter "label=com.docker.compose.project=$project") || command_status=$?;;
      esac
      if test "$command_status" -ne 0 || test -n "$remaining"; then
        printf 'Cleanup failed: project %s resources remain or could not be checked.\n' "$kind" >&2
        cleanup_failed=1
      fi
    done
  fi
  test ! -d "$tmp/config" || chmod 0700 "$tmp/config" || cleanup_failed=1
  rm -rf -- "$tmp" || cleanup_failed=1
  test ! -e "$tmp" && test ! -L "$tmp" || cleanup_failed=1
  unset HELLO_WORLD_DB_PASSWORD KC_BOOTSTRAP_ADMIN_PASSWORD \
    CUBITUS_TEST_SUBJECT_A_PASSWORD CUBITUS_TEST_SUBJECT_B_PASSWORD \
    CUBITUS_TEST_SUBJECT_C_PASSWORD CUBITUS_TEST_SUBJECT_D_PASSWORD \
    CUBITUS_METADATA_PASSWORD_FILE CUBITUS_KEYCLOAK_DB_PASSWORD_FILE \
    CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE CUBITUS_BOOTSTRAP_PASSWORD_FILE \
    CUBITUS_KEYCLOAK_DB_PASSWORD_REDACTION_FILE \
    CUBITUS_KEYCLOAK_ADMIN_PASSWORD_REDACTION_FILE \
    CUBITUS_TEST_SUBJECT_A_PASSWORD_FILE CUBITUS_TEST_SUBJECT_B_PASSWORD_FILE \
    CUBITUS_TEST_SUBJECT_C_PASSWORD_FILE CUBITUS_TEST_SUBJECT_D_PASSWORD_FILE
  if (( cleanup_failed )); then
    printf 'FAIL: checked teardown failed for %s.\n' "$project" >&2
    (( status != 0 )) || status=1
  elif (( status == 0 )); then
    printf 'PASS: checked teardown removed %s and %s.\n' "$project" "$tmp"
  else
    printf 'Checked teardown removed %s and %s (status %s).\n' "$project" "$tmp" "$status" >&2
  fi
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

random_secret() { python3 -B -c 'import secrets; print(secrets.token_urlsafe(32))'; }
HELLO_WORLD_DB_PASSWORD=$(random_secret)
KC_BOOTSTRAP_ADMIN_USERNAME=cubitus-bootstrap
CUBITUS_TEST_SUBJECT_A_PASSWORD=$(random_secret)
CUBITUS_TEST_SUBJECT_B_PASSWORD=$(random_secret)
CUBITUS_TEST_SUBJECT_C_PASSWORD=$(random_secret)
CUBITUS_TEST_SUBJECT_D_PASSWORD=$(random_secret)
export HELLO_WORLD_DB_PASSWORD KC_BOOTSTRAP_ADMIN_USERNAME \
  CUBITUS_TEST_SUBJECT_A_PASSWORD CUBITUS_TEST_SUBJECT_B_PASSWORD \
  CUBITUS_TEST_SUBJECT_C_PASSWORD CUBITUS_TEST_SUBJECT_D_PASSWORD

write_secret() {
  local variable="$1" file="$tmp/$2"
  if (( $# == 3 )); then
    printf '%s' "$3" > "$file"
  else
    random_secret > "$file"
  fi
  chmod 0600 "$file"
  export "$variable=$file"
}
write_secret CUBITUS_METADATA_PASSWORD_FILE metadata-password
write_secret CUBITUS_KEYCLOAK_DB_PASSWORD_FILE keycloak-db-password
write_secret CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE keycloak-admin-password
cp -- "$CUBITUS_KEYCLOAK_DB_PASSWORD_FILE" "$tmp/redaction-keycloak-db-password"
cp -- "$CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE" "$tmp/redaction-keycloak-admin-password"
chmod 0400 "$tmp"/redaction-keycloak-*-password
export CUBITUS_KEYCLOAK_DB_PASSWORD_REDACTION_FILE="$tmp/redaction-keycloak-db-password"
export CUBITUS_KEYCLOAK_ADMIN_PASSWORD_REDACTION_FILE="$tmp/redaction-keycloak-admin-password"
write_secret CUBITUS_BOOTSTRAP_PASSWORD_FILE bootstrap-user-password
write_secret CUBITUS_TEST_SUBJECT_A_PASSWORD_FILE subject-a-password "$CUBITUS_TEST_SUBJECT_A_PASSWORD"
write_secret CUBITUS_TEST_SUBJECT_B_PASSWORD_FILE subject-b-password "$CUBITUS_TEST_SUBJECT_B_PASSWORD"
write_secret CUBITUS_TEST_SUBJECT_C_PASSWORD_FILE subject-c-password "$CUBITUS_TEST_SUBJECT_C_PASSWORD"
write_secret CUBITUS_TEST_SUBJECT_D_PASSWORD_FILE subject-d-password "$CUBITUS_TEST_SUBJECT_D_PASSWORD"

validator=server/src/test/scripts/verify-security-response.py
fixtures=server/src/test/resources/security
mkdir "$tmp/config"
python3 -B server/src/test/scripts/verify-hello-world-response.py \
  write-datasource "$tmp/config/datasources.xml"
cp "$fixtures/HelloWorldSecurity.xml" "$tmp/config/HelloWorld.xml"
chmod 0444 "$tmp/config/datasources.xml" "$tmp/config/HelloWorld.xml"
chmod 0555 "$tmp/config"

printf 'Security acceptance project=%s temporary-root=%s\n' "$project" "$tmp"
printf 'Building clean Cubitus image (--pull --no-cache).\n'
compose --profile security --progress plain build --pull --no-cache cubitus \
  2>&1 | redact > "$tmp/build.log"
printf 'Clean build PASS.\n'
prepare_secret_for_uid() {
  docker run --rm --user 0 --label "org.cubitus.acceptance=$project" \
    --volume "$tmp:/secrets" --entrypoint sh cubitus-xmla-server:local \
    -c 'chown 1000:0 "$@" && chmod 0400 "$@"' sh "$@"
}
assert_secret_readable() {
  local file=$1
  docker run --rm --user 1000:0 --label "org.cubitus.acceptance=$project" \
    --volume "$file:/run/cubitus-secret:ro" --entrypoint /bin/bash \
    quay.io/keycloak/keycloak:26.8.2 -c 'test -r /run/cubitus-secret'
}
prepare_secret_for_uid /secrets/keycloak-db-password /secrets/keycloak-admin-password \
  /secrets/subject-a-password /secrets/subject-b-password \
  /secrets/subject-c-password /secrets/subject-d-password
for file in "$CUBITUS_KEYCLOAK_DB_PASSWORD_FILE" "$CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE" \
  "$CUBITUS_TEST_SUBJECT_A_PASSWORD_FILE" "$CUBITUS_TEST_SUBJECT_B_PASSWORD_FILE" \
  "$CUBITUS_TEST_SUBJECT_C_PASSWORD_FILE" "$CUBITUS_TEST_SUBJECT_D_PASSWORD_FILE"; do
  assert_secret_readable "$file"
done
test "$(stat -c '%a' "$tmp")" = 700
started=1
compose --profile security up -d --wait --wait-timeout 180 \
  postgres cubitus keycloak keycloak-postgres \
  2>&1 | redact > "$tmp/startup.log"

postgres_id=$(compose ps -q postgres)
cubitus_id=$(compose ps -q cubitus)
keycloak_id=$(compose --profile security ps -q keycloak)
test -n "$postgres_id" && test -n "$cubitus_id" && test -n "$keycloak_id"
test "$(docker inspect --format '{{.State.Health.Status}}' "$postgres_id")" = healthy
test "$(docker inspect --format '{{.State.Health.Status}}' "$keycloak_id")" = healthy
test "$(compose exec -T postgres psql -U "$HELLO_WORLD_DB_USER" -d "$HELLO_WORLD_DB_NAME" \
  -Atqc 'SELECT count(*) FROM dim_product')" = 2

cubitus_published=$(compose port cubitus 8080)
keycloak_published=$(compose --profile security port keycloak 8080)
test "$cubitus_published" = "127.0.0.1:$CUBITUS_HOST_PORT" || fail 'Unexpected Cubitus publication.'
test "$keycloak_published" = "127.0.0.1:$KEYCLOAK_HOST_PORT" || fail 'Unexpected Keycloak publication.'
endpoint="http://$cubitus_published"
keycloak_endpoint="http://$keycloak_published"
printf 'Cubitus verification endpoint: http://localhost:%s\n' "${cubitus_published##*:}"
printf 'Keycloak verification endpoint: http://localhost:%s\n' "${keycloak_published##*:}"

docker inspect --format '{{json .NetworkSettings.Ports}}' "$postgres_id" > "$tmp/postgres-ports.json"
docker inspect --format '{{json .NetworkSettings.Ports}}' "$keycloak_id" > "$tmp/keycloak-ports.json"
python3 -B - "$tmp" "$KEYCLOAK_HOST_PORT" <<'PY'
import json
import sys
from pathlib import Path
root = Path(sys.argv[1])
postgres = json.loads((root / 'postgres-ports.json').read_text())
keycloak = json.loads((root / 'keycloak-ports.json').read_text())
assert all(not bindings for bindings in postgres.values()), 'PostgreSQL has a published port'
assert keycloak.get('8080/tcp') == [{'HostIp': '127.0.0.1', 'HostPort': sys.argv[2]}]
assert not keycloak.get('9000/tcp'), 'Keycloak management port is published'
PY
printf 'Publication PASS: Cubitus and Keycloak localhost-only; PostgreSQL and management internal.\n'

compose exec -T cubitus sh -c '
  set -eu
  lib=/usr/local/tomcat/webapps/ROOT/WEB-INF/lib
  test -r "$lib/postgresql-42.7.14.jar"
  test "$(find "$lib" -maxdepth 1 -name "postgresql*.jar" -print)" = "$lib/postgresql-42.7.14.jar"
  test -r "$lib/nimbus-jose-jwt-10.10.jar"
  test "$(find "$lib" -maxdepth 1 -name "nimbus-jose-jwt*.jar" -print)" = "$lib/nimbus-jose-jwt-10.10.jar"
  test -r /usr/local/tomcat/webapps/ROOT/META-INF/licenses/NIMBUS-JOSE-JWT-APACHE-2.0-LICENSE.txt
  test -r /opt/cubitus/licenses/NIMBUS-JOSE-JWT-APACHE-2.0-LICENSE.txt
  test -r /opt/cubitus/config/datasources.xml && test ! -w /opt/cubitus/config/datasources.xml
  test -r /opt/cubitus/config/HelloWorld.xml && test ! -w /opt/cubitus/config/HelloWorld.xml
'
printf 'Runtime pgJDBC, Nimbus, licenses, and read-only configuration PASS.\n'

ready=0
for ((attempt=1; attempt<=30; attempt++)); do
  if health_status=$(curl --silent --show-error --connect-timeout 2 --max-time 3 \
      --output "$tmp/health-body" --dump-header "$tmp/health-headers" \
      --write-out '%{http_code}' "$endpoint/health" 2> "$tmp/health-curl.log") && \
      test "$health_status" = 200; then ready=1; break; fi
  sleep 1
done
test "$ready" = 1 || fail '/health did not become HTTP 200 within 30 bounded attempts.'
printf '%s' OK > "$tmp/expected-health"
cmp "$tmp/expected-health" "$tmp/health-body"
grep -Eqi '^content-type:[[:space:]]*text/plain;[[:space:]]*charset=UTF-8[[:space:]]*\r?$' \
  "$tmp/health-headers"
printf '/health PASS: public HTTP 200, exact OK.\n'

extract_token() {
  local subject=$1 username=$2 password_name=$3 password password_file response token_file
  password=${!password_name}
  password_file="$tmp/token-$subject-password"
  response="$tmp/token-$subject-response.json"
  token_file="$tmp/token-$subject"
  printf '%s' "$password" > "$password_file"
  chmod 0600 "$password_file"
  curl --silent --show-error --fail --connect-timeout 2 --max-time 15 \
    --request POST "$keycloak_endpoint/realms/cubitus/protocol/openid-connect/token" \
    --data-urlencode grant_type=password --data-urlencode client_id=cubitus \
    --data-urlencode "username=$username" --data-urlencode "password@$password_file" \
    --output "$response"
  password=
  python3 -B - "$response" "$token_file" <<'PY'
import json
import sys
from pathlib import Path
source, output = map(Path, sys.argv[1:])
document = json.loads(source.read_text(encoding='utf-8'))
token = document.get('access_token')
if not isinstance(token, str) or not token:
    raise SystemExit('Token response lacks access_token')
output.write_text(token, encoding='utf-8')
PY
  chmod 0600 "$response" "$token_file"
}

verify_redaction() {
  local token_file
  : > "$tmp/redaction-input"
  : > "$tmp/redaction-expected"
  printf '%s\n' "$HELLO_WORLD_DB_PASSWORD" >> "$tmp/redaction-input"
  printf '%s\n' '[REDACTED]' >> "$tmp/redaction-expected"
  for token_file in "$@"; do
    printf '%s\n' "$(< "$token_file")" >> "$tmp/redaction-input"
    printf '%s\n' '[REDACTED]' >> "$tmp/redaction-expected"
  done
  redact < "$tmp/redaction-input" > "$tmp/redaction-output"
  cmp "$tmp/redaction-expected" "$tmp/redaction-output" \
    || fail 'Secret/token redaction self-check failed.'
}

extract_token C subject-c CUBITUS_TEST_SUBJECT_C_PASSWORD
python3 -B "$validator" token-sub "$tmp/token-C" 33333333-3333-3333-3333-333333333333
if (( ! hello_world_only )); then
  extract_token A subject-a CUBITUS_TEST_SUBJECT_A_PASSWORD
  extract_token B subject-b CUBITUS_TEST_SUBJECT_B_PASSWORD
  extract_token D subject-d CUBITUS_TEST_SUBJECT_D_PASSWORD
  python3 -B "$validator" token-sub "$tmp/token-A" 11111111-1111-1111-1111-111111111111
  python3 -B "$validator" token-sub "$tmp/token-B" 22222222-2222-2222-2222-222222222222
  python3 -B "$validator" token-sub "$tmp/token-D" 44444444-4444-4444-4444-444444444444
fi
verify_redaction "$tmp/token-C"
printf 'Stable OIDC token subjects PASS.\n'

post_xmla() {
  local name=$1 fixture=$2 token_file=${3:-} authorization=() authorization_file
  if test -n "$token_file"; then
    authorization_file="$tmp/$name-authorization"
    printf 'Authorization: Bearer %s\n' "$(< "$token_file")" > "$authorization_file"
    chmod 0600 "$authorization_file"
    authorization=(--header "@$authorization_file")
  fi
  POST_STATUS=$(curl --silent --show-error --connect-timeout 2 --max-time 30 \
    --request POST --header 'Content-Type: text/xml; charset=UTF-8' "${authorization[@]}" \
    --data-binary "@$fixture" --output "$tmp/$name-body" --dump-header "$tmp/$name-headers" \
    --write-out '%{http_code}' "$endpoint/xmla")
}

for subject in C; do
  post_xmla "discover-$subject" "$fixtures/discover-members.xml" "$tmp/token-$subject"
  test "$POST_STATUS" = 200 || fail "Subject $subject discover returned HTTP $POST_STATUS."
  python3 -B "$validator" discover "$tmp/discover-$subject-body" "$fixtures/expected-results.json" "$subject"
  python3 -B "$validator" discover-ordinals "$tmp/discover-$subject-body" \
    "$fixtures/expected-results.json" "$subject" > "$tmp/discover-$subject-ordinals"
  post_xmla "discover-$subject-repeat" "$fixtures/discover-members.xml" "$tmp/token-$subject"
  test "$POST_STATUS" = 200 || fail "Subject $subject repeated discover returned HTTP $POST_STATUS."
  python3 -B "$validator" discover-ordinals "$tmp/discover-$subject-repeat-body" \
    "$fixtures/expected-results.json" "$subject" > "$tmp/discover-$subject-repeat-ordinals"
  cmp "$tmp/discover-$subject-ordinals" "$tmp/discover-$subject-repeat-ordinals"
  post_xmla "execute-$subject" "$fixtures/execute-sales.xml" "$tmp/token-$subject"
  test "$POST_STATUS" = 200 || fail "Subject $subject execute returned HTTP $POST_STATUS."
  python3 -B "$validator" execute "$tmp/execute-$subject-body" "$fixtures/expected-results.json" "$subject"
done
printf 'Subject C union PASS: Widget/Gadget and exact 85.00/12 totals.\n'

if (( hello_world_only )); then
  printf 'PASS: Hello-World compatibility mode completed with authenticated subject C.\n'
  exit 0
fi

for fixture in discover-provider-properties.xml execute-sales.xml; do
  name="unauth-${fixture%.xml}"
  post_xmla "$name" "$fixtures/$fixture"
  test "$POST_STATUS" = 401 || fail "$name returned HTTP $POST_STATUS instead of 401."
  grep -Eqi '^www-authenticate:[[:space:]]*Bearer[[:space:]]*\r?$' "$tmp/$name-headers"
done
printf 'Missing bearer Discover/Execute PASS: HTTP 401 + Bearer challenge.\n'

printf '%s' malformed.token.value > "$tmp/token-invalid"
post_xmla invalid-bearer "$fixtures/discover-provider-properties.xml" "$tmp/token-invalid"
test "$POST_STATUS" = 401
grep -Eqi '^www-authenticate:[[:space:]]*Bearer[[:space:]]*\r?$' "$tmp/invalid-bearer-headers"
python3 -B - "$tmp/token-C" "$tmp/token-bad-signature" <<'PY'
import base64
import sys
from pathlib import Path

parts = Path(sys.argv[1]).read_text(encoding='utf-8').strip().split('.')
signature = bytearray(base64.urlsafe_b64decode(parts[2] + '=' * (-len(parts[2]) % 4)))
if not signature:
    raise SystemExit('Token signature is empty')
signature[-1] ^= 1
parts[2] = base64.urlsafe_b64encode(signature).decode().rstrip('=')
Path(sys.argv[2]).write_text('.'.join(parts), encoding='utf-8')
PY
post_xmla bad-signature "$fixtures/discover-provider-properties.xml" "$tmp/token-bad-signature"
test "$POST_STATUS" = 401 || fail "bad-signature bearer returned HTTP $POST_STATUS instead of 401."
grep -Eqi '^www-authenticate:[[:space:]]*Bearer[[:space:]]*\r?$' "$tmp/bad-signature-headers"
verify_redaction "$tmp/token-C" "$tmp/token-invalid" "$tmp/token-bad-signature"
printf 'Malformed and explicitly signature-tampered bearer cases PASS: HTTP 401.\n'
printf 'Expiry, issuer, audience, nbf, algorithm, and bad-signature isolation remains covered by unit tests.\n'

for operation in properties types; do
  post_xmla "provider-$operation" "$fixtures/discover-provider-$operation.xml" "$tmp/token-D"
  test "$POST_STATUS" = 200 || fail "Provider $operation returned HTTP $POST_STATUS."
  python3 -B "$validator" provider "$tmp/provider-$operation-body" "$operation"
done
printf 'Subject D provider-global metadata PASS.\n'

post_xmla d-catalog "$fixtures/discover-catalog-properties.xml" "$tmp/token-D"
test "$POST_STATUS" = 403
python3 -B "$validator" fault "$tmp/d-catalog-body" access-denied
post_xmla d-discover "$fixtures/discover-members.xml" "$tmp/token-D"
test "$POST_STATUS" = 403 || fail "Subject D discover returned HTTP $POST_STATUS."
python3 -B "$validator" fault "$tmp/d-discover-body" access-denied
post_xmla d-execute "$fixtures/execute-sales.xml" "$tmp/token-D"
test "$POST_STATUS" = 403 || fail "Subject D execute returned HTTP $POST_STATUS."
python3 -B "$validator" fault "$tmp/d-execute-body" access-denied
printf 'Subject D catalog/data denial PASS: HTTP 403 + access-denied SOAP faults.\n'

post_xmla catalog-missing "$fixtures/discover-catalog-properties-missing.xml" "$tmp/token-D"
test "$POST_STATUS" = 200
python3 -B "$validator" fault "$tmp/catalog-missing-body" bad-restrictions
python3 -B - "$fixtures/discover-catalog-properties.xml" "$tmp/catalog-unknown.xml" "$tmp/catalog-conflict.xml" <<'PY'
import sys
from pathlib import Path
source = Path(sys.argv[1]).read_text(encoding='utf-8')
unknown = source.replace(
    '<CATALOG_NAME>HelloWorld</CATALOG_NAME>',
    '<CATALOG_NAME>Unknown</CATALOG_NAME>').replace(
    '<Catalog>HelloWorld</Catalog>', '<Catalog>Unknown</Catalog>')
Path(sys.argv[2]).write_text(unknown, encoding='utf-8')
Path(sys.argv[3]).write_text(source.replace('<Catalog>HelloWorld</Catalog>', '<Catalog>Other</Catalog>'), encoding='utf-8')
PY
for kind in unknown conflict; do
  post_xmla "catalog-$kind" "$tmp/catalog-$kind.xml" "$tmp/token-D"
  test "$POST_STATUS" = 200
  if test "$kind" = unknown; then
    python3 -B "$validator" fault "$tmp/catalog-$kind-body" unknown-catalog
  else
    python3 -B "$validator" fault "$tmp/catalog-$kind-body" bad-restrictions
  fi
done
printf 'Malformed catalog restrictions PASS: XMLA protocol faults, never 401/403.\n'

for subject in A B; do
  post_xmla "discover-$subject" "$fixtures/discover-members.xml" "$tmp/token-$subject"
  test "$POST_STATUS" = 200
  python3 -B "$validator" discover "$tmp/discover-$subject-body" "$fixtures/expected-results.json" "$subject"
  python3 -B "$validator" discover-ordinals "$tmp/discover-$subject-body" \
    "$fixtures/expected-results.json" "$subject" > "$tmp/discover-$subject-ordinals"
  post_xmla "discover-$subject-repeat" "$fixtures/discover-members.xml" "$tmp/token-$subject"
  test "$POST_STATUS" = 200
  python3 -B "$validator" discover-ordinals "$tmp/discover-$subject-repeat-body" \
    "$fixtures/expected-results.json" "$subject" > "$tmp/discover-$subject-repeat-ordinals"
  cmp "$tmp/discover-$subject-ordinals" "$tmp/discover-$subject-repeat-ordinals"
  post_xmla "execute-$subject" "$fixtures/execute-sales.xml" "$tmp/token-$subject"
  test "$POST_STATUS" = 200
  python3 -B "$validator" execute "$tmp/execute-$subject-body" "$fixtures/expected-results.json" "$subject"
done
printf 'Restricted OLAP PASS: A Widget 25.00/5; B Gadget 60.00/7.\n'

post_xmla soap-credentials "$fixtures/execute-soap-credentials.xml" "$tmp/token-C"
test "$POST_STATUS" = 200
python3 -B "$validator" fault "$tmp/soap-credentials-body" soap-credentials
python3 -B - "$fixtures/execute-sales.xml" "$tmp/execute-role.xml" <<'PY'
import sys
from pathlib import Path
source = Path(sys.argv[1]).read_text(encoding='utf-8')
Path(sys.argv[2]).write_text(source.replace('</PropertyList>', '<Roles>GadgetAccess</Roles></PropertyList>'), encoding='utf-8')
PY
post_xmla role-selection "$tmp/execute-role.xml" "$tmp/token-A"
test "$POST_STATUS" = 200
python3 -B "$validator" execute "$tmp/role-selection-body" "$fixtures/expected-results.json" A
printf 'SOAP credentials rejected; client Roles property cannot expand Subject A access.\n'

post_xmla begin-session "$fixtures/begin-session.xml" "$tmp/token-C"
test "$POST_STATUS" = 200
session_id=$(python3 -B "$validator" session-header "$tmp/begin-session-body")
python3 -B - "$fixtures/session-execute.xml" "$fixtures/end-session.xml" "$tmp" "$session_id" <<'PY'
import sys
from pathlib import Path
execute, end, root, session = sys.argv[1:]
for source, output in ((execute, 'session-execute.xml'), (end, 'end-session.xml')):
    text = Path(source).read_text(encoding='utf-8').replace('__SESSION_ID__', session)
    Path(root, output).write_text(text, encoding='utf-8')
PY
python3 -B - "$tmp/session-execute.xml" "$tmp/session-unknown.xml" "$session_id" <<'PY'
import sys
from pathlib import Path
source = Path(sys.argv[1]).read_text(encoding='utf-8')
Path(sys.argv[2]).write_text(source.replace(sys.argv[3], 'unknown-session-id'), encoding='utf-8')
PY
post_xmla session-unknown "$tmp/session-unknown.xml" "$tmp/token-C"
test "$POST_STATUS" = 200
python3 -B "$validator" fault "$tmp/session-unknown-body" bad-session
post_xmla session-subject-a "$tmp/session-execute.xml" "$tmp/token-A"
test "$POST_STATUS" = 200
python3 -B "$validator" execute "$tmp/session-subject-a-body" "$fixtures/expected-results.json" A
post_xmla session-execute "$tmp/session-execute.xml" "$tmp/token-C"
test "$POST_STATUS" = 200
python3 -B "$validator" execute "$tmp/session-execute-body" "$fixtures/expected-results.json" C
post_xmla session-no-bearer "$tmp/session-execute.xml"
test "$POST_STATUS" = 401
post_xmla end-session "$tmp/end-session.xml" "$tmp/token-C"
test "$POST_STATUS" = 200
python3 -B "$validator" provider "$tmp/end-session-body" properties
post_xmla session-reused "$tmp/session-execute.xml" "$tmp/token-C"
test "$POST_STATUS" = 200
python3 -B "$validator" fault "$tmp/session-reused-body" bad-session
printf 'Bearer-authenticated BeginSession/Session/EndSession PASS; unknown/reused IDs fault; missing bearer denied; roles derive afresh.\n'

degraded_override="$tmp/compose.degraded.yaml"
printf '%s\n' \
  'services:' \
  '  cubitus:' \
  '    environment:' \
  '      CUBITUS_DATASOURCES: /opt/cubitus/config/missing-datasources.xml' \
  '    volumes: !override []' > "$degraded_override"
timeout --foreground --signal=TERM --kill-after=10s 60s \
  docker compose --project-name "$project" -f compose.yaml -f compose.hello-world.yaml \
  --profile security -f "$degraded_override" up -d --force-recreate --no-deps cubitus \
  2>&1 | redact > "$tmp/degraded-startup.log"
degraded_ready=0
for ((attempt=1; attempt<=30; attempt++)); do
  if degraded_health_status=$(curl --silent --show-error --connect-timeout 2 --max-time 3 \
      --output "$tmp/degraded-health" --dump-header "$tmp/degraded-health-headers" \
      --write-out '%{http_code}' "$endpoint/health" 2> "$tmp/degraded-health-curl.log") && \
      test "$degraded_health_status" = 200 && \
      cmp "$tmp/expected-health" "$tmp/degraded-health" && \
      grep -Eqi '^content-type:[[:space:]]*text/plain;[[:space:]]*charset=UTF-8[[:space:]]*\r?$' \
        "$tmp/degraded-health-headers"; then
    degraded_ready=1
    break
  fi
  sleep 1
done
test "$degraded_ready" = 1 \
  || fail 'Degraded /health did not become exact HTTP 200/OK within 30 bounded attempts.'
post_xmla degraded "$fixtures/discover-provider-properties.xml" "$tmp/token-C"
test "$POST_STATUS" = 503 || fail "Degraded XMLA returned HTTP $POST_STATUS instead of 503."
printf '%s' 'Cubitus XMLA service is unavailable: datasource configuration is missing or unreadable.' \
  > "$tmp/expected-degraded"
cmp "$tmp/expected-degraded" "$tmp/degraded-body"
grep -Eqi '^content-type:[[:space:]]*text/plain;[[:space:]]*charset=UTF-8[[:space:]]*\r?$' \
  "$tmp/degraded-headers"
timeout --foreground --signal=TERM --kill-after=10s 60s \
  docker compose --project-name "$project" -f compose.yaml -f compose.hello-world.yaml \
  --profile security up -d --force-recreate --no-deps cubitus \
  2>&1 | redact > "$tmp/restored-startup.log"
for ((attempt=1; attempt<=30; attempt++)); do
  post_xmla restored "$fixtures/execute-sales.xml" "$tmp/token-C" && test "$POST_STATUS" = 200 && break
  sleep 1
done
test "$POST_STATUS" = 200
python3 -B "$validator" execute "$tmp/restored-body" "$fixtures/expected-results.json" C
printf 'Authenticated degraded mode PASS: public health 200, valid bearer XMLA 503, configured restore PASS.\n'

timeout --foreground --signal=TERM --kill-after=10s 40s \
  docker compose --project-name "$project" -f compose.yaml -f compose.hello-world.yaml \
  --profile security stop --timeout 20 keycloak 2>&1 | redact > "$tmp/keycloak-stop.log"
test "$(curl --silent --show-error --connect-timeout 2 --max-time 5 --output "$tmp/outage-health" --write-out '%{http_code}' "$endpoint/health")" = 200
post_xmla cached-key "$fixtures/execute-sales.xml" "$tmp/token-C"
test "$POST_STATUS" = 200
python3 -B "$validator" execute "$tmp/cached-key-body" "$fixtures/expected-results.json" C
python3 -B - "$tmp/token-C" "$tmp/token-unknown-kid" <<'PY'
import base64
import json
import sys
from pathlib import Path
parts = Path(sys.argv[1]).read_text(encoding='utf-8').strip().split('.')
header = json.loads(base64.urlsafe_b64decode(parts[0] + '=' * (-len(parts[0]) % 4)))
header['kid'] = 'unknown-cubitus-acceptance-key'
parts[0] = base64.urlsafe_b64encode(json.dumps(header, separators=(',', ':')).encode()).decode().rstrip('=')
Path(sys.argv[2]).write_text('.'.join(parts), encoding='utf-8')
PY
post_xmla unknown-kid "$fixtures/discover-provider-properties.xml" "$tmp/token-unknown-kid"
test "$POST_STATUS" = 401
printf 'JWK outage PASS: health 200, cached known key executes, unknown kid fails closed 401.\n'
printf 'PASS: end-to-end XMLA security acceptance completed.\n'

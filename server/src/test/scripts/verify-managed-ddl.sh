#!/usr/bin/env bash

set +x
set -euo pipefail
umask 077

fail() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }

cd "$(dirname "${BASH_SOURCE[0]}")/../../../.."
for command in docker curl python3 grep cmp mktemp mkdir rm chmod sleep timeout base64 sed stat seq; do
  command -v "$command" >/dev/null || fail "Missing prerequisite: $command"
done
for file in compose.yaml compose.managed-acceptance.yaml \
  server/src/test/scripts/verify-managed-ddl-response.py \
  server/src/test/scripts/verify-security-response.py \
  server/src/test/resources/managed/{init.sql,create-empty-database.xml,create-full-database.xml.template,create-offline-database.xml,create-offline-datasource.xml.template,discover-metadata.xml.template,discover-members.xml,execute-sales.xml,alter-database.xml,alter-create-database.xml,delete-database.xml,unsupported-process.xml,unsupported-named-query.xml,unsupported-dynamic-security.xml,expected-results.json} \
  server/src/test/resources/security/{begin-session.xml,session-execute.xml,end-session.xml,discover-provider-properties.xml,discover-provider-types.xml,expected-results.json}; do
  test -s "$file" || fail "Missing required file: $file"
done

docker compose version >/dev/null
docker info >/dev/null

read -r CUBITUS_HOST_PORT KEYCLOAK_HOST_PORT < <(python3 -B - <<'PY'
import os, socket
def requested(name):
    value = os.environ.get(name)
    if value is None: return None
    if not value.isascii() or not value.isdecimal() or not 1 <= int(value) <= 65535:
        raise SystemExit(f'{name} must be an integer from 1 to 65535')
    return int(value)
def free(name, value, candidates, excluded):
    for port in ([value] if value is not None else candidates):
        if port in excluded:
            if value is not None: raise SystemExit(f'{name} duplicates another selected port')
            continue
        with socket.socket() as listener:
            try: listener.bind(('127.0.0.1', port))
            except OSError:
                if value is not None: raise SystemExit(f'Host port 127.0.0.1:{port} is already in use')
                continue
            return port
    raise SystemExit(f'No free localhost port for {name}')
cubitus = free('CUBITUS_HOST_PORT', requested('CUBITUS_HOST_PORT'), range(18120, 18160), set())
keycloak = free('KEYCLOAK_HOST_PORT', requested('KEYCLOAK_HOST_PORT'), range(18161, 18200), {cubitus})
print(cubitus, keycloak)
PY
)
export CUBITUS_HOST_PORT KEYCLOAK_HOST_PORT

project="cubitus-managed-$$-$RANDOM"
[[ "$project" =~ ^cubitus-managed-[0-9]+-[0-9]+$ ]] || fail 'Invalid project name.'
tmp=$(mktemp -d /tmp/cubitus-managed.XXXXXXXX)
[[ "$tmp" =~ ^/tmp/cubitus-managed\.[[:alnum:]]{8}$ ]] && test -d "$tmp" && test ! -L "$tmp" \
  || fail 'Invalid temporary root.'
chmod 0700 "$tmp"
started=0

compose() { docker compose --project-name "$project" -f compose.yaml -f compose.managed-acceptance.yaml --profile security "$@"; }

redact() {
  python3 -u -c 'import json, os, sys
from pathlib import Path
root = Path(sys.argv[1]); values=[]
for path in root.iterdir():
    if path.is_file() and ("password" in path.name or "master-key" in path.name or path.name.startswith("token-")):
        try: value=path.read_text(encoding="utf-8").strip()
        except (OSError,UnicodeError): continue
        if value:
            values.append(value)
            if path.name.endswith("-response.json"):
                try:
                    token=json.loads(value).get("access_token")
                    if token: values.append(token)
                except (json.JSONDecodeError,AttributeError): pass
for line in sys.stdin:
    for value in values: line=line.replace(value,"[REDACTED]")
    sys.stdout.write(line)' "$tmp"
}

cleanup() {
  local status=$? cleanup_failed=0 remaining kind acceptance_containers
  trap - EXIT; trap '' INT TERM; set +e
  if (( status != 0 && started )); then
    timeout --foreground --signal=TERM --kill-after=10s 30s \
      docker compose --project-name "$project" -f compose.yaml -f compose.managed-acceptance.yaml \
      --profile security logs --no-color \
      2>&1 | redact > "$tmp/container.log" || cleanup_failed=1
    redact < "$tmp/container.log" >&2
    timeout --foreground --signal=TERM --kill-after=10s 30s \
      docker compose --project-name "$project" -f compose.yaml -f compose.managed-acceptance.yaml \
      --profile security exec -T cubitus sh -c \
      'for log in /usr/local/tomcat/logs/localhost.*.log; do if test -f "$log"; then cat "$log"; fi; done' \
      2>&1 | redact >&2
  fi
  if (( started )); then
    timeout --foreground --signal=TERM --kill-after=10s 90s \
      docker compose --project-name "$project" -f compose.yaml -f compose.managed-acceptance.yaml \
      --profile security down --volumes --remove-orphans --timeout 20 \
      2>&1 | redact || cleanup_failed=1
    for kind in container network volume; do
      case "$kind" in
        container) remaining=$(docker ps -aq --filter "label=com.docker.compose.project=$project") || cleanup_failed=1 ;;
        network) remaining=$(docker network ls -q --filter "label=com.docker.compose.project=$project") || cleanup_failed=1 ;;
        volume) remaining=$(docker volume ls -q --filter "label=com.docker.compose.project=$project") || cleanup_failed=1 ;;
      esac
      test -z "$remaining" || cleanup_failed=1
    done
  fi
  if acceptance_containers=$(docker ps -aq --filter "label=org.cubitus.acceptance=$project"); then
    if test -n "$acceptance_containers"; then
      docker rm -f -- $acceptance_containers >/dev/null 2>&1 || cleanup_failed=1
    fi
  else
    cleanup_failed=1
  fi
  remaining=$(docker ps -aq --filter "label=org.cubitus.acceptance=$project") || cleanup_failed=1
  test -z "$remaining" || cleanup_failed=1
  rm -rf -- "$tmp" || cleanup_failed=1
  test ! -e "$tmp" && test ! -L "$tmp" || cleanup_failed=1
  if (( cleanup_failed )); then
    printf 'FAIL: checked teardown failed for %s.\n' "$project" >&2
    (( status != 0 )) || status=1
  elif (( status == 0 )); then
    printf 'PASS: checked teardown removed %s and %s.\n' "$project" "$tmp"
  fi
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

random_secret() { python3 -B -c 'import secrets; print(secrets.token_urlsafe(32))'; }
write_secret() {
  local variable=$1 name=$2 value=${3:-}
  test -n "$value" || value=$(random_secret)
  printf '%s' "$value" > "$tmp/$name"
  cp -- "$tmp/$name" "$tmp/redaction-$name"
  chmod 0600 "$tmp/$name"
  chmod 0400 "$tmp/redaction-$name"
  export "$variable=$tmp/$name"
}

KC_BOOTSTRAP_ADMIN_USERNAME=cubitus-bootstrap
export KC_BOOTSTRAP_ADMIN_USERNAME
write_secret CUBITUS_METADATA_PASSWORD_FILE metadata-password
write_secret CUBITUS_METADATA_MASTER_KEY_FILE metadata-master-key "v1:$(python3 -B -c 'import base64,secrets; print(base64.b64encode(secrets.token_bytes(32)).decode())')"
chmod 0400 "$CUBITUS_METADATA_MASTER_KEY_FILE"
write_secret CUBITUS_KEYCLOAK_DB_PASSWORD_FILE keycloak-db-password
write_secret CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE keycloak-admin-password
cp -- "$CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE" "$tmp/keycloak-admin-password-cubitus"
chmod 0600 "$tmp/keycloak-admin-password-cubitus"
export CUBITUS_KEYCLOAK_ADMIN_CUBITUS_PASSWORD_FILE="$tmp/keycloak-admin-password-cubitus"
write_secret CUBITUS_BOOTSTRAP_PASSWORD_FILE bootstrap-user-password
write_secret CUBITUS_TEST_SUBJECT_A_PASSWORD_FILE subject-a-password
write_secret CUBITUS_TEST_SUBJECT_B_PASSWORD_FILE subject-b-password
write_secret CUBITUS_TEST_SUBJECT_C_PASSWORD_FILE subject-c-password
write_secret CUBITUS_TEST_SUBJECT_D_PASSWORD_FILE subject-d-password
write_secret CUBITUS_MANAGED_WAREHOUSE_PASSWORD_FILE managed-warehouse-password
write_secret CUBITUS_OFFLINE_SOURCE_PASSWORD_FILE offline-source-password
export CUBITUS_BOOTSTRAP_TOKEN_PASSWORD_FILE="$tmp/redaction-bootstrap-user-password"
export CUBITUS_KEYCLOAK_ADMIN_TOKEN_PASSWORD_FILE="$tmp/redaction-keycloak-admin-password"
export CUBITUS_TEST_SUBJECT_A_TOKEN_PASSWORD_FILE="$tmp/redaction-subject-a-password"
export CUBITUS_TEST_SUBJECT_B_TOKEN_PASSWORD_FILE="$tmp/redaction-subject-b-password"
export CUBITUS_TEST_SUBJECT_C_TOKEN_PASSWORD_FILE="$tmp/redaction-subject-c-password"
export CUBITUS_TEST_SUBJECT_D_TOKEN_PASSWORD_FILE="$tmp/redaction-subject-d-password"

fixtures=server/src/test/resources/managed
validator=server/src/test/scripts/verify-managed-ddl-response.py
security_validator=server/src/test/scripts/verify-security-response.py

printf 'Managed DDL acceptance project=%s temporary-root=%s\n' "$project" "$tmp"
python3 -B server/src/test/scripts/test_verify_managed_ddl_response.py
python3 -B server/src/test/scripts/test_verify_managed_ddl_generator.py
python3 -B server/src/test/scripts/test_verify_managed_cleanup.py
compose config --format json > "$tmp/compose.json"
python3 -B - "$tmp/compose.json" <<'PY'
import json,sys
d=json.load(open(sys.argv[1])); s=d['services']
assert set(s)=={'cubitus','metadata-postgres','keycloak','keycloak-postgres','managed-warehouse'}
assert not s['managed-warehouse'].get('ports')
assert not s['metadata-postgres'].get('ports')
assert not s['keycloak-postgres'].get('ports')
assert s['managed-warehouse']['image']=='postgres:17.11-alpine3.24'
PY

printf 'Building clean Cubitus image (--pull --no-cache).\n'
compose --progress plain build --pull --no-cache cubitus 2>&1 | redact > "$tmp/build.log"
printf 'Clean build PASS.\n'

# Bind-mounted files retain host ownership. Give each disposable copy only to
# the runtime UID that consumes it, then prove readability with canonical images.
prepare_secret_for_uid() {
  local owner=$1; shift
  docker run --rm --user 0 --label "org.cubitus.acceptance=$project" \
    --volume "$tmp:/secrets" --entrypoint sh cubitus-xmla-server:local \
    -c 'owner=$1; shift; chown "$owner" "$@" && chmod 0400 "$@"' sh "$owner" "$@"
}
assert_secret_readable() {
  local image=$1 user=$2 entrypoint=$3 file=$4
  docker run --rm --user "$user" --label "org.cubitus.acceptance=$project" \
    --volume "$file:/run/cubitus-secret:ro" --entrypoint "$entrypoint" "$image" \
    -c 'test -r /run/cubitus-secret'
}
prepare_secret_for_uid 1000:0 \
  /secrets/keycloak-db-password /secrets/keycloak-admin-password \
  /secrets/subject-a-password /secrets/subject-b-password \
  /secrets/subject-c-password /secrets/subject-d-password
prepare_secret_for_uid 10001:10001 \
  /secrets/metadata-password /secrets/metadata-master-key \
  /secrets/bootstrap-user-password /secrets/keycloak-admin-password-cubitus
for file in "$CUBITUS_KEYCLOAK_DB_PASSWORD_FILE" "$CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE" \
  "$CUBITUS_TEST_SUBJECT_A_PASSWORD_FILE" "$CUBITUS_TEST_SUBJECT_B_PASSWORD_FILE" \
  "$CUBITUS_TEST_SUBJECT_C_PASSWORD_FILE" "$CUBITUS_TEST_SUBJECT_D_PASSWORD_FILE"; do
  assert_secret_readable quay.io/keycloak/keycloak:26.8.2 1000:0 /bin/bash "$file"
done
for file in "$CUBITUS_METADATA_PASSWORD_FILE" "$CUBITUS_METADATA_MASTER_KEY_FILE" \
  "$CUBITUS_BOOTSTRAP_PASSWORD_FILE" "$CUBITUS_KEYCLOAK_ADMIN_CUBITUS_PASSWORD_FILE"; do
  assert_secret_readable cubitus-xmla-server:local 10001:10001 sh "$file"
done
test "$(stat -c '%u:%a' "$CUBITUS_METADATA_MASTER_KEY_FILE")" = '10001:400'
test "$(stat -c '%a' "$tmp")" = '700'

started=1
compose up -d --wait --wait-timeout 240 2>&1 | redact > "$tmp/startup.log"
for service in metadata-postgres managed-warehouse keycloak keycloak-postgres; do
  id=$(compose ps -q "$service"); test -n "$id"
  test "$(docker inspect --format '{{.State.Health.Status}}' "$id")" = healthy
done
cubitus_id=$(compose ps -q cubitus); test -n "$cubitus_id"
cubitus_published=$(compose port cubitus 8080)
keycloak_published=$(compose port keycloak 8080)
test "$cubitus_published" = "127.0.0.1:$CUBITUS_HOST_PORT"
test "$keycloak_published" = "127.0.0.1:$KEYCLOAK_HOST_PORT"
endpoint="http://$cubitus_published"; keycloak_endpoint="http://$keycloak_published"
printf 'Cubitus verification endpoint: http://localhost:%s\n' "${cubitus_published##*:}"
printf 'Keycloak verification endpoint: http://localhost:%s\n' "${keycloak_published##*:}"
printf '%s' OK > "$tmp/expected-health"
ready=0
for ((attempt=1; attempt<=30; attempt++)); do
  if health_status=$(curl --silent --show-error --connect-timeout 2 --max-time 3 \
      --output "$tmp/health-body" --write-out '%{http_code}' "$endpoint/health" \
      2> "$tmp/health-curl.log") && test "$health_status" = 200 && \
      cmp "$tmp/expected-health" "$tmp/health-body" >/dev/null; then
    ready=1
    break
  fi
  sleep 1
done
test "$ready" = 1 || fail '/health did not become HTTP 200 within 30 bounded attempts.'
cmp "$tmp/expected-health" "$tmp/health-body"
compose exec -T cubitus sh -c 'test "$(id -u)" = 10001; test -r /run/secrets/metadata-master-key; test "$(stat -c "%a" /run/secrets/metadata-master-key)" = 400'
printf 'Managed topology PASS: health, internal databases, strict master-key readability.\n'

extract_token() {
  local label=$1 username=$2 password_file=$3
  local response="$tmp/token-$label-response.json" token="$tmp/token-$label" code
  code=$(curl --silent --show-error --connect-timeout 2 --max-time 20 --output "$response" --write-out '%{http_code}' \
    --request POST "$keycloak_endpoint/realms/cubitus/protocol/openid-connect/token" \
    --data-urlencode grant_type=password --data-urlencode client_id=cubitus \
    --data-urlencode "username=$username" --data-urlencode "password@$password_file")
  test "$code" = 200 || fail "Token acquisition for $label returned HTTP $code"
  python3 -B - "$response" "$token" <<'PY'
import json,sys
d=json.load(open(sys.argv[1])); t=d.get('access_token'); assert isinstance(t,str) and t
open(sys.argv[2],'w').write(t)
PY
  chmod 0600 "$token"
}
# Raw password grants do not perform Keycloak's first-login profile prompts.
# Complete only this disposable account's profile after Cubitus has persisted it.
complete_bootstrap_test_profile() {
  local code subject before after issuer
  issuer=$(python3 -B - "$tmp/compose.json" "$KEYCLOAK_HOST_PORT" <<'PY'
import json,sys
issuer=json.load(open(sys.argv[1]))['services']['cubitus']['environment']['CUBITUS_OIDC_ISSUER']
assert issuer == 'http://localhost:'+sys.argv[2]+'/realms/cubitus'
print(issuer)
PY
  )
  code=$(curl --silent --show-error --connect-timeout 2 --max-time 20 \
    --output "$tmp/token-temporary-response.json" --write-out '%{http_code}' \
    --request POST "$keycloak_endpoint/realms/master/protocol/openid-connect/token" \
    --data-urlencode grant_type=password --data-urlencode client_id=admin-cli \
    --data-urlencode "username=$KC_BOOTSTRAP_ADMIN_USERNAME" \
    --data-urlencode "password@$CUBITUS_KEYCLOAK_ADMIN_TOKEN_PASSWORD_FILE")
  test "$code" = 200 || fail "Temporary administrator token returned HTTP $code"
  python3 -B - "$tmp/token-temporary-response.json" "$tmp/token-temporary-authorization" <<'PY'
import json,sys
token=json.load(open(sys.argv[1])).get('access_token')
assert isinstance(token,str) and token and '\n' not in token and '\r' not in token
open(sys.argv[2],'w').write('Authorization: Bearer '+token+'\n')
PY
  code=$(curl --silent --show-error --connect-timeout 2 --max-time 20 \
    --header "@$tmp/token-temporary-authorization" --output "$tmp/profile-before.json" --write-out '%{http_code}' \
    "$keycloak_endpoint/admin/realms/cubitus/users?username=cubitus-admin&exact=true")
  test "$code" = 200 || fail "Bootstrap user lookup returned HTTP $code"
  subject=$(python3 -B - "$tmp/profile-before.json" "$tmp/profile-update.json" <<'PY'
import json,re,sys
users=json.load(open(sys.argv[1])); assert isinstance(users,list) and len(users)==1
user=users[0]; assert user.get('username')=='cubitus-admin' and user.get('enabled') is True
subject=user.get('id'); assert isinstance(subject,str) and re.fullmatch(r'[A-Za-z0-9-]+',subject)
user.pop('credentials',None)
user.update(firstName='Cubitus',lastName='Administrator',email='cubitus-admin@example.test',emailVerified=True,requiredActions=[])
json.dump(user,open(sys.argv[2],'w')); print(subject)
PY
  )
  before=$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
    "SELECT issuer || '|' || subject FROM cubitus_server_administrator WHERE bootstrap")
  test "$before" = "$issuer|$subject" || fail 'Persisted bootstrap identity does not match the Keycloak user.'
  code=$(curl --silent --show-error --connect-timeout 2 --max-time 20 \
    --request PUT --header "@$tmp/token-temporary-authorization" --header 'Content-Type: application/json' \
    --data-binary "@$tmp/profile-update.json" --output "$tmp/profile-put-response" --write-out '%{http_code}' \
    "$keycloak_endpoint/admin/realms/cubitus/users/$subject")
  test "$code" = 204 || fail "Bootstrap test profile update returned HTTP $code"
  code=$(curl --silent --show-error --connect-timeout 2 --max-time 20 \
    --header "@$tmp/token-temporary-authorization" --output "$tmp/profile-after.json" --write-out '%{http_code}' \
    "$keycloak_endpoint/admin/realms/cubitus/users/$subject")
  test "$code" = 200 || fail "Bootstrap user verification returned HTTP $code"
  python3 -B - "$tmp/profile-update.json" "$tmp/profile-after.json" <<'PY'
import json,sys
before=json.load(open(sys.argv[1])); after=json.load(open(sys.argv[2]))
for key in ('id','username','enabled','firstName','lastName','email','emailVerified','requiredActions'):
    assert after.get(key)==before[key], 'Bootstrap test profile verification failed'
PY
  after=$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
    "SELECT issuer || '|' || subject FROM cubitus_server_administrator WHERE bootstrap")
  test "$after" = "$before" || fail 'Persisted bootstrap identity changed during profile completion.'
  printf '%s' "$before" > "$tmp/bootstrap-identity"
}
complete_bootstrap_test_profile
extract_token admin cubitus-admin "$CUBITUS_BOOTSTRAP_TOKEN_PASSWORD_FILE"
extract_token A subject-a "$CUBITUS_TEST_SUBJECT_A_TOKEN_PASSWORD_FILE"
extract_token B subject-b "$CUBITUS_TEST_SUBJECT_B_TOKEN_PASSWORD_FILE"
extract_token C subject-c "$CUBITUS_TEST_SUBJECT_C_TOKEN_PASSWORD_FILE"
extract_token D subject-d "$CUBITUS_TEST_SUBJECT_D_TOKEN_PASSWORD_FILE"
for label in A B C D; do python3 -B "$security_validator" token-sub "$tmp/token-$label" "$(python3 -B -c "import json; print(json.load(open('$fixtures/expected-results.json'))['stable_subjects']['$label'])")"; done
admin_sub=$(python3 -B - "$tmp/token-admin" "$tmp/bootstrap-identity" <<'PY'
import base64,json,sys
p=open(sys.argv[1]).read().split('.')[1]; claims=json.loads(base64.urlsafe_b64decode(p+'='*(-len(p)%4)))
assert claims['iss']+'|'+claims['sub']==open(sys.argv[2]).read(), 'Bootstrap token identity does not match persisted identity'
print(claims['sub'])
PY
)
printf 'Stable OIDC subjects A/B/C/D and bootstrap administrator PASS.\n'

post_xmla() {
  local name=$1 fixture=$2 token=${3:-admin}
  local header="$tmp/$name-authorization"
  printf 'Authorization: Bearer %s\n' "$(< "$tmp/token-$token")" > "$header"; chmod 0600 "$header"
  POST_STATUS=$(curl --silent --show-error --connect-timeout 2 --max-time 45 --request POST \
    --header 'Content-Type: text/xml; charset=UTF-8' --header "@$header" --data-binary "@$fixture" \
    --output "$tmp/$name-body" --dump-header "$tmp/$name-headers" --write-out '%{http_code}' "$endpoint/xmla")
}
ddl_ok() { local name=$1 fixture=$2; post_xmla "$name" "$fixture"; test "$POST_STATUS" = 200 || fail "$name returned HTTP $POST_STATUS"; python3 -B "$validator" ddl-success "$tmp/$name-body"; }
ddl_fault() { local name=$1 fixture=$2 category=$3; post_xmla "$name" "$fixture"; test "$POST_STATUS" = 200 || fail "$name fault returned HTTP $POST_STATUS"; python3 -B "$validator" fault "$tmp/$name-body" "$category"; }
render_session_request() {
  local session_id=$1 source=$2 destination=$3
  python3 -B - "$source" "$destination" "$session_id" <<'PY'
import sys
from pathlib import Path
import xml.etree.ElementTree as E
SOAP="http://schemas.xmlsoap.org/soap/envelope/"
XMLA="urn:schemas-microsoft-com:xml-analysis"
E.register_namespace("soapenv", SOAP)
E.register_namespace("xmla", XMLA)
root=E.parse(sys.argv[1]).getroot()
assert root.tag == f"{{{SOAP}}}Envelope"
body=root.find(f"{{{SOAP}}}Body")
assert body is not None and root.find(f"{{{SOAP}}}Header") is None
header=E.Element(f"{{{SOAP}}}Header")
session=E.SubElement(header, f"{{{XMLA}}}Session")
session.set(f"{{{SOAP}}}mustUnderstand", "1")
session.set("SessionId", sys.argv[3])
root.insert(list(root).index(body), header)
E.ElementTree(root).write(Path(sys.argv[2]), encoding="utf-8", xml_declaration=True)
PY
}

python3 -B - "$fixtures/create-full-database.xml.template" "$tmp/create-full.xml" "$CUBITUS_MANAGED_WAREHOUSE_PASSWORD_FILE" "$admin_sub" <<'PY'
import sys
from pathlib import Path
s=Path(sys.argv[1]).read_text(); p=Path(sys.argv[3]).read_text()
assert '__WAREHOUSE_PASSWORD__' in s and '__ADMIN_SUBJECT__' in s
Path(sys.argv[2]).write_text(s.replace('__WAREHOUSE_PASSWORD__',p).replace('__ADMIN_SUBJECT__',sys.argv[4]))
PY

# Incremental authoring is generated from the same deterministic full-subtree fixture.
python3 -B - "$tmp/create-full.xml" "$tmp" <<'PY'
import copy,sys
from pathlib import Path
import xml.etree.ElementTree as E
SOAP='http://schemas.xmlsoap.org/soap/envelope/'; XMLA='urn:schemas-microsoft-com:xml-analysis'; NS='http://schemas.microsoft.com/analysisservices/2003/engine'
E.register_namespace('soapenv',SOAP)
E.register_namespace('xsd','http://www.w3.org/2001/XMLSchema')
E.register_namespace('',NS)
root=E.parse(sys.argv[1]).getroot(); db=next(e for e in root.iter() if e.tag==f'{{{NS}}}Database'); out=Path(sys.argv[2])
def local(e): return e.tag.rsplit('}',1)[-1]
def envelope(obj, index):
    env=E.Element(f'{{{SOAP}}}Envelope'); body=E.SubElement(env,f'{{{SOAP}}}Body'); execute=E.SubElement(body,f'{{{XMLA}}}Execute'); command=E.SubElement(execute,f'{{{XMLA}}}Command'); create=E.SubElement(command,f'{{{NS}}}Create')
    parent=E.SubElement(create,f'{{{NS}}}ParentObject'); E.SubElement(parent,f'{{{NS}}}DatabaseID').text='HelloWorld'
    definition=E.SubElement(create,f'{{{NS}}}ObjectDefinition'); definition.append(copy.deepcopy(obj)); properties=E.SubElement(execute,f'{{{XMLA}}}Properties'); E.SubElement(properties,f'{{{XMLA}}}PropertyList')
    E.ElementTree(env).write(out/f'incremental-{index:02d}-{local(obj)}.xml',encoding='utf-8',xml_declaration=True)
order=['DataSources','DataSourceViews','Dimensions','Roles','Cubes','DatabasePermissions']; index=0
for wrapper in order:
    group=next((x for x in db if local(x)==wrapper),None)
    if group is not None:
        for obj in group:
            index+=1; envelope(obj,index)
PY

ddl_ok create-empty "$fixtures/create-empty-database.xml"
ddl_fault create-existing "$fixtures/create-empty-database.xml" DDLAlreadyExists
for request in "$tmp"/incremental-*.xml; do ddl_ok "$(basename "$request" .xml)" "$request"; done
printf 'Incremental DataSource/DSV/Dimension/Role/Cube/security authoring PASS.\n'

# Actual model execution and public security behavior.
for label in A B C; do
  post_xmla "members-$label" "$fixtures/discover-members.xml" "$label"; test "$POST_STATUS" = 200
  python3 -B "$validator" members "$tmp/members-$label-body" "$fixtures/expected-results.json" "$label"
  post_xmla "execute-$label" "$fixtures/execute-sales.xml" "$label"; test "$POST_STATUS" = 200
  python3 -B "$validator" execute "$tmp/execute-$label-body" "$fixtures/expected-results.json" "$label"
done
post_xmla members-D "$fixtures/discover-members.xml" D; test "$POST_STATUS" = 403
printf 'Managed authorization PASS: A Widget/PARTIAL All, B Gadget/FULL All, C additive union, D HTTP 403.\n'

# Provider-global metadata remains bearer-only, even when a client supplies a Catalog property.
for operation in properties types; do
  for case_name in known unknown; do
    case "$case_name" in known) catalog=HelloWorld ;; unknown) catalog=MissingCatalog ;; esac
    request="$tmp/provider-$operation-$case_name.xml"
    python3 -B - "server/src/test/resources/security/discover-provider-$operation.xml" "$request" "$catalog" <<'PY'
from pathlib import Path
import sys
text = Path(sys.argv[1]).read_text()
assert text.count('</PropertyList>') == 1
Path(sys.argv[2]).write_text(text.replace('</PropertyList>', '<Catalog>' + sys.argv[3] + '</Catalog></PropertyList>'))
PY
    post_xmla "provider-$operation-$case_name-D" "$request" D
    test "$POST_STATUS" = 200
    python3 -B "$security_validator" provider "$tmp/provider-$operation-$case_name-D-body" "$operation"
  done
done
printf 'Managed provider-global metadata PASS: known/unknown Catalog with subject D.\n'

# Managed static member grants are re-resolved from request-fresh native schemas/readers.
python3 -B - "$fixtures/expected-results.json" "$tmp/expected-missing.json" "$tmp/expected-reappeared.json" <<'PY'
import copy,json,sys
from pathlib import Path
base=json.loads(Path(sys.argv[1]).read_text())
missing=copy.deepcopy(base); missing["subjects"]["A"]["members"]=[]
missing["subjects"]["C"]["members"]=["[Product].[Gadget]"]
missing["subjects"]["C"]["cells"]={"[Product].[All Products]":{"[Measures].[Sales Amount]":"60.00","[Measures].[Quantity]":"7"},"[Product].[Gadget]":{"[Measures].[Sales Amount]":"60.00","[Measures].[Quantity]":"7"}}
reappeared=copy.deepcopy(base); reappeared["subjects"]["A"]["members"]=["[Product].[Reappeared]"]
Path(sys.argv[2]).write_text(json.dumps(missing))
Path(sys.argv[3]).write_text(json.dumps(reappeared))
PY
compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
  "SELECT r.assl_id||':'||p.assl_id||':'||m.set_kind||':'||m.ordinal||':'||m.unique_name FROM cubitus_security_member m JOIN cubitus_security_permission p ON p.database_id=m.database_id AND p.id=m.permission_id JOIN cubitus_role r ON r.database_id=p.database_id AND r.id=p.role_id WHERE r.assl_id IN ('WidgetAccess','GadgetAccess','SafeAccess') ORDER BY 1" \
  > "$tmp/grant-definitions-before"
compose exec -T managed-warehouse psql -U cubitus_test -d hello_world -v ON_ERROR_STOP=1 -c \
  "BEGIN; INSERT INTO dim_product VALUES (3,'Isolation Probe'); INSERT INTO fact_sales VALUES (5,3,11,110.00); DELETE FROM fact_sales WHERE product_id=1; DELETE FROM dim_product WHERE product_id=1; COMMIT;" >/dev/null
post_xmla warehouse-member-absent-A "$fixtures/discover-members.xml" A; test "$POST_STATUS" = 200
python3 -B "$validator" members "$tmp/warehouse-member-absent-A-body" "$tmp/expected-missing.json" A
post_xmla warehouse-member-absent-B "$fixtures/discover-members.xml" B; test "$POST_STATUS" = 403
post_xmla warehouse-member-absent-C "$fixtures/discover-members.xml" C; test "$POST_STATUS" = 200
python3 -B "$validator" members "$tmp/warehouse-member-absent-C-body" "$tmp/expected-missing.json" C
post_xmla warehouse-execute-absent-C "$fixtures/execute-sales.xml" C; test "$POST_STATUS" = 200
python3 -B "$validator" execute "$tmp/warehouse-execute-absent-C-body" "$tmp/expected-missing.json" C
compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
  "SELECT r.assl_id||':'||p.assl_id||':'||m.set_kind||':'||m.ordinal||':'||m.unique_name FROM cubitus_security_member m JOIN cubitus_security_permission p ON p.database_id=m.database_id AND p.id=m.permission_id JOIN cubitus_role r ON r.database_id=p.database_id AND r.id=p.role_id WHERE r.assl_id IN ('WidgetAccess','GadgetAccess','SafeAccess') ORDER BY 1" \
  > "$tmp/grant-definitions-absent"
cmp "$tmp/grant-definitions-before" "$tmp/grant-definitions-absent"
compose exec -T managed-warehouse psql -U cubitus_test -d hello_world -v ON_ERROR_STOP=1 -c \
  "BEGIN; DELETE FROM fact_sales WHERE product_id=3; DELETE FROM dim_product WHERE product_id=3; INSERT INTO dim_product VALUES (1,'Reappeared'); INSERT INTO fact_sales VALUES (1,1,2,10.00),(2,1,3,15.00); COMMIT;" >/dev/null
post_xmla warehouse-member-reappeared-A "$fixtures/discover-members.xml" A; test "$POST_STATUS" = 200
python3 -B "$validator" members "$tmp/warehouse-member-reappeared-A-body" "$tmp/expected-reappeared.json" A
post_xmla warehouse-member-reappeared-B "$fixtures/discover-members.xml" B; test "$POST_STATUS" = 200
python3 -B "$validator" members "$tmp/warehouse-member-reappeared-B-body" "$fixtures/expected-results.json" B
compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
  "SELECT r.assl_id||':'||p.assl_id||':'||m.set_kind||':'||m.ordinal||':'||m.unique_name FROM cubitus_security_member m JOIN cubitus_security_permission p ON p.database_id=m.database_id AND p.id=m.permission_id JOIN cubitus_role r ON r.database_id=p.database_id AND r.id=p.role_id WHERE r.assl_id IN ('WidgetAccess','GadgetAccess','SafeAccess') ORDER BY 1" \
  > "$tmp/grant-definitions-reappeared"
cmp "$tmp/grant-definitions-before" "$tmp/grant-definitions-reappeared"
compose exec -T managed-warehouse psql -U cubitus_test -d hello_world -v ON_ERROR_STOP=1 -c \
  "UPDATE dim_product SET product_name='Widget' WHERE product_id=1;" >/dev/null
post_xmla warehouse-member-restored-A "$fixtures/discover-members.xml" A; test "$POST_STATUS" = 200
python3 -B "$validator" members "$tmp/warehouse-member-restored-A-body" "$fixtures/expected-results.json" A
printf 'Request-refresh member lifecycle PASS: missing allow is empty, affected denial role is excluded, independent safe role remains, persisted grants unchanged, reappearance/restoration refresh.\n'

# The current generated backing identity comes from persisted stable IDs, never a fabricated fixture.
database_uuid=$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "SELECT id FROM cubitus_database WHERE assl_id='HelloWorld'")
group_uuid=$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "SELECT id FROM cubitus_measure_group WHERE assl_id='SalesGroup'")
backing="__cubitus_mg_${database_uuid//-/}_${group_uuid//-/}"
python3 -B - "$fixtures/execute-backing-cube.xml.template" "$tmp/execute-backing.xml" "$backing" <<'PY'
import sys
from pathlib import Path
s=Path(sys.argv[1]).read_text(); assert '__BACKING_CUBE__' in s
Path(sys.argv[2]).write_text(s.replace('__BACKING_CUBE__',sys.argv[3]))
PY
post_xmla backing-cube "$tmp/execute-backing.xml" admin; test "$POST_STATUS" = 403
python3 -B "$security_validator" fault "$tmp/backing-cube-body" access-denied
printf 'Actual generated backing Cube is externally non-addressable PASS.\n'

# Four canonical public discovery expansions.
for expansion in ReferenceOnly ObjectProperties ExpandObject ExpandFull; do
  sed "s/__EXPANSION__/$expansion/" "$fixtures/discover-metadata.xml.template" > "$tmp/discover-$expansion.xml"
  post_xmla "discover-$expansion" "$tmp/discover-$expansion.xml" admin; test "$POST_STATUS" = 200
  python3 -B "$validator" discovery "$tmp/discover-$expansion-body" HelloWorld Sales "$expansion"
done
printf 'DISCOVER_XML_METADATA ReferenceOnly/ObjectProperties/ExpandObject/ExpandFull PASS.\n'
post_xmla read-definition-A "$tmp/discover-ExpandFull.xml" A; test "$POST_STATUS" = 200
python3 -B "$validator" discovery "$tmp/read-definition-A-body" HelloWorld Sales ExpandFull
post_xmla read-definition-B "$tmp/discover-ExpandFull.xml" B; test "$POST_STATUS" = 403
post_xmla ddl-denied-A "$fixtures/create-offline-database.xml" A; test "$POST_STATUS" = 403
printf 'Operational authorization PASS: A ReadDefinition only, B denied discovery, A denied DDL.\n'

for rowset in MDSCHEMA_CUBES MDSCHEMA_MEASURES MDSCHEMA_MEASUREGROUPS; do
  python3 -B - "$tmp/rowset-$rowset.xml" "$rowset" <<'PY'
import sys
from pathlib import Path
r=sys.argv[2]
Path(sys.argv[1]).write_text(f'''<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/"><soapenv:Body><Discover xmlns="urn:schemas-microsoft-com:xml-analysis"><RequestType>{r}</RequestType><Restrictions><RestrictionList><CATALOG_NAME>HelloWorld</CATALOG_NAME></RestrictionList></Restrictions><Properties><PropertyList><DataSourceInfo>HelloWorld</DataSourceInfo><Catalog>HelloWorld</Catalog><Format>Tabular</Format><Content>Data</Content></PropertyList></Properties></Discover></soapenv:Body></soapenv:Envelope>''')
PY
  post_xmla "rowset-$rowset" "$tmp/rowset-$rowset.xml" admin; test "$POST_STATUS" = 200
  python3 -B - "$tmp/rowset-$rowset-body" "$rowset" <<'PY'
import sys,xml.etree.ElementTree as E
root=E.parse(sys.argv[1]).getroot(); kind=sys.argv[2]
assert not any(e.tag.endswith('}Fault') for e in root.iter())
text=E.tostring(root,encoding='unicode'); assert '__cubitus_mg_' not in text
rows=[e for e in root.iter() if e.tag.rsplit('}',1)[-1]=='row']; assert rows
values={c.tag.rsplit('}',1)[-1]:(c.text or '') for r in rows for c in r}
if kind=='MDSCHEMA_CUBES': assert values.get('CUBE_NAME')=='Sales'
elif kind=='MDSCHEMA_MEASURES': assert {'Sales Amount','Quantity'} <= {c.text for r in rows for c in r if c.tag.rsplit('}',1)[-1]=='MEASURE_NAME'}
else: assert values.get('MEASUREGROUP_NAME')=='Sales'
PY
done
for public_response in "$tmp"/discover-*-body "$tmp"/read-definition-A-body "$tmp"/rowset-*-body; do
  python3 -B "$validator" secret-free "$public_response" "$CUBITUS_MANAGED_WAREHOUSE_PASSWORD_FILE"
done
printf 'Public Cube/Measure/MeasureGroup rowsets PASS without backing identifiers.\n'

# Dependency failure must roll back atomically.
cat > "$tmp/delete-source.xml" <<'XML'
<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/"><soapenv:Body><Execute xmlns="urn:schemas-microsoft-com:xml-analysis"><Command><Delete xmlns="http://schemas.microsoft.com/analysisservices/2003/engine"><Object><DatabaseID>HelloWorld</DatabaseID><DataSourceID>Warehouse</DataSourceID></Object></Delete></Command><Properties><PropertyList/></Properties></Execute></soapenv:Body></soapenv:Envelope>
XML
version_before=$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "SELECT model_version FROM cubitus_database WHERE assl_id='HelloWorld'")
ddl_fault delete-referenced-source "$tmp/delete-source.xml" DDLDependencyViolation
version_after=$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "SELECT model_version FROM cubitus_database WHERE assl_id='HelloWorld'")
test "$version_before" = "$version_after"

# Unsupported processing, arbitrary SQL, and dynamic security are explicit protocol faults.
ddl_fault unsupported-process "$fixtures/unsupported-process.xml" DDLUnsupportedFeature
ddl_fault unsupported-named-query "$fixtures/unsupported-named-query.xml" DDLUnsupportedFeature
ddl_fault unsupported-dynamic-security "$fixtures/unsupported-dynamic-security.xml" DDLUnsupportedFeature

# ObjectProperties and AllowCreate/Delete semantics.
read -r model_version_before_presentation security_version_before_presentation definition_version_before_presentation < <(
  compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
    "SELECT model_version||' '||security_version||' '||definition_version FROM cubitus_database WHERE assl_id='HelloWorld'")
presentation_change_count=$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
  "SELECT count(*) FROM cubitus_metadata_change WHERE database_id=(SELECT id FROM cubitus_database WHERE assl_id='HelloWorld')")
ddl_ok alter-properties "$fixtures/alter-database.xml"
read -r model_version_after_presentation security_version_after_presentation definition_version_after_presentation < <(
  compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
    "SELECT model_version||' '||security_version||' '||definition_version FROM cubitus_database WHERE assl_id='HelloWorld'")
test "$model_version_after_presentation" -eq $((model_version_before_presentation + 1))
test "$security_version_after_presentation" -eq "$security_version_before_presentation"
test "$definition_version_after_presentation" -eq $((definition_version_before_presentation + 1))
test "$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "SELECT count(*) FROM cubitus_metadata_change WHERE database_id=(SELECT id FROM cubitus_database WHERE assl_id='HelloWorld') AND object_id=(SELECT id FROM cubitus_database WHERE assl_id='HelloWorld') AND old_model_version=$model_version_before_presentation AND new_model_version=$model_version_after_presentation AND old_security_version=$security_version_before_presentation AND new_security_version=$security_version_after_presentation AND old_definition_version=$definition_version_before_presentation AND new_definition_version=$definition_version_after_presentation AND change_kinds=ARRAY['PRESENTATION']::text[]")" = 1
test "$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "SELECT count(*) FROM cubitus_metadata_change WHERE database_id=(SELECT id FROM cubitus_database WHERE assl_id='HelloWorld')")" -eq $((presentation_change_count + 1))
test "$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "SELECT name FROM cubitus_database WHERE assl_id='HelloWorld'")" = "HelloWorld Renamed"
sed 's/<Name>HelloWorld Renamed<\/Name>/<Name>HelloWorld<\/Name>/' "$fixtures/alter-database.xml" > "$tmp/restore-database-name.xml"
ddl_ok restore-database-name "$tmp/restore-database-name.xml"
test "$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "SELECT name FROM cubitus_database WHERE assl_id='HelloWorld'")" = "HelloWorld"
ddl_ok alter-create "$fixtures/alter-create-database.xml"
python3 -B - "$fixtures/delete-database.xml" "$tmp/delete-alter-created.xml" <<'PY'
import sys
from pathlib import Path
Path(sys.argv[2]).write_text(Path(sys.argv[1]).read_text().replace('HelloWorld','AlterCreated'))
PY
ddl_ok delete-alter-created "$tmp/delete-alter-created.xml"

# Acquire generation N through an actual query, publish a renamed-Cube N+1, and prove
# old/new sessions retain their distinct public semantic generations.
post_xmla begin-generation-n server/src/test/resources/security/begin-session.xml admin
test "$POST_STATUS" = 200
generation_n_session=$(python3 -B "$security_validator" session-header "$tmp/begin-generation-n-body")
render_session_request "$generation_n_session" "$fixtures/execute-sales.xml" "$tmp/generation-n-execute.xml"
post_xmla generation-n-pre-overwrite "$tmp/generation-n-execute.xml" admin
test "$POST_STATUS" = 200
python3 -B "$validator" execute "$tmp/generation-n-pre-overwrite-body" "$fixtures/expected-results.json" C
python3 -B - "$tmp/create-full.xml" "$tmp/create-next.xml" "$fixtures/execute-sales.xml" "$tmp/execute-next.xml" <<'PY'
import sys
from pathlib import Path
create=Path(sys.argv[1]).read_text()
old="<Cube><ID>Sales</ID><Name>Sales</Name>"
assert create.count(old)==1
Path(sys.argv[2]).write_text(create.replace(old,"<Cube><ID>Sales</ID><Name>Sales Next</Name>"))
query=Path(sys.argv[3]).read_text()
assert query.count("FROM [Sales]")==1
Path(sys.argv[4]).write_text(query.replace("FROM [Sales]","FROM [Sales Next]"))
PY
ddl_ok full-overwrite-next "$tmp/create-next.xml"
post_xmla generation-n-pinned "$tmp/generation-n-execute.xml" admin
test "$POST_STATUS" = 200
python3 -B "$validator" execute "$tmp/generation-n-pinned-body" "$fixtures/expected-results.json" C

post_xmla begin-generation-n-plus-1 server/src/test/resources/security/begin-session.xml admin
test "$POST_STATUS" = 200
generation_next_session=$(python3 -B "$security_validator" session-header "$tmp/begin-generation-n-plus-1-body")
render_session_request "$generation_next_session" "$tmp/execute-next.xml" "$tmp/generation-next-execute.xml"
post_xmla generation-n-plus-1 "$tmp/generation-next-execute.xml" admin
test "$POST_STATUS" = 200
python3 -B "$validator" execute "$tmp/generation-n-plus-1-body" "$fixtures/expected-results.json" C
sed "s/__SESSION_ID__/$generation_n_session/" server/src/test/resources/security/end-session.xml > "$tmp/generation-n-end.xml"
post_xmla end-generation-n "$tmp/generation-n-end.xml" admin; test "$POST_STATUS" = 200
ddl_ok full-overwrite "$tmp/create-full.xml"
ddl_ok full-overwrite-repeat "$tmp/create-full.xml"
printf 'Model generation pinning PASS: N uses Sales while N+1 uses distinct Sales Next.\n'

# Security changes apply no later than the next bearer-authenticated request,
# even when an XMLA SessionId remains alive.
post_xmla begin-subject-a server/src/test/resources/security/begin-session.xml A
test "$POST_STATUS" = 200
subject_a_session=$(python3 -B "$security_validator" session-header "$tmp/begin-subject-a-body")
render_session_request "$subject_a_session" "$fixtures/execute-sales.xml" "$tmp/subject-a-session-execute.xml"
post_xmla subject-a-session-before "$tmp/subject-a-session-execute.xml" A
test "$POST_STATUS" = 200
python3 -B "$validator" execute "$tmp/subject-a-session-before-body" "$fixtures/expected-results.json" A
post_xmla subject-b-borrows-a-session "$tmp/subject-a-session-execute.xml" B
test "$POST_STATUS" = 403 || fail "Different bearer used Subject A's SessionId (HTTP $POST_STATUS)"
sed "s/__SESSION_ID__/$subject_a_session/" server/src/test/resources/security/end-session.xml > "$tmp/subject-a-end.xml"
post_xmla subject-b-ends-a-session "$tmp/subject-a-end.xml" B
test "$POST_STATUS" = 403 || fail "Different bearer ended Subject A's SessionId (HTTP $POST_STATUS)"
post_xmla subject-a-after-foreign-end "$tmp/subject-a-session-execute.xml" A
test "$POST_STATUS" = 200
python3 -B "$validator" execute "$tmp/subject-a-after-foreign-end-body" "$fixtures/expected-results.json" A
cat > "$tmp/revoke-subject-a.xml" <<'XML'
<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/"><soapenv:Body><Execute xmlns="urn:schemas-microsoft-com:xml-analysis"><Command><Alter xmlns="http://schemas.microsoft.com/analysisservices/2003/engine" AllowCreate="false" ObjectExpansion="ExpandFull"><Object><DatabaseID>HelloWorld</DatabaseID><RoleID>WidgetAccess</RoleID></Object><ObjectDefinition><Role><ID>WidgetAccess</ID><Name>Widget Access</Name><Members><Member><Name>33333333-3333-3333-3333-333333333333</Name></Member></Members></Role></ObjectDefinition></Alter></Command><Properties><PropertyList/></Properties></Execute></soapenv:Body></soapenv:Envelope>
XML
read -r model_version_before_revocation security_version_before_revocation role_version_before_revocation < <(
  compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
    "SELECT d.model_version||' '||d.security_version||' '||r.definition_version FROM cubitus_database d JOIN cubitus_role r ON r.database_id=d.id WHERE d.assl_id='HelloWorld' AND r.assl_id='WidgetAccess'")
security_change_count=$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
  "SELECT count(*) FROM cubitus_metadata_change WHERE database_id=(SELECT id FROM cubitus_database WHERE assl_id='HelloWorld')")
ddl_ok revoke-subject-a "$tmp/revoke-subject-a.xml"
read -r model_version_after_revocation security_version_after_revocation role_version_after_revocation < <(
  compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
    "SELECT d.model_version||' '||d.security_version||' '||r.definition_version FROM cubitus_database d JOIN cubitus_role r ON r.database_id=d.id WHERE d.assl_id='HelloWorld' AND r.assl_id='WidgetAccess'")
test "$model_version_after_revocation" -eq $((model_version_before_revocation + 1))
test "$security_version_after_revocation" -eq $((security_version_before_revocation + 1))
test "$role_version_after_revocation" -eq $((role_version_before_revocation + 1))
test "$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "SELECT count(*) FROM cubitus_metadata_change c JOIN cubitus_role r ON r.database_id=c.database_id AND r.id=c.object_id WHERE r.assl_id='WidgetAccess' AND c.old_model_version=$model_version_before_revocation AND c.new_model_version=$model_version_after_revocation AND c.old_security_version=$security_version_before_revocation AND c.new_security_version=$security_version_after_revocation AND c.old_definition_version=$role_version_before_revocation AND c.new_definition_version=$role_version_after_revocation AND c.change_kinds=ARRAY['SECURITY']::text[]")" = 1
test "$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "SELECT count(*) FROM cubitus_metadata_change WHERE database_id=(SELECT id FROM cubitus_database WHERE assl_id='HelloWorld')")" -eq $((security_change_count + 1))
post_xmla subject-a-session-after "$tmp/subject-a-session-execute.xml" A
test "$POST_STATUS" = 403 || fail "Revoked SessionId returned HTTP $POST_STATUS instead of 403"
ddl_ok restore-subject-a "$tmp/create-full.xml"
printf 'Next-request security revocation PASS: live SessionId cannot preserve revoked access.\n'

# A SessionId never authenticates and normal EndSession invalidates it.
header="$tmp/session-no-bearer-authorization"
POST_STATUS=$(curl --silent --show-error --connect-timeout 2 --max-time 30 --request POST \
  --header 'Content-Type: text/xml; charset=UTF-8' --data-binary "@$tmp/generation-next-execute.xml" \
  --output "$tmp/session-no-bearer-body" --dump-header "$tmp/session-no-bearer-headers" \
  --write-out '%{http_code}' "$endpoint/xmla")
test "$POST_STATUS" = 401
sed "s/__SESSION_ID__/$generation_next_session/" server/src/test/resources/security/end-session.xml > "$tmp/generation-next-end.xml"
post_xmla end-generation-n-plus-1 "$tmp/generation-next-end.xml" admin
test "$POST_STATUS" = 200
post_xmla reused-generation-n-plus-1 "$tmp/generation-next-execute.xml" admin
test "$POST_STATUS" = 200
python3 -B "$security_validator" fault "$tmp/reused-generation-n-plus-1-body" bad-session
printf 'Session protocol PASS: Begin/continue/End, bearer required, reuse rejected.\n'

# Offline DataSource metadata persists without contacting the source.
ddl_ok create-offline "$fixtures/create-offline-database.xml"
python3 -B - "$fixtures/create-offline-datasource.xml.template" "$tmp/create-offline-source.xml" "$CUBITUS_OFFLINE_SOURCE_PASSWORD_FILE" <<'PY'
import sys
from pathlib import Path
Path(sys.argv[2]).write_text(Path(sys.argv[1]).read_text().replace('__OFFLINE_PASSWORD__',Path(sys.argv[3]).read_text()))
PY
ddl_ok create-offline-source "$tmp/create-offline-source.xml"
test "$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "SELECT count(*) FROM cubitus_datasource WHERE assl_id='UnavailableWarehouse'")" = 1
python3 -B - "$fixtures/delete-database.xml" "$tmp/delete-offline.xml" <<'PY'
import sys
from pathlib import Path
Path(sys.argv[2]).write_text(Path(sys.argv[1]).read_text().replace('HelloWorld','Offline'))
PY
ddl_ok delete-offline "$tmp/delete-offline.xml"
printf 'Offline DataSource persistence PASS (no implicit connection test).\n'
printf 'DataSourceConnectionTester remains an explicit internal service; focused Maven tests cover its bounded, redacted opt-in result.\n'

# SQL integrity: migrations, encrypted credentials, versions and structured changes.
compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "
SELECT CASE WHEN array_agg(version ORDER BY version)=ARRAY[1,2,3,4,5,6,7,8,9,10,11,12] THEN 'ok' ELSE 'bad' END FROM cubitus_schema_history;
SELECT CASE WHEN count(*)=12 AND bool_and(checksum ~ '^[a-f0-9]{64}$') THEN 'ok' ELSE 'bad' END FROM cubitus_schema_history;
SELECT CASE WHEN count(*)=1 THEN 'ok' ELSE 'bad' END FROM cubitus_server_administrator WHERE bootstrap;
SELECT CASE WHEN count(*)>0 AND bool_and(ciphertext IS NOT NULL AND nonce IS NOT NULL AND octet_length(nonce)=12 AND format_version=1 AND key_version>0) THEN 'ok' ELSE 'bad' END FROM cubitus_datasource_credential;
SELECT CASE WHEN count(*)>0 AND bool_and(model_version>=0 AND security_version>=0) THEN 'ok' ELSE 'bad' END FROM cubitus_database;
SELECT CASE WHEN count(*)>0 AND bool_and(cardinality(change_kinds)>0 AND old_model_version<=new_model_version AND old_security_version<=new_security_version) THEN 'ok' ELSE 'bad' END FROM cubitus_metadata_change;" > "$tmp/sql-integrity"
test "$(grep -c '^ok$' "$tmp/sql-integrity")" = 6
compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
  "SELECT encode(ciphertext,'hex')||':'||encode(nonce,'hex')||':'||encode(tag,'hex') FROM cubitus_datasource_credential" > "$tmp/encrypted-credential-storage"
compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc \
  "SELECT d.jdbc_url||':'||d.driver_class||':'||coalesce(string_agg(p.property_name||'='||p.property_value,',' ORDER BY p.property_name),'') FROM cubitus_datasource d LEFT JOIN cubitus_datasource_property p ON p.database_id=d.database_id AND p.datasource_id=d.id GROUP BY d.id,d.jdbc_url,d.driver_class" > "$tmp/datasource-public-storage"
python3 -B - "$tmp/encrypted-credential-storage" "$tmp/datasource-public-storage" \
  "$CUBITUS_MANAGED_WAREHOUSE_PASSWORD_FILE" <<'PY'
import sys
from pathlib import Path
storage=Path(sys.argv[1]).read_text()
public=Path(sys.argv[2]).read_text()
plaintext=Path(sys.argv[3]).read_text().strip()
assert plaintext and plaintext not in storage and plaintext not in public
assert plaintext.encode().hex() not in storage.lower()
assert storage.strip()
PY
printf 'Migrations/bootstrap/encrypted credentials/versions/changes PASS.\n'

# The standard fixed Administrators Role allows membership replacement only;
# the persisted bootstrap member is immutable through Cubitus.
cat > "$tmp/remove-bootstrap-administrator.xml" <<'XML'
<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/"><soapenv:Body><Execute xmlns="urn:schemas-microsoft-com:xml-analysis"><Command><Alter xmlns="http://schemas.microsoft.com/analysisservices/2003/engine"><Object><RoleID>Administrators</RoleID></Object><ObjectDefinition><Role><ID>Administrators</ID><Name>Administrators</Name><Members><Member><Name>33333333-3333-3333-3333-333333333333</Name></Member></Members></Role></ObjectDefinition></Alter></Command><Properties><PropertyList/></Properties></Execute></soapenv:Body></soapenv:Envelope>
XML
post_xmla remove-bootstrap-administrator "$tmp/remove-bootstrap-administrator.xml" admin
test "$POST_STATUS" = 200 || fail "Bootstrap protection returned HTTP $POST_STATUS"
python3 -B "$validator" fault-detail "$tmp/remove-bootstrap-administrator-body" DDLBootstrapProtected \
  'Bootstrap administrator cannot be removed'
test "$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc 'SELECT count(*) FROM cubitus_server_administrator WHERE bootstrap')" = 1
python3 -B - "$tmp/remove-bootstrap-administrator.xml" "$tmp/add-administrator.xml" "$admin_sub" <<'PY'
import sys
from pathlib import Path
text=Path(sys.argv[1]).read_text()
old='<Members><Member><Name>33333333-3333-3333-3333-333333333333</Name></Member></Members>'
new=f'<Members><Member><Name>{sys.argv[3]}</Name></Member><Member><Name>33333333-3333-3333-3333-333333333333</Name></Member></Members>'
assert text.count(old)==1
Path(sys.argv[2]).write_text(text.replace(old,new))
PY
ddl_ok add-administrator "$tmp/add-administrator.xml"
test "$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc "SELECT count(*) FROM cubitus_server_administrator WHERE subject='33333333-3333-3333-3333-333333333333' AND NOT bootstrap")" = 1
python3 -B - "$tmp/remove-bootstrap-administrator.xml" "$tmp/remove-added-administrator.xml" "$admin_sub" <<'PY'
import sys
from pathlib import Path
text=Path(sys.argv[1]).read_text()
old='<Members><Member><Name>33333333-3333-3333-3333-333333333333</Name></Member></Members>'
new=f'<Members><Member><Name>{sys.argv[3]}</Name></Member></Members>'
assert text.count(old)==1
Path(sys.argv[2]).write_text(text.replace(old,new))
PY
ddl_ok remove-added-administrator "$tmp/remove-added-administrator.xml"
test "$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc 'SELECT count(*) FROM cubitus_server_administrator')" = 1
printf 'Fixed Administrators protection PASS: exact fault, permitted add/remove, bootstrap member retained.\n'

# Publication survives a clean Cubitus restart and new connections obtain current generation.
compose restart cubitus > "$tmp/restart.log"
for attempt in $(seq 1 60); do test "$(curl -sS --connect-timeout 1 --max-time 2 "$endpoint/health" 2>/dev/null || true)" = OK && break; sleep 1; done
test "$(curl -sS --connect-timeout 2 --max-time 5 "$endpoint/health")" = OK
test "$(compose exec -T metadata-postgres psql -U cubitus -d cubitus -Atqc 'SELECT count(*) FROM cubitus_server_administrator WHERE bootstrap')" = 1
post_xmla execute-after-restart "$fixtures/execute-sales.xml" C; test "$POST_STATUS" = 200
python3 -B "$validator" execute "$tmp/execute-after-restart-body" "$fixtures/expected-results.json" C
printf 'Published managed model restart durability PASS.\n'

printf 'PASS: Phase 3 managed XMLA DDL acceptance completed.\n'

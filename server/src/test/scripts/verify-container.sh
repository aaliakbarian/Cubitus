#!/usr/bin/env bash

set -euo pipefail

CUBITUS_HOST_PORT=${CUBITUS_HOST_PORT:-8080}
if [[ ! $CUBITUS_HOST_PORT =~ ^[0-9]{1,5}$ ]]; then
  echo 'Invalid CUBITUS_HOST_PORT: expected a decimal port from 1 to 65535.' >&2
  exit 1
fi
CUBITUS_HOST_PORT=$((10#$CUBITUS_HOST_PORT))
if (( CUBITUS_HOST_PORT < 1 || CUBITUS_HOST_PORT > 65535 )); then
  echo 'Invalid CUBITUS_HOST_PORT: expected a decimal port from 1 to 65535.' >&2
  exit 1
fi
export CUBITUS_HOST_PORT

if (exec 3<>/dev/tcp/127.0.0.1/"$CUBITUS_HOST_PORT") 2>/dev/null; then
  exec 3>&- 3<&-
  echo "Host port 127.0.0.1:$CUBITUS_HOST_PORT is already in use; set CUBITUS_HOST_PORT to another free localhost port." >&2
  exit 1
fi

project="cubitus-acceptance-$$-$RANDOM"
tmp=$(mktemp -d /tmp/cubitus-container.XXXXXXXX)
override="$tmp/compose.secret.yaml"

write_external_override() {
  local probe_file=${1:-}
  {
    printf '%s\n' \
      'services:' \
      '  cubitus:' \
      '    environment: !override' \
      '      CUBITUS_METADATA_MODE: external' \
      '      CUBITUS_OIDC_ISSUER: http://localhost:${KEYCLOAK_HOST_PORT:-18081}/realms/cubitus' \
      '      CUBITUS_OIDC_AUDIENCE: cubitus' \
      '      CUBITUS_OIDC_JWS_ALGORITHMS: RS256' \
      '      CUBITUS_OIDC_JWKS_URI: http://keycloak:8080/realms/cubitus/protocol/openid-connect/certs' \
      '    depends_on: !override {}' \
      '    volumes: !override []'
    if test -n "$probe_file"; then
      printf '%s\n' \
        '    secrets: !override' \
        '      - source: cubitus_probe' \
        '        target: cubitus_probe' \
        'secrets:' \
        '  cubitus_probe:' \
        "    file: $probe_file"
    else
      printf '%s\n' '    secrets: !override []'
    fi
  } > "$override"
}
write_external_override

compose() {
  docker compose -p "$project" -f compose.yaml -f "$override" "$@"
}

compose_down() {
  compose down --volumes --remove-orphans
}

best_effort_cleanup() {
  compose_down >/dev/null 2>&1 || true
  rm -rf "$tmp" || true
}

cleanup_on_exit() {
  exit_status=$?
  trap - EXIT
  best_effort_cleanup
  exit "$exit_status"
}

checked_cleanup() {
  compose_down

  remaining_containers=$(docker ps -aq \
    --filter "label=com.docker.compose.project=$project")
  if test -n "$remaining_containers"; then
    echo "Compose cleanup left project containers for $project" >&2
    docker ps -a --filter "label=com.docker.compose.project=$project" >&2
    return 1
  fi

  remaining_networks=$(docker network ls -q \
    --filter "label=com.docker.compose.project=$project")
  if test -n "$remaining_networks"; then
    echo "Compose cleanup left project networks for $project" >&2
    docker network ls \
      --filter "label=com.docker.compose.project=$project" >&2
    return 1
  fi

  remaining_volumes=$(docker volume ls -q \
    --filter "label=com.docker.compose.project=$project")
  if test -n "$remaining_volumes"; then
    echo "Compose cleanup left project volumes for $project" >&2
    docker volume ls \
      --filter "label=com.docker.compose.project=$project" >&2
    return 1
  fi

  rm -rf "$tmp"
  test ! -e "$tmp"
}

trap cleanup_on_exit EXIT

evidence="$tmp/evidence"
mkdir -p "$evidence"
set -o pipefail
compose --progress plain build --pull --no-cache cubitus \
  2>&1 | tee "$evidence/compose-build.log"
grep -Fq 'maven:3.9.16-eclipse-temurin-17-noble' \
  "$evidence/compose-build.log"
grep -Fq 'tomcat:10.1.59-jre17-temurin-noble' \
  "$evidence/compose-build.log"
grep -Fq 'mvn -pl server -am clean package' \
  "$evidence/compose-build.log"
compose up -d cubitus

container_id=$(compose ps -q cubitus)
test -n "$container_id"

published=$(docker inspect --format \
  '{{(index (index .NetworkSettings.Ports "8080/tcp") 0).HostIp}}:{{(index (index .NetworkSettings.Ports "8080/tcp") 0).HostPort}}' \
  "$container_id")
test "$published" = "127.0.0.1:$CUBITUS_HOST_PORT"
endpoint="http://$published"
printf 'Cubitus verification endpoint: http://localhost:%s\n' "${published##*:}"

deadline=$((SECONDS + 60))
until curl --fail --silent --connect-timeout 2 --max-time 3 \
  --output /dev/null \
  "$endpoint/health"; do
  if (( SECONDS >= deadline )); then
    compose logs --no-color cubitus > "$tmp/startup.log" \
      2>&1 || true
    cat "$tmp/startup.log" >&2
    exit 1
  fi
  sleep 1
done

printf '%s' 'OK' > "$tmp/expected-health-body"
health_status=$(curl --silent --show-error --output "$tmp/health-body" \
  --dump-header "$tmp/health-headers" --write-out '%{http_code}' \
  "$endpoint/health")
test "$health_status" = 200
grep -Eqi '^content-type:[[:space:]]*text/plain;[[:space:]]*charset=UTF-8[[:space:]]*\r?$' \
  "$tmp/health-headers"
cmp "$tmp/expected-health-body" "$tmp/health-body"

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

compose exec -T cubitus sh -c '
  set -eu

  test "$(id -u)" = 10001
  test "$(id -g)" = 10001
  test "$(awk '\''/^Uid:/ { print $2 }'\'' /proc/1/status)" = 10001
  pid_one=$(tr "\000" " " < /proc/1/cmdline)
  case "$pid_one" in
    *java*org.apache.catalina.startup.Bootstrap*start*) ;;
    *) echo "Unexpected PID 1 command: $pid_one" >&2; exit 1 ;;
  esac
  case "$pid_one" in
    *"-Djava.io.tmpdir=$CATALINA_HOME/temp"*) ;;
    *) echo "PID 1 does not use the approved Tomcat temp directory: $pid_one" >&2; exit 1 ;;
  esac

  test "${CATALINA_TMPDIR:-}" = "$CATALINA_HOME/temp"
  java_version=$(java -version 2>&1)
  java_major=$(printf "%s\n" "$java_version" \
    | sed -nE '\''1s/^[^"]*version "([0-9]+)([._][^"]*)?".*$/\1/p'\'')
  test "$java_major" = 17
  tomcat_version=$(catalina.sh version 2>&1)
  printf "%s\n" "$tomcat_version" \
    | grep -Fq '\''Server version: Apache Tomcat/10.1.59'\''

  test -d "$CATALINA_HOME/webapps/ROOT/WEB-INF/classes"
  test -d "$CATALINA_HOME/webapps/ROOT/WEB-INF/lib"
  test -z "$(find "$CATALINA_HOME" -type f -name "*.war" -print)"

  for immutable in \
    "$CATALINA_HOME/bin" \
    "$CATALINA_HOME/lib" \
    "$CATALINA_HOME/conf" \
    "$CATALINA_HOME/webapps" \
    "$CATALINA_HOME/webapps/ROOT" \
    "$CATALINA_HOME/webapps/ROOT/WEB-INF/classes" \
    "$CATALINA_HOME/webapps/ROOT/WEB-INF/lib" \
    /opt/cubitus/config \
    /opt/cubitus/licenses; do
    writable=$(find "$immutable" -writable -print -quit)
    test -z "$writable"
  done

  for directory in work temp logs; do
    probe="$CATALINA_HOME/$directory/.cubitus-write-probe-$$"
    : > "$probe"
    test -f "$probe"
    rm "$probe"
    test ! -e "$probe"
  done

  for directory in /tmp /var/tmp /run/lock \
    "$CATALINA_HOME" /opt/cubitus; do
    probe="$directory/.cubitus-forbidden-write-probe-$$"
    if (: > "$probe") 2>/dev/null; then
      rm -f "$probe"
      echo "Unexpected writable runtime directory: $directory" >&2
      exit 1
    fi
    test ! -e "$probe"
  done

  unexpected_writable_directories=$(find / -xdev -type d -writable \
    -print 2>/dev/null | while IFS= read -r directory; do
    case "$directory" in
      "$CATALINA_HOME/work"|"$CATALINA_HOME/work/"*|\
      "$CATALINA_HOME/temp"|"$CATALINA_HOME/temp/"*|\
      "$CATALINA_HOME/logs"|"$CATALINA_HOME/logs/"*) ;;
      *) printf "%s\n" "$directory" ;;
    esac
  done)
  test -z "$unexpected_writable_directories" || {
    printf "Unexpected writable root-filesystem directories:\n%s\n" \
      "$unexpected_writable_directories" >&2
    exit 1
  }

  cup_classes="$CATALINA_HOME/webapps/ROOT/WEB-INF/classes/java_cup"
  test -d "$cup_classes/runtime"
  expected_cup=$(printf "%s\n" \
    runtime/Scanner.class \
    runtime/Symbol.class \
    runtime/lr_parser.class \
    runtime/virtual_parse_stack.class)
  actual_cup=$(find "$cup_classes" -mindepth 1 -type f -printf "%P\n" \
    | LC_ALL=C sort)
  test "$actual_cup" = "$expected_cup"
  expected_cup_directories=runtime
  actual_cup_directories=$(find "$cup_classes" -mindepth 1 -type d \
    -printf "%P\n" | LC_ALL=C sort)
  test "$actual_cup_directories" = "$expected_cup_directories"
  test -z "$(find "$cup_classes" -mindepth 1 ! -type f ! -type d -print)"

  test -f /opt/cubitus/licenses/LICENSE.TXT
  test -f /opt/cubitus/licenses/CUP-10k-LICENSE.txt
  test -f /opt/cubitus/licenses/NIMBUS-JOSE-JWT-APACHE-2.0-LICENSE.txt
  test -f "$CATALINA_HOME/webapps/ROOT/META-INF/licenses/NIMBUS-JOSE-JWT-APACHE-2.0-LICENSE.txt"
  nimbus="$CATALINA_HOME/webapps/ROOT/WEB-INF/lib/nimbus-jose-jwt-10.10.jar"
  test -r "$nimbus"
  test "$(find "$CATALINA_HOME/webapps/ROOT/WEB-INF/lib" -maxdepth 1 -name "nimbus-jose-jwt*.jar" -print)" = "$nimbus"
  test -f "$CATALINA_HOME/LICENSE"
  test -f "$CATALINA_HOME/NOTICE"
  test -d /opt/java/openjdk/legal
  test -n "$(find /opt/java/openjdk/legal -type f -print -quit)"

  ! command -v mvn
  banned_files=$(find "$CATALINA_HOME" /opt/cubitus \
    -path "$cup_classes" -prune -o \
    -type f \( \
    -iname "mvn" -o \
    -iname "mvn.*" -o \
    -iname "mvnw" -o \
    -iname "mvnw.*" -o \
    -iname "maven-*" -o \
    -iname "*javacc*" -o \
    -iname "java-cup*.jar" -o \
    -path "*/java_cup/*" -o \
    -iname "*.java" -o \
    -iname "*.jj" -o \
    -iname "*.cup" -o \
    -iname "*workbench*" -o \
    -iname "*assembly*" -o \
    -iname "*demo*" -o \
    -iname "*pentaho-server*" -o \
    -iname "cubitus-client*" -o \
    -iname "mondrian-client*" -o \
    -iname "pentaho*-client*" \
  \) -print)
  test -z "$banned_files"
  banned_directories=$(find "$CATALINA_HOME" /opt/cubitus -type d \
    ! -path "$cup_classes" \
    ! -path "$cup_classes/runtime" \
    | grep -Ei "/(\.m2|repository|javacc|java_cup|workbench|assembl(y|ies)|demos?|examples?|pentaho[-_]server|client)(/|$)" \
    || true)
  test -z "$banned_directories"
'

compose logs --no-color cubitus > "$tmp/logs-before"
degraded_before=$(grep -Fc 'XMLA endpoint is in degraded mode' \
  "$tmp/logs-before" || true)
severity_pattern='(^|[[:space:]|])(WARN|ERROR)([[:space:]|:]|$)'
exception_pattern='(^|[^[:alnum:]_$])([[:alpha:]_$][[:alnum:]_$]*[.])*[[:alpha:]_$][[:alnum:]_$]*Exception(:[[:space:]]|$)'
stack_pattern='(^|[|])[[:space:]]+at[[:space:]]+[^[:space:]]+[(][^)]*[)]([[:space:]]|$)'
warn_error_before=$(grep -Ec "$severity_pattern" "$tmp/logs-before" || true)
exception_before=$(grep -Ec "$exception_pattern" "$tmp/logs-before" || true)
stack_before=$(grep -Ec "$stack_pattern" \
  "$tmp/logs-before" || true)
test "$degraded_before" -eq 1

for request_number in 1 2; do
  xmla_status=$(curl --silent --show-error \
    --output "$tmp/xmla-body-$request_number" \
    --dump-header "$tmp/xmla-headers-$request_number" \
    --write-out '%{http_code}' --request POST \
    "$endpoint/xmla")
  test "$xmla_status" = 401
  grep -Eqi '^www-authenticate:[[:space:]]*Bearer[[:space:]]*\r?$' \
    "$tmp/xmla-headers-$request_number"
  test ! -s "$tmp/xmla-body-$request_number"
done

compose logs --no-color cubitus > "$tmp/logs-after"
degraded_after=$(grep -Fc 'XMLA endpoint is in degraded mode' \
  "$tmp/logs-after" || true)
warn_error_after=$(grep -Ec "$severity_pattern" "$tmp/logs-after" || true)
exception_after=$(grep -Ec "$exception_pattern" "$tmp/logs-after" || true)
stack_after=$(grep -Ec "$stack_pattern" \
  "$tmp/logs-after" || true)
test "$degraded_after" -eq "$degraded_before"
test "$warn_error_after" -eq "$warn_error_before"
test "$exception_after" -eq "$exception_before"
test "$stack_after" -eq "$stack_before"

docker stop --time 20 "$container_id"
test "$(docker inspect --format '{{.State.Running}}' \
  "$container_id")" = false
test "$(docker inspect --format '{{.State.OOMKilled}}' \
  "$container_id")" = false
test "$(docker inspect --format '{{.State.ExitCode}}' \
  "$container_id")" -ne 137

secret_file="$tmp/cubitus_probe"
printf '%s' 'cubitus-secret-permission-probe' > "$secret_file"
chmod 0444 "$secret_file"
write_external_override "$secret_file"

compose up -d --force-recreate cubitus
compose exec -T cubitus sh -c '
    test "$(id -u)" = 10001
    test "$(id -g)" = 10001
    test -r /run/secrets/cubitus_probe
    test ! -w /run/secrets/cubitus_probe
    test "$(cat /run/secrets/cubitus_probe)" = cubitus-secret-permission-probe
  '

checked_cleanup
trap - EXIT
echo 'PASS: Docker Compose XMLA container runtime acceptance verified.'

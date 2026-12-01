#!/usr/bin/env bash
# Real PostgreSQL security-binding upgrade and JDBC roundtrip acceptance.
set -euo pipefail
set +x
cd "$(dirname "${BASH_SOURCE[0]}")/../../../.."

image=postgres:17.11-alpine3.24
resources=server/src/test/resources/org/cubitus/server/metadata/binding
shopt -s nullglob
runtime_libs=(server/target/cubitus-xmla-server-*/WEB-INF/lib)
shopt -u nullglob
if [[ ${#runtime_libs[@]} != 1 || ! -d ${runtime_libs[0]} || ! -d server/target/classes ]]; then
    echo 'Build the current reactor package first; expected one exploded server WAR and server/target/classes.' >&2
    exit 1
fi
docker image inspect "$image" >/dev/null
label="cubitus-binding-probe-$$-$(date +%s)"
network=
container=
probe_dir=
listed_resource() {
    local kind=$1 target=$2 rows id name match=
    if [[ $kind == container ]]; then
        rows=$(docker container ls --all --no-trunc --format '{{.ID}} {{.Names}}') || return 1
    else
        rows=$(docker network ls --no-trunc --format '{{.ID}} {{.Name}}') || return 1
    fi
    while read -r id name; do
        if [[ $name == "$label" || ( $target =~ ^[0-9a-f]{64}$ && $id == "$target" ) ]]; then
            [[ $id =~ ^[0-9a-f]{64}$ && ( -z $match || $match == "$id" ) ]] || return 1
            match=$id
        fi
    done <<< "$rows"
    printf '%s' "$match"
}
cleanup_resource() {
    local kind=$1 target=$2 listed details id owner after
    listed=$(listed_resource "$kind" "$target") || return 1
    [[ -n $listed ]] || return 0
    if [[ $kind == container ]]; then
        details=$(docker inspect --format '{{.Id}} {{index .Config.Labels "org.cubitus.acceptance"}}' "$listed" 2>/dev/null) || return 1
    else
        details=$(docker network inspect --format '{{.Id}} {{index .Labels "org.cubitus.acceptance"}}' "$listed" 2>/dev/null) || return 1
    fi
    read -r id owner <<< "$details"
    [[ $id == "$listed" && $owner == "$label" ]] || return 1
    if [[ $kind == container ]]; then
        docker rm --force "$id" >/dev/null || return 1
    else
        docker network rm "$id" >/dev/null || return 1
    fi
    after=$(listed_resource "$kind" "$id") || return 1
    [[ -z $after ]]
}
cleanup() {
    local status=$? cleanup_status=0
    trap - EXIT INT TERM
    # A Docker command may create the resource and fail before returning its ID.
    # Resolve that exact unique name and verify ownership before any removal.
    cleanup_resource container "${container:-$label}" || cleanup_status=1
    cleanup_resource network "${network:-$label}" || cleanup_status=1
    if [[ -n $probe_dir ]]; then
        rm -f "$probe_dir/CubitusBindingMigrate.class" "$probe_dir/CubitusBindingPostgresProbe.class" "$probe_dir/CubitusBindingPostgresProbe\$1.class"
        rmdir "$probe_dir" || cleanup_status=1
    fi
    printf 'Disposable PostgreSQL cleanup status: %s\n' "$cleanup_status"
    if (( cleanup_status != 0 )); then status=1; fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
probe_dir=$(mktemp -d "${TMPDIR:-/tmp}/cubitus-binding-runner.XXXXXXXX")
classpath="server/src/main/resources:server/target/classes:${runtime_libs[0]}/*"
javac -proc:none -cp "$classpath" -d "$probe_dir" "$resources/CubitusBindingMigrate.java" "$resources/CubitusBindingPostgresProbe.java"
classpath="$probe_dir:$classpath"
network=$(docker network create --internal --label "org.cubitus.acceptance=$label" "$label")
[[ $network =~ ^[0-9a-f]{64}$ ]]
container=$(docker run --detach --pull never --name "$label" --network "$network" --read-only \
    --memory 512m --pids-limit 128 --shm-size 64m \
    --tmpfs /var/lib/postgresql/data:rw,nosuid,noexec,size=192m \
    --tmpfs /var/run/postgresql:rw,nosuid,noexec,size=16m --tmpfs /tmp:rw,nosuid,noexec,size=16m \
    --label "org.cubitus.acceptance=$label" --env POSTGRES_HOST_AUTH_METHOD=trust --env POSTGRES_DB=postgres "$image")
[[ $container =~ ^[0-9a-f]{64}$ ]]
deadline=$((SECONDS + 45))
until docker exec "$container" pg_isready -U postgres -d postgres >/dev/null 2>&1; do
    if (( SECONDS >= deadline )); then docker logs "$container" >&2; exit 1; fi
    sleep 1
done
probe_ip=$(docker inspect --format '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$container")
[[ $probe_ip =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]]
url() { printf 'jdbc:postgresql://%s:5432/%s?connectTimeout=5&socketTimeout=10' "$probe_ip" "$1"; }
migrate() { timeout 60s java -cp "$classpath" CubitusBindingMigrate "$1" "$(url "$2")"; }
sql() { docker exec -i "$container" psql -X -v ON_ERROR_STOP=1 -U postgres -d "$1"; }
docker exec "$container" createdb -U postgres fresh
migrate all fresh
echo 'PASS real migration runner fresh V001-V012'
docker exec "$container" createdb -U postgres legacy
migrate v9 legacy
sql legacy < "$resources/v009-fixture.sql" >/dev/null
docker exec "$container" createdb -U postgres --template legacy upgraded
migrate all upgraded
sql upgraded < "$resources/v011-assert.sql" >/dev/null
timeout 60s java -cp "$classpath" CubitusBindingPostgresProbe "$(url upgraded)"
echo 'PASS populated V009-to-V012 upgrade and JDBC model/security roundtrip'
for case_name in alias wrong_hierarchy wrong_case malformed ambiguous_dot; do
    db_name="negative_${case_name}"
    docker exec "$container" createdb -U postgres --template legacy "$db_name"
    case "$case_name" in
        alias) value='[Buyer].[Name].&[A]' ;;
        wrong_hierarchy) value='[Customer].[Other].&[A]' ;;
        wrong_case) value='[customer].[Name].&[A]' ;;
        malformed) value='[Customer].[Name].&[A' ;;
        ambiguous_dot)
            docker exec "$container" psql -X -v ON_ERROR_STOP=1 -U postgres -d "$db_name" -c "UPDATE cubitus_dimension SET name='Customer.Region', definition_version=definition_version+1 WHERE id=probe_id('dimension')" >/dev/null
            value='[Customer.Region.Name].&[A]' ;;
    esac
    # Value is one of the fixed literals above, never user input.
    docker exec "$container" psql -X -v ON_ERROR_STOP=1 -U postgres -d "$db_name" \
        -c "UPDATE cubitus_security_member SET unique_name = '$value' WHERE permission_id = probe_id('global-attribute')" >/dev/null
    migrate expectfail "$db_name"
    echo "PASS negative upgrade $case_name"
done
echo 'PASS isolated PostgreSQL fresh, upgrade, negative rollback, and JDBC probes'

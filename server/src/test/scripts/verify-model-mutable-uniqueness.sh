#!/usr/bin/env bash
# Narrow real-PostgreSQL constraint regression, not full Task 11 acceptance.
set +x
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../../../.."

image=postgres:17.11-alpine3.24
# Never pull/build, publish ports, mount host data, or touch an existing Compose project.
docker image inspect "$image" >/dev/null
probe_container=
cleanup() {
  local status=$?
  trap - EXIT
  if [[ $probe_container =~ ^[0-9a-f]{64}$ ]]; then
    docker rm --force "$probe_container" >/dev/null || status=1
  fi
  exit "$status"
}
trap cleanup EXIT
probe_container=$(docker run --detach --pull never --network none --read-only \
  --memory 512m --pids-limit 128 --shm-size 64m \
  --tmpfs /var/lib/postgresql/data:rw,nosuid,noexec,size=192m \
  --tmpfs /var/run/postgresql:rw,nosuid,noexec,size=16m \
  --tmpfs /tmp:rw,nosuid,noexec,size=16m \
  --label org.cubitus.acceptance=task7-mutable-uniqueness \
  --env POSTGRES_HOST_AUTH_METHOD=trust --env POSTGRES_DB=cubitus_uniqueness "$image")
[[ $probe_container =~ ^[0-9a-f]{64}$ ]]
deadline=$((SECONDS + 45))
until docker exec "$probe_container" sh -c \
  'test "$(cat /proc/1/comm)" = postgres && pg_isready -U postgres -d cubitus_uniqueness' >/dev/null 2>&1; do
  if (( SECONDS >= deadline )); then
    docker logs "$probe_container" >&2
    echo 'Disposable PostgreSQL did not become ready within 45 seconds.' >&2
    exit 1
  fi
  sleep 1
done

migration_root=server/src/main/resources/org/cubitus/server/metadata/migrations
for migration in V001__metadata_foundation.sql V002__server_administrators.sql \
  V003__operational_permissions.sql V004__managed_datasources.sql \
  V005__datasource_views.sql V006__multidimensional_model.sql; do
  docker exec -i "$probe_container" psql -X -v ON_ERROR_STOP=1 -U postgres -d cubitus_uniqueness \
    < "$migration_root/$migration"
done
docker exec -i "$probe_container" psql -X -v ON_ERROR_STOP=1 -U postgres -d cubitus_uniqueness \
  < server/src/test/resources/org/cubitus/server/model/mutable-uniqueness.sql
echo 'Task 7 real PostgreSQL mutable-uniqueness regression passed.'

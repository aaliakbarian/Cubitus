#!/usr/bin/env bash
set -euo pipefail

if (( $# != 0 )); then
  echo "usage: $0" >&2
  exit 1
fi

cd "$(dirname "${BASH_SOURCE[0]}")/../../../.."
for command in docker python3 mktemp rm; do
  command -v "$command" >/dev/null || { echo "missing prerequisite: $command" >&2; exit 1; }
done

temp_dir=$(mktemp -d /tmp/cubitus-compose-config.XXXXXXXX)
case "$temp_dir" in
  /tmp/cubitus-compose-config.????????) ;;
  *) echo "unexpected temporary directory: $temp_dir" >&2; exit 1 ;;
esac
trap 'rm -rf -- "$temp_dir"' EXIT

env -u CUBITUS_HOST_PORT docker compose --project-name cubitus-compose-contract --env-file /dev/null -f compose.yaml config --format json > "$temp_dir/unset.json"
CUBITUS_HOST_PORT= docker compose --project-name cubitus-compose-contract --env-file /dev/null -f compose.yaml config --format json > "$temp_dir/empty.json"
CUBITUS_HOST_PORT=18080 docker compose --project-name cubitus-compose-contract --env-file /dev/null -f compose.yaml config --format json > "$temp_dir/alternate.json"
CUBITUS_HOST_PORT=18080 \
KEYCLOAK_HOST_PORT=18081 \
KC_BOOTSTRAP_ADMIN_USERNAME=task4-admin-placeholder \
KC_BOOTSTRAP_ADMIN_PASSWORD=task4-bootstrap-placeholder \
CUBITUS_TEST_SUBJECT_A_PASSWORD=task4-subject-a-placeholder \
CUBITUS_TEST_SUBJECT_B_PASSWORD=task4-subject-b-placeholder \
CUBITUS_TEST_SUBJECT_C_PASSWORD=task4-subject-c-placeholder \
CUBITUS_TEST_SUBJECT_D_PASSWORD=task4-subject-d-placeholder \
docker compose --project-name cubitus-compose-contract --env-file /dev/null \
  -f compose.yaml --profile security config --format json > "$temp_dir/security.json"

python3 -B -I - "$temp_dir" <<'PY'
import json
import pathlib
import sys

def assert_model(model: dict, published: str) -> None:
    """Assert the exact approved single-service Compose model."""
    assert set(model["services"]) == {"cubitus"}
    service = model["services"]["cubitus"]
    assert len(service["ports"]) == 1
    port = service["ports"][0]
    assert port["host_ip"] == "127.0.0.1"
    assert port["published"] == published, f"expected published {published}, got {port['published']}"
    assert port["target"] == 8080
    assert port["protocol"] == "tcp"
    assert "container_name" not in service
    assert not model.get("volumes")
    assert set(model.get("networks", {})) == {"default"}
    assert model["networks"]["default"]["name"] == "cubitus-compose-contract_default"
    assert not model["networks"]["default"].get("external", False)
    assert set(service.get("networks", {})) == {"default"}

for name, published in (("unset", "8080"), ("empty", "8080"), ("alternate", "18080")):
    with (pathlib.Path(sys.argv[1]) / f"{name}.json").open() as file:
        assert_model(json.load(file), published)

with (pathlib.Path(sys.argv[1]) / "security.json").open() as file:
    security_model = json.load(file)

assert set(security_model["services"]) == {"cubitus", "keycloak"}
assert not security_model.get("volumes")
assert set(security_model.get("networks", {})) == {"default"}
assert security_model["networks"]["default"]["name"] == "cubitus-compose-contract_default"

cubitus = security_model["services"]["cubitus"]
assert "depends_on" not in cubitus
assert cubitus["environment"] == {
    "CUBITUS_OIDC_AUDIENCE": "cubitus",
    "CUBITUS_OIDC_ISSUER": "http://localhost:18081/realms/cubitus",
    "CUBITUS_OIDC_JWKS_URI": "http://keycloak:8080/realms/cubitus/protocol/openid-connect/certs",
    "CUBITUS_OIDC_JWS_ALGORITHMS": "RS256",
}

keycloak = security_model["services"]["keycloak"]
assert keycloak["image"] == "quay.io/keycloak/keycloak:26.8.2"
assert keycloak["profiles"] == ["security"]
assert keycloak["command"] == ["start-dev", "--import-realm"]
assert int(keycloak["mem_limit"]) == 1024 * 1024 * 1024
assert "container_name" not in keycloak
assert "depends_on" not in keycloak
assert "restart" not in keycloak
assert set(keycloak.get("networks", {})) == {"default"}
assert len(keycloak["ports"]) == 1
keycloak_port = keycloak["ports"][0]
assert keycloak_port == {
    "mode": "ingress",
    "target": 8080,
    "published": "18081",
    "protocol": "tcp",
    "host_ip": "127.0.0.1",
}
assert all(port["target"] != 9000 for port in keycloak["ports"])
assert keycloak["environment"] == {
    "CUBITUS_TEST_SUBJECT_A_PASSWORD": "task4-subject-a-placeholder",
    "CUBITUS_TEST_SUBJECT_B_PASSWORD": "task4-subject-b-placeholder",
    "CUBITUS_TEST_SUBJECT_C_PASSWORD": "task4-subject-c-placeholder",
    "CUBITUS_TEST_SUBJECT_D_PASSWORD": "task4-subject-d-placeholder",
    "KC_BOOTSTRAP_ADMIN_PASSWORD": "task4-bootstrap-placeholder",
    "KC_BOOTSTRAP_ADMIN_USERNAME": "task4-admin-placeholder",
    "KC_HEALTH_ENABLED": "true",
    "KC_HOSTNAME": "http://localhost:18081",
}
assert len(keycloak["volumes"]) == 1
realm_mount = keycloak["volumes"][0]
assert realm_mount["type"] == "bind"
assert realm_mount["target"] == "/opt/keycloak/data/import/cubitus-realm.json"
assert realm_mount["read_only"] is True
assert realm_mount["source"].endswith("/server/src/test/resources/security/keycloak/cubitus-realm.json")
assert keycloak["healthcheck"] == {
    "test": [
        "CMD",
        "bash",
        "-c",
        "exec 3<>/dev/tcp/127.0.0.1/9000 && "
        "printf 'GET /health/ready HTTP/1.1\\r\\nHost: localhost\\r\\nConnection: close\\r\\n\\r\\n' >&3 && "
        "read -r status <&3 && [[ $$status == *' 200 '* ]]",
    ],
    "timeout": "3s",
    "interval": "5s",
    "retries": 24,
    "start_period": "30s",
}

realm_path = pathlib.Path("server/src/test/resources/security/keycloak/cubitus-realm.json")
with realm_path.open() as file:
    realm = json.load(file)

assert realm["realm"] == "cubitus"
assert realm["enabled"] is True
assert len(realm["clients"]) == 1
client = realm["clients"][0]
assert client["clientId"] == "cubitus"
assert client["publicClient"] is True
assert client["directAccessGrantsEnabled"] is True
assert client["standardFlowEnabled"] is False
assert "secret" not in client
assert len(client["protocolMappers"]) == 1
audience_mapper = client["protocolMappers"][0]
assert audience_mapper["protocolMapper"] == "oidc-audience-mapper"
assert audience_mapper["config"]["included.client.audience"] == "cubitus"
assert audience_mapper["config"]["access.token.claim"] == "true"

expected_users = {
    "subject-a": ("11111111-1111-1111-1111-111111111111", "Subject", "A", "${CUBITUS_TEST_SUBJECT_A_PASSWORD}"),
    "subject-b": ("22222222-2222-2222-2222-222222222222", "Subject", "B", "${CUBITUS_TEST_SUBJECT_B_PASSWORD}"),
    "subject-c": ("33333333-3333-3333-3333-333333333333", "Subject", "C", "${CUBITUS_TEST_SUBJECT_C_PASSWORD}"),
    "subject-d": ("44444444-4444-4444-4444-444444444444", "Subject", "D", "${CUBITUS_TEST_SUBJECT_D_PASSWORD}"),
}
assert {user["username"] for user in realm["users"]} == set(expected_users)
for user in realm["users"]:
    expected_id, expected_first_name, expected_last_name, expected_password = expected_users[user["username"]]
    assert user["id"] == expected_id
    assert user["enabled"] is True
    assert user["firstName"] == expected_first_name
    assert user["lastName"] == expected_last_name
    assert user["email"] == f'{user["username"]}@example.test'
    assert user["emailVerified"] is True
    assert user["requiredActions"] == []
    assert user["credentials"] == [{"type": "password", "value": expected_password, "temporary": False}]

for forbidden_key in ("roles", "realmRoles", "clientRoles", "groups"):
    assert forbidden_key not in realm
    assert all(forbidden_key not in user for user in realm["users"])
assert "clientScopes" not in realm
assert "defaultRoles" not in realm

print("PASS: Compose port contract")
print("PASS: Keycloak security profile contract")
PY

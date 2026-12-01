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
export CUBITUS_METADATA_PASSWORD=task5-secret-sentinel
export CUBITUS_METADATA_MASTER_KEY=task5-secret-sentinel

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
import subprocess

def assert_model(model: dict, published: str) -> None:
    """Assert the managed foundation without starting services."""
    assert set(model["services"]) == {"cubitus", "metadata-postgres"}
    assert_metadata(model)
    service = model["services"]["cubitus"]
    assert len(service["ports"]) == 1
    port = service["ports"][0]
    assert port["host_ip"] == "127.0.0.1"
    assert port["published"] == published, f"expected published {published}, got {port['published']}"
    assert port["target"] == 8080
    assert port["protocol"] == "tcp"
    assert "container_name" not in service
    assert set(model.get("networks", {})) == {"default"}
    assert model["networks"]["default"]["name"] == "cubitus-compose-contract_default"
    assert not model["networks"]["default"].get("external", False)
    assert set(service.get("networks", {})) == {"default"}

def assert_metadata(model: dict) -> None:
    database = model["services"]["metadata-postgres"]
    cubitus = model["services"]["cubitus"]
    assert database["image"] == "postgres:17.11-alpine3.24"
    assert not database.get("ports")
    assert not database.get("profiles")
    assert "container_name" not in database
    assert int(database["mem_limit"]) == 512 * 1024 * 1024
    assert database["healthcheck"]["test"] == ["CMD-SHELL", "pg_isready -U cubitus -d cubitus"]
    assert database["environment"] == {
        "POSTGRES_DB": "cubitus", "POSTGRES_USER": "cubitus",
        "POSTGRES_PASSWORD_FILE": "/run/secrets/metadata-password",
    }
    assert cubitus["depends_on"] == {"metadata-postgres": {"condition": "service_healthy", "required": True}}
    assert cubitus["environment"]["CUBITUS_METADATA_MODE"] == "managed"
    assert cubitus["environment"]["CUBITUS_METADATA_JDBC_URL"] == "jdbc:postgresql://metadata-postgres:5432/cubitus"
    assert cubitus["environment"]["CUBITUS_METADATA_JDBC_USER"] == "cubitus"
    assert cubitus["environment"]["CUBITUS_METADATA_PASSWORD_FILE"] == "/run/secrets/metadata-password"
    assert cubitus["environment"]["CUBITUS_METADATA_MASTER_KEY_FILE"] == "/run/secrets/metadata-master-key"
    assert {"source": "metadata-master-key", "target": "/run/secrets/metadata-master-key", "mode": "0400"} in cubitus["secrets"]
    assert model["secrets"]["metadata-master-key"]["file"].endswith("/metadata-master-key")
    # Compose secrets are mounted read-only. Reject a second writable mount over either secret.
    for service in (database, cubitus):
        for mount in service.get("volumes", []):
            assert mount["target"] not in ("/run", "/run/secrets", "/run/secrets/metadata-password", "/run/secrets/metadata-master-key")
        for key, value in service.get("environment", {}).items():
            if any(word in key.upper() for word in ("PASSWORD", "MASTER_KEY")):
                assert key.endswith("_FILE") and value.startswith("/run/secrets/")
        assert "task5-secret-sentinel" not in json.dumps(service.get("command", []))
        assert "task5-secret-sentinel" not in json.dumps(service.get("environment", {}))
    for service in (database, cubitus):
        assert {"source": "metadata-password", "target": "/run/secrets/metadata-password"} in service["secrets"]
        assert set(service["networks"]) == {"default"}
    assert "metadata-password" in model["secrets"]
    assert model["secrets"]["metadata-password"]["file"].endswith("/metadata-password")
    assert "metadata-data" in model["volumes"]
    volume = model["volumes"]["metadata-data"]
    assert volume["name"] == "cubitus-compose-contract_metadata-data"
    assert not volume.get("external", False)
    assert database["volumes"] == [{"type": "volume", "source": "metadata-data", "target": "/var/lib/postgresql/data", "volume": {}}]

for name, published in (("unset", "8080"), ("empty", "8080"), ("alternate", "18080")):
    with (pathlib.Path(sys.argv[1]) / f"{name}.json").open() as file:
        assert_model(json.load(file), published)

with (pathlib.Path(sys.argv[1]) / "security.json").open() as file:
    security_model = json.load(file)

assert set(security_model["services"]) == {"cubitus", "metadata-postgres", "keycloak", "keycloak-postgres"}
assert_metadata(security_model)
assert set(security_model.get("networks", {})) == {"default"}
assert security_model["networks"]["default"]["name"] == "cubitus-compose-contract_default"

cubitus = security_model["services"]["cubitus"]
assert cubitus["environment"] == {
    "CUBITUS_METADATA_MODE": "managed",
    "CUBITUS_METADATA_JDBC_URL": "jdbc:postgresql://metadata-postgres:5432/cubitus",
    "CUBITUS_METADATA_JDBC_USER": "cubitus",
    "CUBITUS_METADATA_PASSWORD_FILE": "/run/secrets/metadata-password",
    "CUBITUS_METADATA_MASTER_KEY_FILE": "/run/secrets/metadata-master-key",
    "CUBITUS_OIDC_AUDIENCE": "cubitus",
    "CUBITUS_OIDC_ISSUER": "http://localhost:18081/realms/cubitus",
    "CUBITUS_OIDC_JWKS_URI": "http://keycloak:8080/realms/cubitus/protocol/openid-connect/certs",
    "CUBITUS_OIDC_JWS_ALGORITHMS": "RS256",
    "CUBITUS_BOOTSTRAP_USERNAME": "cubitus-admin",
    "CUBITUS_BOOTSTRAP_PASSWORD_FILE": "/run/secrets/bootstrap-user-password",
    "CUBITUS_KEYCLOAK_BASE_URI": "http://keycloak:8080",
    "CUBITUS_KEYCLOAK_REALM": "cubitus",
    "CUBITUS_KEYCLOAK_ADMIN_USERNAME": "task4-admin-placeholder",
    "CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE": "/run/secrets/keycloak-admin-password",
}

keycloak = security_model["services"]["keycloak"]
assert keycloak["image"] == "quay.io/keycloak/keycloak:26.8.2"
assert keycloak["profiles"] == ["security"]
assert keycloak["command"] == ["start-dev", "--import-realm"]
assert int(keycloak["mem_limit"]) == 1024 * 1024 * 1024
assert "container_name" not in keycloak
assert keycloak["depends_on"] == {"keycloak-postgres": {"condition": "service_healthy", "required": True}}
assert keycloak["entrypoint"] == ["/bin/bash", "/opt/keycloak/conf/cubitus-secrets.sh"]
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
    "KC_BOOTSTRAP_ADMIN_USERNAME": "task4-admin-placeholder",
    "KC_HEALTH_ENABLED": "true",
    "KC_HOSTNAME": "http://localhost:18081",
    "KC_DB": "postgres",
    "KC_DB_URL": "jdbc:postgresql://keycloak-postgres:5432/keycloak",
    "KC_DB_USERNAME": "keycloak",
}
assert len(keycloak["volumes"]) == 2
realm_mount = next(mount for mount in keycloak["volumes"] if mount["target"].endswith("cubitus-realm.json"))
assert realm_mount["type"] == "bind"
assert realm_mount["target"] == "/opt/keycloak/data/import/cubitus-realm.json"
assert realm_mount["read_only"] is True
assert realm_mount["source"].endswith("/server/src/test/resources/security/keycloak/cubitus-realm.json")
secret_loader = next(mount for mount in keycloak["volumes"] if mount["target"].endswith("cubitus-secrets.sh"))
assert secret_loader["read_only"] is True
database = security_model["services"]["keycloak-postgres"]
assert database["profiles"] == ["security"]
assert database["image"] == "postgres:17.11-alpine3.24"
assert not database.get("ports")
assert "container_name" not in database
assert int(database["mem_limit"]) == 512 * 1024 * 1024
assert database["environment"] == {
    "POSTGRES_DB": "keycloak", "POSTGRES_USER": "keycloak",
    "POSTGRES_PASSWORD_FILE": "/run/secrets/keycloak-db-password",
}
assert database["healthcheck"]["test"] == ["CMD-SHELL", "pg_isready -U keycloak -d keycloak"]
assert database["volumes"] == [{"type": "volume", "source": "keycloak-data", "target": "/var/lib/postgresql/data", "volume": {}}]
assert security_model["volumes"]["keycloak-data"]["name"] == "cubitus-compose-contract_keycloak-data"
assert not security_model["volumes"]["keycloak-data"].get("external", False)
assert database["secrets"] == [{"source": "keycloak-db-password", "target": "/run/secrets/keycloak-db-password"}]
for service in security_model["services"].values():
    assert "container_name" not in service
    for secret in service.get("secrets", []):
        assert secret["target"] == "/run/secrets/" + secret["source"]
        assert secret["source"] in security_model["secrets"]
    for value in service.get("environment", {}).values():
        assert "task4-bootstrap-placeholder" not in value
        assert "task4-subject-" not in value
assert {secret["source"] for secret in cubitus["secrets"]} == {"metadata-password", "metadata-master-key", "bootstrap-user-password", "keycloak-admin-password"}
assert {secret["source"] for secret in keycloak["secrets"]} == {
    "keycloak-db-password", "keycloak-admin-password",
    "subject-a-password", "subject-b-password", "subject-c-password", "subject-d-password",
}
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
print("PASS: PostgreSQL managed metadata contract")
tracked = subprocess.check_output(["git", "ls-files", "-z"], text=True).split("\0")
assert not any(path and (pathlib.PurePosixPath(path).name == ".env" or pathlib.PurePosixPath(path).name.startswith(".env.")) for path in tracked)
print("PASS: Read-only file-delivered metadata credentials and versioned AES master key")
print("PASS: Keycloak security profile contract")
PY

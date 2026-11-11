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
print("PASS: Compose port contract")
PY

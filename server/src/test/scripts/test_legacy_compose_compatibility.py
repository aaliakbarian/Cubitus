#!/usr/bin/env python3
"""Static contracts for external-catalog regression topologies."""

import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[4]


class LegacyComposeModelTest(unittest.TestCase):
    def test_hello_world_replaces_managed_cubitus_configuration(self):
        with tempfile.TemporaryDirectory(prefix="cubitus-legacy-compose-") as directory:
            environment = os.environ.copy()
            environment.update({
                "CUBITUS_HOST_PORT": "18080",
                "KEYCLOAK_HOST_PORT": "18081",
                "HELLO_WORLD_DB_NAME": "hello_world",
                "HELLO_WORLD_DB_USER": "cubitus_test",
                "HELLO_WORLD_DB_PASSWORD": "not-a-committed-secret",
                "HELLO_WORLD_CONFIG_DIR": directory,
            })
            result = subprocess.run(
                [
                    "docker", "compose", "--project-name", "cubitus-legacy-contract",
                    "-f", "compose.yaml", "-f", "compose.hello-world.yaml",
                    "--profile", "security", "config", "--format", "json",
                ],
                cwd=ROOT,
                env=environment,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(0, result.returncode, result.stderr)
            model = json.loads(result.stdout)

        cubitus = model["services"]["cubitus"]
        self.assertEqual("external", cubitus["environment"]["CUBITUS_METADATA_MODE"])
        self.assertNotIn("CUBITUS_METADATA_JDBC_URL", cubitus["environment"])
        self.assertNotIn("CUBITUS_METADATA_MASTER_KEY_FILE", cubitus["environment"])
        self.assertEqual(
            {"postgres": {"condition": "service_healthy", "required": True}},
            cubitus["depends_on"],
        )
        self.assertFalse(cubitus.get("secrets"))
        self.assertEqual("127.0.0.1", cubitus["ports"][0]["host_ip"])
        self.assertEqual("18080", cubitus["ports"][0]["published"])
        self.assertEqual(8080, cubitus["ports"][0]["target"])


class LegacyVerifierContractTest(unittest.TestCase):
    def test_degraded_verifier_uses_external_mode_and_scoped_cleanup(self):
        source = (ROOT / "server/src/test/scripts/verify-container.sh").read_text()
        self.assertIn("CUBITUS_METADATA_MODE: external", source)
        self.assertIn("depends_on: !override {}", source)
        self.assertIn("secrets: !override []", source)
        self.assertIn("build --pull --no-cache cubitus", source)
        self.assertIn("compose up -d cubitus", source)
        self.assertIn("docker volume ls -q", source)
        self.assertIn('evidence="$tmp/evidence"', source)
        self.assertNotIn("/tmp/cubitus-docker-maven-home/evidence", source)

    def test_security_verifier_names_only_legacy_services_at_startup(self):
        source = (ROOT / "server/src/test/scripts/verify-security.sh").read_text()
        self.assertIn(
            "compose --profile security up -d --wait --wait-timeout 180",
            source,
        )
        self.assertIn("postgres cubitus keycloak keycloak-postgres", source)


if __name__ == "__main__":
    unittest.main()

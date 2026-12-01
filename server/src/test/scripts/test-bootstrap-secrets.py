#!/usr/bin/env python3
"""Exercise actual shell loading and acceptance setup without running Docker."""
import json
import os
from pathlib import Path
import stat
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[4]
LOADER = ROOT / "server/src/test/resources/security/keycloak/cubitus-secrets.sh"
ACCEPTANCE = ROOT / "server/src/test/scripts/verify-security.sh"
FILE_NAMES = {
    "CUBITUS_METADATA_PASSWORD_FILE": "metadata-password",
    "CUBITUS_KEYCLOAK_DB_PASSWORD_FILE": "keycloak-db-password",
    "CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE": "keycloak-admin-password",
    "CUBITUS_BOOTSTRAP_PASSWORD_FILE": "bootstrap-user-password",
    **{f"CUBITUS_TEST_SUBJECT_{letter}_PASSWORD_FILE": f"subject-{letter.lower()}-password"
       for letter in "ABCD"},
}


class ShellLoaderTest(unittest.TestCase):
    def load(self, content):
        with tempfile.TemporaryDirectory(prefix="cubitus-secret-contract-") as directory:
            Path(directory, "password").write_bytes(content)
            script = r'''
set -euo pipefail
source "$1"
run() {
  local secret_root="$2"
  load_secret ACTUAL password
  printf '%s' "$ACTUAL"
}
run "$1" "$2"
'''
            return subprocess.run(["bash", "-c", script, "contract", str(LOADER), directory],
                                  capture_output=True, check=False)

    def test_source_does_not_start_keycloak_or_read_secrets(self):
        result = subprocess.run(["bash", "-c", 'source "$1"', "contract", str(LOADER)],
                                capture_output=True, check=False)
        self.assertEqual(0, result.returncode, result.stderr.decode())
        self.assertEqual(b"", result.stdout)

    def test_accepts_no_lf_or_crlf_terminator_and_preserves_spaces(self):
        for ending in (b"", b"\n", b"\r\n"):
            with self.subTest(ending=ending):
                result = self.load(b" password " + ending)
                self.assertEqual(0, result.returncode, result.stderr.decode())
                self.assertEqual(b" password ", result.stdout)

    def test_rejects_embedded_bare_repeated_line_breaks_and_nul(self):
        for content in (b"", b"\n", b"\r\n", b"secret\r", b"secret\nother", b"secret\r\nother",
                        b"secret\rother", b"secret\n\n", b"secret\r\n\r\n", b"secret\0other"):
            with self.subTest(content=content):
                result = self.load(content)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual(b"", result.stdout)
                self.assertNotIn(b"secret\r", result.stderr)
                self.assertNotIn(b"secret\nother", result.stderr)

    def test_limits_password_before_optional_terminator(self):
        for ending in (b"", b"\n", b"\r\n"):
            result = self.load(b"x" * 4096 + ending)
            self.assertEqual(0, result.returncode, result.stderr.decode())
            self.assertEqual(b"x" * 4096, result.stdout)
        self.assertNotEqual(0, self.load(b"x" * 4097).returncode)


class AcceptanceSetupTest(unittest.TestCase):
    def test_acceptance_preflights_actual_runtime_uid_readability_without_broad_permissions(self):
        source = ACCEPTANCE.read_text()
        self.assertIn("prepare_secret_for_uid", source)
        self.assertIn("assert_secret_readable", source)
        self.assertIn("quay.io/keycloak/keycloak:26.8.2", source)
        self.assertIn("1000:0", source)
        self.assertIn("chmod 0400", source)
        self.assertIn("test -r /run/cubitus-secret", source)
        secret_setup = source[source.index("prepare_secret_for_uid"):source.index("started=1")]
        self.assertNotIn("chmod 0444", secret_setup)

    def test_actual_setup_exports_private_temporary_files_and_matching_fixture_passwords(self):
        source = ACCEPTANCE.read_text()
        # Execute the real setup block, ending before any image/service operations.
        setup = source[source.index("random_secret() {"):source.index("validator=server/")]
        with tempfile.TemporaryDirectory(prefix="cubitus-acceptance-contract-") as directory:
            script = "set -euo pipefail\numask 077\ntmp=$1\n" + setup + r'''
python3 -B -c 'import json, os; print(json.dumps({key: os.environ.get(key) for key in (
    "CUBITUS_METADATA_PASSWORD_FILE", "CUBITUS_KEYCLOAK_DB_PASSWORD_FILE",
    "CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE", "CUBITUS_BOOTSTRAP_PASSWORD_FILE",
    "CUBITUS_TEST_SUBJECT_A_PASSWORD_FILE", "CUBITUS_TEST_SUBJECT_B_PASSWORD_FILE",
    "CUBITUS_TEST_SUBJECT_C_PASSWORD_FILE", "CUBITUS_TEST_SUBJECT_D_PASSWORD_FILE")}))'
for letter in A B C D; do
  file_variable="CUBITUS_TEST_SUBJECT_${letter}_PASSWORD_FILE"
  password_variable="CUBITUS_TEST_SUBJECT_${letter}_PASSWORD"
  test "$( < "${!file_variable}")" = "${!password_variable}"
done
'''
            environment = {key: value for key, value in os.environ.items() if key not in FILE_NAMES}
            result = subprocess.run(["bash", "-c", script, "contract", directory], env=environment,
                                    capture_output=True, text=True, check=False)
            self.assertEqual(0, result.returncode, result.stderr)
            paths = json.loads(result.stdout)
            self.assertEqual(set(FILE_NAMES), set(paths))
            for variable, name in FILE_NAMES.items():
                with self.subTest(variable=variable):
                    self.assertEqual(str(Path(directory, name)), paths[variable])
                    path = Path(paths[variable])
                    self.assertEqual(0o600, stat.S_IMODE(path.stat().st_mode))
                    self.assertTrue(path.read_bytes().strip())
            self.assertEqual(0o700, stat.S_IMODE(Path(directory).stat().st_mode))


    def test_redactor_covers_all_mounted_secret_file_values(self):
        source = ACCEPTANCE.read_text()
        setup = source[source.index("random_secret() {"):source.index("validator=server/")]
        redact = source[source.index("redact() {"):source.index("\ncleanup() {")]
        with tempfile.TemporaryDirectory(prefix="cubitus-redaction-contract-") as directory:
            script = "set -euo pipefail\numask 077\ntmp=$1\n" + setup + redact + "\n"
            script += "for variable in " + " ".join(FILE_NAMES) + "; do cat \"${!variable}\"; done > \"$tmp/redaction-input\"\n"
            script += "chmod 000 \"$CUBITUS_KEYCLOAK_DB_PASSWORD_FILE\" \"$CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE\"\n"
            script += "cat \"$tmp/redaction-input\" | redact\n"
            environment = {key: value for key, value in os.environ.items() if key not in FILE_NAMES}
            result = subprocess.run(["bash", "-c", script, "contract", directory], env=environment,
                                    capture_output=True, text=True, check=False)
            self.assertEqual(0, result.returncode, result.stderr)
            for name in ("keycloak-db-password", "keycloak-admin-password"):
                Path(directory, name).chmod(0o600)
            for name in FILE_NAMES.values():
                value = Path(directory, name).read_text().strip()
                self.assertNotIn(value, result.stdout)
            self.assertEqual(8, result.stdout.count("[REDACTED]"))
            self.assertIn("CUBITUS_KEYCLOAK_DB_PASSWORD_REDACTION_FILE", source)
            self.assertIn("CUBITUS_KEYCLOAK_ADMIN_PASSWORD_REDACTION_FILE", source)


if __name__ == "__main__":
    unittest.main()

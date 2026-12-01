#!/usr/bin/env python3
"""Tests for the credential-free Phase 3 managed acceptance contract."""

import importlib.util
import json
import re
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[4]
PARSER = ROOT / "server/src/test/scripts/verify-managed-ddl-response.py"
FIXTURES = ROOT / "server/src/test/resources/managed"
COMPOSE = ROOT / "compose.managed-acceptance.yaml"
ORCHESTRATOR = ROOT / "server/src/test/scripts/verify-managed-ddl.sh"


def load_parser():
    spec = importlib.util.spec_from_file_location("managed_response", PARSER)
    if spec is None or spec.loader is None:
        raise AssertionError("managed response parser is unavailable")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class ManagedFixtureContractTest(unittest.TestCase):
    def test_backing_cube_requires_http_forbidden_and_exact_access_denied_fault(self):
        script = ORCHESTRATOR.read_text(encoding="utf-8")
        self.assertTrue('post_xmla backing-cube "$tmp/execute-backing.xml" admin; test "$POST_STATUS" = 403' in script)
        self.assertIn('python3 -B "$security_validator" fault "$tmp/backing-cube-body" access-denied', script)

    def test_database_name_restored_after_rename_assertions_before_session_queries(self):
        script = ORCHESTRATOR.read_text(encoding="utf-8")
        start = script.index('ddl_ok alter-properties "$fixtures/alter-database.xml"')
        audit = script.index("change_kinds=ARRAY['PRESENTATION']::text[]", start)
        self.assertTrue('= "HelloWorld Renamed"' in script[audit:])
        renamed = script.index('= "HelloWorld Renamed"', audit)
        restore = script.index('ddl_ok restore-database-name "$tmp/restore-database-name.xml"', renamed)
        restored = script.index('= "HelloWorld"', restore)
        session = script.index('post_xmla begin-generation-n ', restored)
        self.assertLess(audit, renamed)
        self.assertLess(renamed, restore)
        self.assertLess(restore, restored)
        self.assertLess(restored, session)

    def test_acceptance_sql_checks_every_registered_migration(self):
        manifest = (ROOT / "server/src/main/java/org/cubitus/server/metadata/jdbc/MetadataMigrationSource.java").read_text(encoding="utf-8")
        versions = [int(value) for value in re.findall(r'ROOT \+ "V(\d{3})__[^\"]+\.sql"', manifest)]
        section = ORCHESTRATOR.read_text(encoding="utf-8").split("# SQL integrity:", 1)[1].split('> "$tmp/sql-integrity"', 1)[0]
        literal = re.search(r"array_agg\(version ORDER BY version\)=ARRAY\[([^]]+)\]", section)
        count = re.search(r"count\(\*\)=(\d+) AND bool_and\(checksum", section)
        self.assertIsNotNone(literal)
        self.assertIsNotNone(count)
        self.assertEqual(versions, [int(value) for value in literal.group(1).split(",")])
        self.assertEqual(len(versions), int(count.group(1)))

    def test_incremental_generator_preserves_qname_context_and_matches_parser_fixture(self):
        script = ORCHESTRATOR.read_text(encoding="utf-8")
        marker = "# Incremental authoring is generated from the same deterministic full-subtree fixture."
        start = script.index("\n", script.index("<<'PY'", script.index(marker))) + 1
        end = script.index("\nPY\n", start)
        with tempfile.TemporaryDirectory() as directory:
            result = subprocess.run([sys.executable, "-B", "-",
                str(FIXTURES / "create-full-database.xml.template"), directory],
                input=script[start:end], text=True, capture_output=True, check=False)
            self.assertEqual(0, result.returncode, result.stderr)
            request = Path(directory, "incremental-02-DataSourceView.xml").read_bytes()
            from xml.dom import minidom
            document = minidom.parseString(request)
            columns = document.getElementsByTagNameNS("http://www.w3.org/2001/XMLSchema", "element")
            typed = [column for column in columns if column.getAttribute("type") == "xsd:int"]
            self.assertTrue(typed)
            for column in typed:
                node = column
                while node is not None and not (node.nodeType == node.ELEMENT_NODE and node.hasAttribute("xmlns:xsd")):
                    node = node.parentNode
                self.assertIsNotNone(node, "xsd prefix must be in scope for QName-valued type")
                self.assertEqual("http://www.w3.org/2001/XMLSchema", node.getAttribute("xmlns:xsd"))
            self.assertEqual((FIXTURES / "incremental-02-DataSourceView.xml").read_bytes().rstrip(b"\n"), request)

    def test_bootstrap_profile_completion_preserves_persisted_identity_and_credentials(self):
        script = ORCHESTRATOR.read_text(encoding="utf-8")
        section = script[script.index("extract_token() {"):script.index("extract_token A ")]
        fake_curl = r"""
import json, pathlib, sys, urllib.parse
root = pathlib.Path(sys.argv[1])
args = sys.argv[2:]
state_path = root / "state.json"
state = json.loads(state_path.read_text())
def arg(name):
    return args[args.index(name) + 1]
url = next(a for a in args if a.startswith("http://"))
method = arg("--request") if "--request" in args else "GET"
output = pathlib.Path(arg("--output"))
events = state["events"]
code, body = 404, {}
if url.endswith("/realms/master/protocol/openid-connect/token"):
    events.append("temporary-token")
    assert "username=cubitus-bootstrap" in args
    assert "password@" + str(root / "admin-password") in args
    code, body = 200, {"access_token": "private-temporary-token"}
elif url.endswith("/realms/cubitus/protocol/openid-connect/token"):
    events.append("permanent-token")
    assert "username=cubitus-admin" in args
    assert "password@" + str(root / "bootstrap-password") in args
    code, body = (200 if "put" in events else 400), {"access_token": "permanent-token"}
else:
    header = pathlib.Path(arg("--header")[1:]).read_text()
    assert header.strip() == "Authorization: Bearer private-temporary-token"
    if "/admin/realms/cubitus/users?" in url:
        assert url.endswith("/admin/realms/cubitus/users?username=cubitus-admin&exact=true")
        events.append("lookup")
        code, body = 200, [state["user"]]
    elif url.endswith("/admin/realms/cubitus/users/generated-stable-subject") and method == "PUT":
        events.append("put")
        payload = json.loads(pathlib.Path(arg("--data-binary")[1:]).read_text())
        state["payload"] = payload
        state["user"].update(payload)
        code, body = 204, None
    elif url.endswith("/admin/realms/cubitus/users/generated-stable-subject"):
        events.append("get")
        body = dict(state["user"])
        if state["scenario"] == "changed-subject": body["id"] = "other-subject"
        if state["scenario"] == "changed-enabled": body["enabled"] = False
        if state["scenario"] == "changed-username": body["username"] = "other-user"
        code = 200
output.write_text("" if body is None else json.dumps(body))
state_path.write_text(json.dumps(state))
print(code, end="")
"""
        for scenario in ("ok", "wrong-persisted-subject", "wrong-persisted-issuer",
                         "changed-subject", "changed-enabled", "changed-username", "changed-persisted-after"):
            with self.subTest(scenario=scenario), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / "admin-password").write_text("private-admin-password")
                (root / "bootstrap-password").write_text("private-bootstrap-password")
                (root / "compose.json").write_text(json.dumps({"services": {"cubitus": {"environment": {
                    "CUBITUS_OIDC_ISSUER": "http://localhost:18200/realms/cubitus"}}}}))
                (root / "curl.py").write_text(fake_curl)
                (root / "state.json").write_text(json.dumps({
                    "scenario": scenario, "events": [],
                    "user": {"id": "generated-stable-subject", "username": "cubitus-admin",
                             "enabled": True, "requiredActions": ["UPDATE_PROFILE"],
                             "attributes": {"keep": ["value"]}},
                }))
                shell = r'''set -euo pipefail
tmp=$1; keycloak_endpoint=http://127.0.0.1:18200; KEYCLOAK_HOST_PORT=18200; scenario=$2
KC_BOOTSTRAP_ADMIN_USERNAME=cubitus-bootstrap
CUBITUS_BOOTSTRAP_TOKEN_PASSWORD_FILE="$tmp/bootstrap-password"
CUBITUS_KEYCLOAK_ADMIN_TOKEN_PASSWORD_FILE="$tmp/admin-password"
fail() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }
compose() {
  issuer="http://localhost:$KEYCLOAK_HOST_PORT/realms/cubitus"; subject=generated-stable-subject
  case "$*" in *"FROM cubitus_server_administrator WHERE bootstrap"*) ;; *) return 90;; esac
  if test "$scenario" = wrong-persisted-issuer; then issuer=http://wrong/realms/cubitus; fi
  if test "$scenario" = wrong-persisted-subject; then subject=other-subject; fi
  if test "$scenario" = changed-persisted-after && test -e "$tmp/queried"; then subject=other-subject; fi
  : > "$tmp/queried"
  printf '%s|%s\n' "$issuer" "$subject"
}
curl() {
  for arg in "$@"; do
    case "$arg" in *private-admin-password*|*private-bootstrap-password*|*private-temporary-token*) return 99;; esac
  done
  python3 -B "$tmp/curl.py" "$tmp" "$@"
}
''' + section
                result = subprocess.run(["bash", "-c", shell, "contract", directory, scenario],
                                        text=True, capture_output=True, timeout=20, check=False)
                for secret in ("private-admin-password", "private-bootstrap-password", "private-temporary-token"):
                    self.assertNotIn(secret, result.stdout + result.stderr)
                state = json.loads((root / "state.json").read_text())
                events = state["events"]
                if scenario == "ok":
                    self.assertEqual(0, result.returncode, result.stderr)
                    self.assertEqual(["temporary-token", "lookup", "put", "get", "permanent-token"], events)
                    payload = state["payload"]
                    self.assertEqual("generated-stable-subject", payload["id"])
                    self.assertEqual("cubitus-admin", payload["username"])
                    self.assertIs(payload["enabled"], True)
                    self.assertEqual({"keep": ["value"]}, payload["attributes"])
                    self.assertNotIn("credentials", payload)
                    self.assertEqual(("Cubitus", "Administrator", "cubitus-admin@example.test", True, []),
                                     tuple(payload[key] for key in ("firstName", "lastName", "email", "emailVerified", "requiredActions")))
                else:
                    self.assertNotEqual(0, result.returncode)
                    self.assertNotIn("permanent-token", events)
                    if scenario.startswith("wrong-persisted"): self.assertNotIn("put", events)

    def test_committed_assets_are_complete_credential_free_and_canonical(self):
        required = {
            "init.sql",
            "create-empty-database.xml",
            "create-full-database.xml.template",
            "create-offline-datasource.xml.template",
            "discover-metadata.xml.template",
            "discover-members.xml",
            "execute-sales.xml",
            "alter-database.xml",
            "delete-database.xml",
            "unsupported-process.xml",
            "unsupported-named-query.xml",
            "unsupported-dynamic-security.xml",
            "expected-results.json",
        }
        self.assertTrue(FIXTURES.is_dir())
        self.assertTrue(required <= {path.name for path in FIXTURES.iterdir()})
        text = "\n".join(path.read_text(encoding="utf-8") for path in FIXTURES.iterdir() if path.is_file())
        self.assertIn("http://schemas.microsoft.com/analysisservices/2003/engine", text)
        self.assertIn("__WAREHOUSE_PASSWORD__", text)
        self.assertIn("msprop:QueryDefinition", (FIXTURES / "unsupported-named-query.xml").read_text())
        for subject in ("11111111-1111-1111-1111-111111111111",
                        "22222222-2222-2222-2222-222222222222",
                        "33333333-3333-3333-3333-333333333333",
                        "44444444-4444-4444-4444-444444444444"):
            self.assertIn(subject, text)
        full = (FIXTURES / "create-full-database.xml.template").read_text(encoding="utf-8")
        for contract in ("AdminReaders", "MetadataReaders", "WidgetAccess", "GadgetAccess", "AllowedSet",
                         "SafeAccess", "DeniedSet", "<VisualTotals>true</VisualTotals>",
                         "<VisualTotals>false</VisualTotals>"):
            self.assertIn(contract, full)
        self.assertIn("<ID>ProductName</ID><Name>Product Name</Name>", full)
        self.assertIn("<AllowedSet>{[Product.Product Name].[Product Name].&amp;[1]}</AllowedSet>", full)
        self.assertIn("<DeniedSet>{[Product.Product Name].[Product Name].&amp;[1]}</DeniedSet>", full)
        query = (FIXTURES / "execute-sales.xml").read_text(encoding="utf-8")
        self.assertIn("Union({[Product.Product].[All Products]}, [Product.Product].[Product].Members)", query)
        for forbidden in ("password=secret", "BEGIN PRIVATE KEY", "eyJhbGci", "localhost:5432"):
            self.assertNotIn(forbidden, text)

        expected = json.loads((FIXTURES / "expected-results.json").read_text(encoding="utf-8"))
        self.assertEqual(expected["subjects"]["A"]["members"], ["[Product].[Widget]"])
        self.assertEqual(expected["subjects"]["A"]["cells"]["[Product].[All Products]"],
                         {"[Measures].[Sales Amount]": "25.00", "[Measures].[Quantity]": "5"})
        self.assertEqual(expected["subjects"]["B"]["members"], ["[Product].[Gadget]"])
        self.assertEqual(expected["subjects"]["B"]["cells"]["[Product].[All Products]"],
                         {"[Measures].[Sales Amount]": "85.00", "[Measures].[Quantity]": "12"})
        self.assertEqual(expected["subjects"]["C"]["members"],
                         ["[Product].[Widget]", "[Product].[Gadget]"])
        self.assertEqual(set(expected["stable_subjects"]), {"A", "B", "C", "D"})

    def test_orchestrator_keeps_private_values_off_process_argv_and_covers_cleanup(self):
        script = ORCHESTRATOR.read_text(encoding="utf-8")
        self.assertIn('--data-urlencode "password@$password_file"', script)
        self.assertNotIn('password=$(< "$password_file")', script)
        self.assertNotIn('grep -Fq "$(< "$CUBITUS_MANAGED_WAREHOUSE_PASSWORD_FILE")"', script)
        self.assertIn('"master-key" in path.name', script)
        self.assertIn("plaintext.encode().hex()", script)
        self.assertIn('test "$POST_STATUS" = 200 || fail "Bootstrap protection', script)
        self.assertIn("CUBITUS_OFFLINE_SOURCE_PASSWORD_FILE", script)
        offline = script[script.index("# Offline DataSource metadata"):script.index("# SQL integrity")]
        self.assertNotIn("secrets.token_urlsafe", offline)
        for contract in ("chmod 0700", "down --volumes --remove-orphans",
                         "com.docker.compose.project", "org.cubitus.acceptance",
                         "prepare_secret_for_uid 10001:10001"):
            self.assertIn(contract, script)

    def test_managed_compose_helper_always_enables_the_security_profile(self):
        script = ORCHESTRATOR.read_text(encoding="utf-8")
        helper = next(
            line for line in script.splitlines() if line.startswith("compose() {")
        )
        commands = (
            "config --format json",
            "ps -q cubitus",
            "port cubitus 8080",
            "exec -T cubitus true",
            "restart cubitus",
        )
        shell = "set -euo pipefail\nproject=contract\n" + helper + "\n"
        shell += 'docker() { printf "%s\\n" "$*"; }\n'
        shell += "\n".join(f"compose {command}" for command in commands)
        result = subprocess.run(
            ["bash", "-c", shell], capture_output=True, text=True, check=False)
        self.assertEqual(0, result.returncode, result.stderr)
        invocations = result.stdout.splitlines()
        self.assertEqual(len(commands), len(invocations))
        for invocation, command in zip(invocations, commands):
            self.assertEqual(
                "compose --project-name contract -f compose.yaml "
                "-f compose.managed-acceptance.yaml --profile security " + command,
                invocation,
            )

        direct_compose_calls = [
            line.strip()
            for line in script.splitlines()
            if "docker compose --project-name" in line
        ]
        self.assertTrue(direct_compose_calls)
        for call in direct_compose_calls:
            if call.endswith("\\"):
                continue
            self.assertIn("--profile security", call)

    def test_failure_cleanup_reports_redacted_tomcat_log_before_teardown(self):
        script = ORCHESTRATOR.read_text(encoding="utf-8")
        redact_and_cleanup = script[script.index("redact() {"):script.index("\ntrap cleanup EXIT")]
        with tempfile.TemporaryDirectory(prefix="cubitus-cleanup-contract-") as directory:
            root = Path(directory, "private")
            root.mkdir()
            Path(root, "redaction-password").write_text("private-password", encoding="utf-8")
            events = Path(directory, "events")
            shell = r'''set +e
tmp=$1
events=$2
project=contract
started=1
timeout() { shift 4; "$@"; }
docker() {
  printf '%s\n' "$*" >> "$events"
  case "$*" in
    *" logs --no-color"*) printf '%s\n' 'compose diagnostic private-password' ;;
    *" exec -T cubitus "*) printf '%s\n' 'No suitable driver private-password' ;;
  esac
}
''' + redact_and_cleanup + '\nfalse\ncleanup\n'
            result = subprocess.run(["bash", "-c", shell, "contract", str(root), str(events)],
                                    capture_output=True, text=True, check=False)
            self.assertNotEqual(0, result.returncode)
            self.assertIn("No suitable driver [REDACTED]", result.stderr)
            self.assertNotIn("private-password", result.stderr)
            calls = events.read_text(encoding="utf-8")
            self.assertLess(calls.index("exec -T cubitus"), calls.index("down --volumes"))
            self.assertFalse(root.exists())

    def test_managed_startup_uses_bounded_exact_health_readiness(self):
        script = ORCHESTRATOR.read_text(encoding="utf-8")
        startup = script[
            script.index('endpoint="http://$cubitus_published"'):
            script.index("Managed topology PASS")
        ]
        self.assertIn("ready=0", startup)
        self.assertIn("for ((attempt=1; attempt<=30; attempt++))", startup)
        self.assertIn("--write-out '%{http_code}'", startup)
        self.assertIn('test "$health_status" = 200', startup)
        self.assertIn("cmp \"$tmp/expected-health\" \"$tmp/health-body\"", startup)
        self.assertIn(
            "fail '/health did not become HTTP 200 within 30 bounded attempts.'",
            startup,
        )
        self.assertNotIn('test "$(curl', startup)

    def test_redactor_keeps_covering_secrets_after_runtime_ownership_transfer(self):
        script = ORCHESTRATOR.read_text(encoding="utf-8")
        setup = script[script.index("random_secret() {"):script.index("fixtures=server/")]
        redact = script[script.index("redact() {"):script.index("\ncleanup() {")]
        variables = (
            "CUBITUS_METADATA_PASSWORD_FILE",
            "CUBITUS_METADATA_MASTER_KEY_FILE",
            "CUBITUS_KEYCLOAK_DB_PASSWORD_FILE",
            "CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE",
            "CUBITUS_KEYCLOAK_ADMIN_CUBITUS_PASSWORD_FILE",
            "CUBITUS_BOOTSTRAP_PASSWORD_FILE",
            "CUBITUS_TEST_SUBJECT_A_PASSWORD_FILE",
            "CUBITUS_TEST_SUBJECT_B_PASSWORD_FILE",
            "CUBITUS_TEST_SUBJECT_C_PASSWORD_FILE",
            "CUBITUS_TEST_SUBJECT_D_PASSWORD_FILE",
            "CUBITUS_MANAGED_WAREHOUSE_PASSWORD_FILE",
            "CUBITUS_OFFLINE_SOURCE_PASSWORD_FILE",
        )
        with tempfile.TemporaryDirectory(prefix="cubitus-managed-redaction-") as directory:
            shell = "set -euo pipefail\numask 077\ntmp=$1\n" + setup + redact + "\n"
            shell += "for variable in " + " ".join(variables) + "; do cat \"${!variable}\"; printf '\\n'; done > \"$tmp/redaction-input\"\n"
            shell += "chmod 000 " + " ".join(f'\"${{{name}}}\"' for name in variables) + "\n"
            shell += "for variable in CUBITUS_BOOTSTRAP_TOKEN_PASSWORD_FILE " \
                     "CUBITUS_TEST_SUBJECT_A_TOKEN_PASSWORD_FILE " \
                     "CUBITUS_TEST_SUBJECT_B_TOKEN_PASSWORD_FILE " \
                     "CUBITUS_TEST_SUBJECT_C_TOKEN_PASSWORD_FILE " \
                     "CUBITUS_TEST_SUBJECT_D_TOKEN_PASSWORD_FILE; do " \
                     "test -r \"${!variable}\"; cat \"${!variable}\" >/dev/null; done\n"
            shell += "cat \"$tmp/redaction-input\" | redact\n"
            result = subprocess.run(
                ["bash", "-c", shell, "contract", directory],
                capture_output=True, text=True, check=False)
            self.assertEqual(0, result.returncode, result.stderr)
            values = Path(directory, "redaction-input").read_text(encoding="utf-8").splitlines()
            self.assertEqual(len(variables), len(values))
            for value in values:
                self.assertNotIn(value, result.stdout)
            self.assertEqual(len(variables), result.stdout.count("[REDACTED]"))

    def test_orchestrator_covers_role_publication_and_operational_contracts(self):
        script = ORCHESTRATOR.read_text(encoding="utf-8")
        for contract in (
                '"$validator" members', '"$validator" execute',
                "read-definition-A", "read-definition-B", "ddl-denied-A",
                "generation-n-pre-overwrite", "Sales Next",
                "warehouse-member-absent-A", "warehouse-member-absent-B",
                "warehouse-member-reappeared-A", "warehouse-member-restored-A",
                "remove-bootstrap-administrator", "DDLDependencyViolation",
                "DataSourceConnectionTester", "grant-definitions-before", "grant-definitions-absent",
                "grant-definitions-reappeared", "warehouse-member-absent-C",
                "model_version_before_presentation", "security_version_before_revocation",
                "PRESENTATION", "SECURITY", "add-administrator", "remove-added-administrator"):
            self.assertIn(contract, script)
        self.assertIn("Isolation Probe", script)
        self.assertIn("Bootstrap administrator cannot be removed", script)
        self.assertNotRegex(script, r"local label=.*response=.*\$label")
        self.assertNotRegex(script, r"local name=.*header=.*\$name")
        self.assertNotIn('"$security_validator" discover "$tmp/members-', script)
        self.assertNotIn('"$security_validator" execute "$tmp/execute-', script)
        self.assertIn('"$validator" secret-free', script)
        self.assertIn('"$CUBITUS_MANAGED_WAREHOUSE_PASSWORD_FILE"', script)

    def test_secret_delivery_and_operator_examples_are_uid_safe_and_consistent(self):
        script = ORCHESTRATOR.read_text(encoding="utf-8")
        compose = COMPOSE.read_text(encoding="utf-8")
        guide = (ROOT / "docs/docker-xmla-server.md").read_text(encoding="utf-8")
        self.assertIn("CUBITUS_KEYCLOAK_ADMIN_CUBITUS_PASSWORD_FILE", script)
        self.assertIn("CUBITUS_KEYCLOAK_ADMIN_CUBITUS_PASSWORD_FILE", compose)
        self.assertIn("assert_secret_readable", script)
        self.assertIn("1000:0", script)
        self.assertIn("10001:10001", script)
        self.assertIn("CUBITUS_DATASOURCES: /opt/cubitus/config/datasources.xml", guide)
        self.assertIn("operator Compose override", guide)
        self.assertIn("UID `1000`", guide)

    def test_acceptance_compose_is_disposable_internal_and_profile_scoped(self):
        document = COMPOSE.read_text(encoding="utf-8")
        self.assertIn("managed-warehouse:", document)
        self.assertIn("postgres:17.11-alpine3.24", document)
        self.assertNotIn("container_name:", document)
        self.assertNotIn("0.0.0.0", document)
        warehouse = document.rsplit("  managed-warehouse:", 1)[1].split("\nvolumes:", 1)[0]
        self.assertNotIn("\n    ports:", warehouse)
        self.assertIn("condition: service_healthy", document)


class ManagedResponseParserTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.parser = load_parser()

    def test_success_rejects_fault_and_accepts_empty_execute_response(self):
        success = """<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body>
          <ExecuteResponse xmlns='urn:schemas-microsoft-com:xml-analysis'><return><root xmlns='urn:schemas-microsoft-com:xml-analysis:empty'/></return></ExecuteResponse>
        </s:Body></s:Envelope>"""
        self.parser.assert_ddl_success(ET.fromstring(success))
        with self.assertRaises(AssertionError):
            self.parser.assert_ddl_success(ET.fromstring(
                success.replace("urn:schemas-microsoft-com:xml-analysis:empty", "urn:wrong")))
        with self.assertRaises(AssertionError):
            self.parser.assert_ddl_success(ET.fromstring(success.replace("/>", "><unexpected/></root>")))
        fault = """<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><s:Fault>
          <faultcode>Client</faultcode><detail><Error ErrorCode='DDLClient'/></detail>
        </s:Fault></s:Body></s:Envelope>"""
        with self.assertRaises(AssertionError):
            self.parser.assert_ddl_success(ET.fromstring(fault))

    def test_fault_requires_the_exact_category(self):
        for category in ("DDLClient", "DDLUnsupportedFeature", "DDLAlreadyExists",
                         "DDLNotFound", "DDLDependencyViolation"):
            fault = f"""<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><s:Fault>
              <faultcode>Client</faultcode><detail><Error ErrorCode='{category}'/></detail>
            </s:Fault></s:Body></s:Envelope>"""
            root = ET.fromstring(fault)
            self.parser.assert_fault(root, category)
            with self.assertRaises(AssertionError):
                self.parser.assert_fault(root, category + "Suffix")
            conflicting = ET.fromstring(fault.replace(
                "</detail>", "<Error ErrorCode='ConflictingCategory'/></detail>"))
            with self.assertRaises(AssertionError):
                self.parser.assert_fault(conflicting, category)

    def test_fault_detail_can_prove_the_bootstrap_guard_cause(self):
        fault = """<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><s:Fault>
          <faultcode>Client.DDLBootstrapProtected</faultcode><faultstring>XMLA processing error</faultstring>
          <detail><error><code>DDLBootstrapProtected</code><desc>The Mondrian XML: Bootstrap administrator cannot be removed</desc></error></detail>
        </s:Fault></s:Body></s:Envelope>"""
        root = ET.fromstring(fault)
        self.parser.assert_fault_detail(
            root, "DDLBootstrapProtected", "Bootstrap administrator cannot be removed")
        with self.assertRaises(AssertionError):
            self.parser.assert_fault_detail(root, "DDLBootstrapProtected", "Unrelated processing failure")
        server_guard = ET.fromstring(fault.replace("Client.DDLBootstrapProtected", "Server.DDLBootstrapProtected"))
        with self.assertRaises(AssertionError):
            self.parser.assert_fault_detail(server_guard, "DDLBootstrapProtected", "Bootstrap administrator cannot be removed")
        generic = ET.fromstring(fault.replace("Client.DDLBootstrapProtected", "Server.00HSBB01"))
        with self.assertRaises(AssertionError):
            self.parser.assert_fault_detail(generic, "DDLBootstrapProtected", "Bootstrap administrator cannot be removed")

    def test_discovery_is_canonical_public_and_secret_free(self):
        metadata = """<Database xmlns='http://schemas.microsoft.com/analysisservices/2003/engine'>
          <ID>HelloWorld</ID><Name>HelloWorld</Name><Cubes><Cube><ID>Sales</ID><Name>Sales</Name>
          <MeasureGroups><MeasureGroup><ID>SalesGroup</ID><Name>Sales</Name><Measures>
          <Measure><ID>SalesAmount</ID><Name>Sales Amount</Name></Measure>
          </Measures></MeasureGroup></MeasureGroups></Cube></Cubes></Database>"""
        escaped = metadata.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        response = f"""<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body>
          <DiscoverResponse xmlns='urn:schemas-microsoft-com:xml-analysis'><return>
          <root xmlns='urn:schemas-microsoft-com:xml-analysis:rowset'><row><METADATA>{escaped}</METADATA></row></root>
          </return></DiscoverResponse></s:Body></s:Envelope>"""
        parsed = self.parser.assert_discovery(ET.fromstring(response), "HelloWorld", "Sales")
        self.assertEqual(parsed.tag.split("}")[-1], "Database")
        for forbidden in ("Password", "Ciphertext", "__cubitus_mg_", "jdbc:postgresql"):
            self.assertNotIn(forbidden, ET.tostring(parsed, encoding="unicode"))

    def test_reference_only_requires_exact_database_object_path(self):
        from xml.sax.saxutils import escape

        def envelope(metadata):
            return ET.fromstring(f"""<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body>
              <DiscoverResponse xmlns='urn:schemas-microsoft-com:xml-analysis'><return>
              <root xmlns='urn:schemas-microsoft-com:xml-analysis:rowset'><row>
              <METADATA>{escape(metadata)}</METADATA></row></root></return></DiscoverResponse></s:Body></s:Envelope>""")

        ns = "http://schemas.microsoft.com/analysisservices/2003/engine"
        valid = f"<Object xmlns='{ns}'><DatabaseID>HelloWorld</DatabaseID></Object>"
        parsed = self.parser.assert_discovery(envelope(valid), "HelloWorld", "Sales", "ReferenceOnly")
        self.assertEqual(parsed.tag, f"{{{ns}}}Object")
        invalid = (
            f"<Object xmlns='{ns}'><DatabaseID>Wrong</DatabaseID></Object>",
            f"<Object xmlns='urn:wrong'><DatabaseID>HelloWorld</DatabaseID></Object>",
            f"<Object xmlns='{ns}'><DatabaseID xmlns='urn:wrong'>HelloWorld</DatabaseID></Object>",
            f"<Object xmlns='{ns}'><DatabaseID>HelloWorld</DatabaseID><Name>extra</Name></Object>",
            f"<Object xmlns='{ns}'><DatabaseID>HelloWorld</DatabaseID><DatabaseID>HelloWorld</DatabaseID></Object>",
            f"<Object xmlns='{ns}'><DatabaseID extra='x'>HelloWorld</DatabaseID></Object>",
            f"<Object xmlns='{ns}'>unexpected<DatabaseID>HelloWorld</DatabaseID></Object>",
            f"<Database xmlns='{ns}'><ID>HelloWorld</ID></Database>",
        )
        for metadata in invalid:
            with self.subTest(metadata=metadata), self.assertRaises(AssertionError):
                self.parser.assert_discovery(envelope(metadata), "HelloWorld", "Sales", "ReferenceOnly")
        for expansion in ("ObjectProperties", "ExpandObject", "ExpandFull"):
            with self.subTest(expansion=expansion), self.assertRaises(AssertionError):
                self.parser.assert_discovery(envelope(valid), "HelloWorld", "Sales", expansion)

    def test_discovery_accepts_only_the_expected_credential_free_connection(self):
        from xml.sax.saxutils import escape
        url = "JdbcUrl=jdbc:postgresql://managed-warehouse:5432/hello_world;JdbcDriver=org.postgresql.Driver"
        def envelope(connection):
            metadata = f"""<Database xmlns='http://schemas.microsoft.com/analysisservices/2003/engine'>
              <ID>HelloWorld</ID><DataSources><DataSource><ConnectionString>{connection}</ConnectionString></DataSource></DataSources>
              <Cubes><Cube><ID>Sales</ID></Cube></Cubes></Database>"""
            return ET.fromstring(f"""<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body>
              <DiscoverResponse xmlns='urn:schemas-microsoft-com:xml-analysis'><return>
              <root xmlns='urn:schemas-microsoft-com:xml-analysis:rowset'><row>
              <METADATA>{escape(metadata)}</METADATA></row></root></return></DiscoverResponse></s:Body></s:Envelope>""")
        self.parser.assert_discovery(envelope(url), "HelloWorld", "Sales", "ExpandObject")
        for unsafe in (url + ";User ID=reader", url + ";Password=secret",
                       url.replace("managed-warehouse", "other-host"),
                       url.replace("JdbcDriver=org.postgresql.Driver", "JdbcDriver=unknown")):
            with self.subTest(connection=unsafe), self.assertRaises(AssertionError):
                self.parser.assert_discovery(envelope(unsafe), "HelloWorld", "Sales", "ExpandObject")

    def test_full_discovery_requires_fixture_key_and_name_column_types(self):
        from xml.sax.saxutils import escape

        attribute = """<Attribute><ID>ProductName</ID><KeyColumns><KeyColumn>
          <DataType>Integer</DataType></KeyColumn></KeyColumns>
          <NameColumn><DataType>String</DataType></NameColumn></Attribute>"""
        def envelope(value):
            metadata = f"""<Database xmlns='http://schemas.microsoft.com/analysisservices/2003/engine'>
              <ID>HelloWorld</ID><DataSources><DataSource><ConnectionString>JdbcUrl=jdbc:postgresql://managed-warehouse:5432/hello_world;JdbcDriver=org.postgresql.Driver</ConnectionString></DataSource></DataSources>
              <Dimensions><Dimension><ID>Product</ID><Attributes>{value}</Attributes></Dimension></Dimensions>
              <Cubes><Cube><ID>Sales</ID><Measures><Measure><ID>SalesAmount</ID></Measure>
              <Measure><ID>Quantity</ID></Measure></Measures></Cube></Cubes></Database>"""
            return ET.fromstring(f"""<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body>
              <DiscoverResponse xmlns='urn:schemas-microsoft-com:xml-analysis'><return>
              <root xmlns='urn:schemas-microsoft-com:xml-analysis:rowset'><row>
              <METADATA>{escape(metadata)}</METADATA></row></root></return></DiscoverResponse></s:Body></s:Envelope>""")
        self.parser.assert_discovery(envelope(attribute), "HelloWorld", "Sales", "ExpandFull")
        for invalid in (
            attribute.replace("<DataType>String</DataType>", "<DataType>Integer</DataType>"),
            attribute.replace("<DataType>Integer</DataType>", "<DataType>String</DataType>"),
            attribute.replace("<DataType>String</DataType>", ""),
            attribute + attribute,
        ):
            with self.subTest(attribute=invalid), self.assertRaises(AssertionError):
                self.parser.assert_discovery(envelope(invalid), "HelloWorld", "Sales", "ExpandFull")

    def test_complete_public_response_rejects_actual_secret_under_an_innocuous_field_name(self):
        with tempfile.TemporaryDirectory() as directory:
            response = Path(directory, "response.xml")
            secret = Path(directory, "secret")
            secret.write_text("generated-private-value", encoding="utf-8")
            response.write_text("""<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body>
              <DiscoverResponse xmlns='urn:schemas-microsoft-com:xml-analysis'><return>
              <root xmlns='urn:schemas-microsoft-com:xml-analysis:rowset'><row>
              <COMMENT>generated-private-value</COMMENT></row></root></return></DiscoverResponse>
              </s:Body></s:Envelope>""", encoding="utf-8")
            with self.assertRaises(AssertionError):
                self.parser.assert_secret_absent(response, secret)
            response.write_text(response.read_text().replace("generated-private-value", "public"), encoding="utf-8")
            self.parser.assert_secret_absent(response, secret)

    def test_execute_uses_two_measures_three_members_and_six_decimal_cells(self):
        expected = json.loads((FIXTURES / "expected-results.json").read_text(encoding="utf-8"))
        response = """<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body>
        <ExecuteResponse xmlns='urn:schemas-microsoft-com:xml-analysis'><return>
        <root xmlns='urn:schemas-microsoft-com:xml-analysis:mddataset'><Axes>
        <Axis name='Axis0'><Tuples><Tuple><Member><UName>[Measures].[Sales Amount]</UName></Member></Tuple>
        <Tuple><Member><UName>[Measures].[Quantity]</UName></Member></Tuple></Tuples></Axis>
        <Axis name='Axis1'><Tuples><Tuple><Member><UName>[Product].[All Products]</UName></Member></Tuple>
        <Tuple><Member><UName>[Product].[Widget]</UName></Member></Tuple>
        <Tuple><Member><UName>[Product].[Gadget]</UName></Member></Tuple></Tuples></Axis>
        </Axes><CellData><Cell CellOrdinal='0'><Value>85.0</Value></Cell><Cell CellOrdinal='1'><Value>12</Value></Cell>
        <Cell CellOrdinal='2'><Value>25.00</Value></Cell><Cell CellOrdinal='3'><Value>5</Value></Cell>
        <Cell CellOrdinal='4'><Value>60</Value></Cell><Cell CellOrdinal='5'><Value>7.0</Value></Cell>
        </CellData></root></return></ExecuteResponse></s:Body></s:Envelope>"""
        self.parser.assert_execute(ET.fromstring(response), expected, "C")
        empty_slicer = "<Axis name='SlicerAxis'><Tuples><Tuple/></Tuples></Axis>"
        self.parser.assert_execute(ET.fromstring(response.replace("</Axes>", empty_slicer + "</Axes>")), expected, "C")
        for invalid_slicer in (
            "<Axis name='SlicerAxis'><Tuples><Tuple/><Tuple/></Tuples></Axis>",
            "<Axis name='SlicerAxis'><Tuples><Tuple>garbage</Tuple></Tuples></Axis>",
            "<Axis name='SlicerAxis'><Tuples><Tuple><Member><UName>[x]</UName></Member></Tuple></Tuples></Axis>",
            "<Axis name='SlicerAxis'><Tuples><Unexpected/></Tuples></Axis>",
        ):
            with self.assertRaises(AssertionError):
                self.parser.assert_execute(ET.fromstring(response.replace("</Axes>", invalid_slicer + "</Axes>")), expected, "C")
        with self.assertRaises(AssertionError):
            self.parser.assert_execute(ET.fromstring(response.replace(
                "<Tuple><Member><UName>[Measures].[Sales Amount]</UName></Member></Tuple>", "<Tuple/>", 1)), expected, "C")
        with self.assertRaises(AssertionError):
            self.parser.assert_execute(ET.fromstring(response.replace("60</Value>", "61</Value>")), expected, "C")
        duplicate_axis = response.replace(
            "</Axes>", "<Axis name='Axis0'><Tuples><Tuple><Member><UName>[Measures].[Sales Amount]</UName>"
            "</Member></Tuple><Tuple><Member><UName>[Measures].[Quantity]</UName></Member></Tuple>"
            "</Tuples></Axis></Axes>")
        with self.assertRaises(AssertionError):
            self.parser.assert_execute(ET.fromstring(duplicate_axis), expected, "C")
        with self.assertRaises(AssertionError):
            self.parser.assert_execute(ET.fromstring(
                response.replace("urn:schemas-microsoft-com:xml-analysis:mddataset", "urn:wrong")), expected, "C")
        with self.assertRaises(AssertionError):
            self.parser.assert_execute(ET.fromstring(
                response.replace("<CellData>", "<Unexpected/><CellData>")), expected, "C")
        dataset = next(element for element in ET.fromstring(response).iter()
                       if element.tag.endswith("}root"))
        with self.assertRaises(AssertionError):
            self.parser.assert_execute(dataset, expected, "C")

    def test_member_discovery_is_role_specific_and_rejects_duplicate_ordinals(self):
        expected = json.loads((FIXTURES / "expected-results.json").read_text(encoding="utf-8"))
        response = """<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body>
        <DiscoverResponse xmlns='urn:schemas-microsoft-com:xml-analysis'><return>
        <root xmlns='urn:schemas-microsoft-com:xml-analysis:rowset'>
        <row><MEMBER_UNIQUE_NAME>[Product].[Widget]</MEMBER_UNIQUE_NAME><MEMBER_CAPTION>Widget</MEMBER_CAPTION>
        <HIERARCHY_UNIQUE_NAME>[Product]</HIERARCHY_UNIQUE_NAME><LEVEL_UNIQUE_NAME>[Product].[Product]</LEVEL_UNIQUE_NAME>
        <MEMBER_ORDINAL>1</MEMBER_ORDINAL></row></root></return></DiscoverResponse></s:Body></s:Envelope>"""
        self.parser.assert_members(ET.fromstring(response), expected, "A")
        with self.assertRaises(AssertionError):
            self.parser.assert_members(ET.fromstring(response.replace("</row>", "</row>" + response[response.index("<row>"):response.index("</row>") + 6], 1)), expected, "A")
        with self.assertRaises(AssertionError):
            self.parser.assert_members(ET.fromstring(
                response.replace("<row>", "<unexpected/><row>", 1)), expected, "A")

    def test_cli_reports_each_expected_mode(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "success.xml"
            path.write_text("""<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body>
              <ExecuteResponse xmlns='urn:schemas-microsoft-com:xml-analysis'><return><root xmlns='urn:schemas-microsoft-com:xml-analysis:empty'/></return></ExecuteResponse>
            </s:Body></s:Envelope>""", encoding="utf-8")
            result = subprocess.run([sys.executable, "-B", str(PARSER), "ddl-success", str(path)],
                                    text=True, capture_output=True, check=False)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("PASS", result.stdout)


if __name__ == "__main__":
    unittest.main()

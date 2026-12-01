#!/usr/bin/env python3
"""A failed Docker inventory cannot prove managed acceptance cleanup."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(os.environ["CUBITUS_TEST_ROOT"]) if "CUBITUS_TEST_ROOT" in os.environ else Path(__file__).resolve().parents[4]
SCRIPT = ROOT / "server/src/test/scripts/verify-managed-ddl.sh"


class ManagedCleanupTest(unittest.TestCase):
    def test_inventory_failures_never_report_checked_teardown_success(self):
        text = SCRIPT.read_text()
        cleanup = "cleanup() {" + text.split("\ncleanup() {", 1)[1].split("\ntrap cleanup EXIT", 1)[0]
        harness = r'''
project=cubitus-managed-123-456
tmp="$TEST_TMP/private"
started=1
mkdir "$tmp"
redact() { command cat; }
timeout() { while [[ $# -gt 0 && $1 != docker ]]; do shift; done; "$@"; }
docker() {
  case "$*" in
    *'label=com.docker.compose.project='*)
      case "$1" in ps) kind=container ;; network) kind=network ;; volume) kind=volume ;; esac
      [[ "$FAIL_CASE" != "$kind" ]] || return 7 ;;
    *'label=org.cubitus.acceptance='*)
      if [[ -f "$TEST_TMP/acceptance-queried" ]]; then kind=acceptance_after
      else kind=acceptance_before; : > "$TEST_TMP/acceptance-queried"; fi
      [[ "$FAIL_CASE" != "$kind" ]] || return 7 ;;
  esac
  return 0
}
''' + cleanup + '\ntrue\ncleanup\n'
        for case in ('success', 'container', 'network', 'volume', 'acceptance_before', 'acceptance_after'):
            with self.subTest(case=case), tempfile.TemporaryDirectory(prefix='cubitus-cleanup-test-') as name:
                result = subprocess.run(['bash', '-c', harness], text=True, capture_output=True,
                    env=dict(os.environ, TEST_TMP=name, FAIL_CASE=case))
                if case == 'success':
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertIn('PASS: checked teardown removed', result.stdout)
                else:
                    self.assertNotEqual(result.returncode, 0, result.stdout)
                    self.assertNotIn('PASS: checked teardown removed', result.stdout)
                    self.assertIn('FAIL: checked teardown failed', result.stderr)


if __name__ == '__main__':
    unittest.main()

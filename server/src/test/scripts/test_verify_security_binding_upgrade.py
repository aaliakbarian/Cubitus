#!/usr/bin/env python3
"""Exercise disposal when Docker creates a resource but its command fails."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("verify-security-binding-upgrade.sh")
MOCK = r'''#!/usr/bin/env python3
import os, pathlib, sys
args = sys.argv[1:]
state = pathlib.Path(os.environ['MOCK_STATE'])
mode = os.environ['MOCK_MODE']
kind = 'network' if args[0] == 'network' else 'container'
command = args[1] if kind == 'network' else args[0]
resource = state / kind
if args[:2] == ['image', 'inspect'] or args[0] == 'info':
    sys.exit(0)
if args[:2] == ['container', 'ls'] or args[:2] == ['network', 'ls']:
    kind = args[0]
    resource = state / kind
    if kind == 'container' and (mode == 'list_failure_pre' and resource.exists() or
            mode == 'list_failure_post' and (state / 'remove-attempted').exists()): sys.exit(1)
    if resource.exists():
        name, owner = resource.read_text().splitlines()
        print(('b' if kind == 'network' else 'a') * 64 + ' ' + name)
    sys.exit(0)
if command in ('create', 'run'):
    name = args[-1] if kind == 'network' else args[args.index('--name') + 1]
    owner = 'foreign' if mode == 'foreign_container' and kind == 'container' else name
    resource.write_text(name + '\n' + owner)
    if kind == 'network' and mode != 'network_lost':
        print('b' * 64)
        sys.exit(0)
    sys.exit(1)
if command == 'inspect':
    if not resource.exists(): sys.exit(1)
    if kind == 'container' and (mode == 'inspect_failure' or
            mode == 'remove_lies' and (state / 'remove-attempted').exists()): sys.exit(1)
    name, owner = resource.read_text().splitlines()
    target = args[-1]
    if target not in (name, ('b' if kind == 'network' else 'a') * 64): sys.exit(1)
    if '--format' in args: print(('b' if kind == 'network' else 'a') * 64 + ' ' + owner)
    else: print('{}')
    sys.exit(0)
if command == 'rm':
    if kind == 'container' and mode == 'remove_lies':
        (state / 'remove-attempted').write_text('yes')
        sys.exit(0)
    if kind == 'container' and mode == 'list_failure_post': (state / 'remove-attempted').write_text('yes')
    if resource.exists(): resource.unlink()
    sys.exit(0)
sys.exit(2)
'''


class CleanupTest(unittest.TestCase):
    def test_partial_create_failures_cleanup_only_owned_resources(self):
        for mode in ('network_lost', 'container_lost', 'foreign_container', 'inspect_failure', 'remove_lies',
                     'list_failure_pre', 'list_failure_post'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory(prefix='cubitus-cleanup-test-') as name:
                root = Path(name)
                script = root / 'server/src/test/scripts/verify-security-binding-upgrade.sh'
                script.parent.mkdir(parents=True)
                shutil.copyfile(SCRIPT, script)
                (root / 'server/target/classes').mkdir(parents=True)
                (root / 'server/target/cubitus-xmla-server-test/WEB-INF/lib').mkdir(parents=True)
                binary = root / 'bin'
                binary.mkdir()
                docker = binary / 'docker'
                docker.write_text(MOCK)
                docker.chmod(0o755)
                javac = binary / 'javac'
                javac.write_text('#!/bin/sh\nexit 0\n')
                javac.chmod(0o755)
                state = root / 'state'
                state.mkdir()
                env = dict(os.environ, PATH=str(binary) + os.pathsep + os.environ['PATH'],
                           MOCK_STATE=str(state), MOCK_MODE=mode, TMPDIR=str(root))
                result = subprocess.run(['bash', str(script)], env=env, text=True, capture_output=True)
                self.assertNotEqual(result.returncode, 0)
                self.assertFalse((state / 'network').exists(), result.stdout + result.stderr)
                not_removed = mode in ('foreign_container', 'inspect_failure', 'remove_lies', 'list_failure_pre')
                self.assertEqual((state / 'container').exists(), not_removed, result.stdout + result.stderr)
                failed_cleanup = not_removed or mode == 'list_failure_post'
                self.assertIn('cleanup status: 1' if failed_cleanup else 'cleanup status: 0', result.stdout)


if __name__ == '__main__':
    unittest.main()

#!/usr/bin/env bash

set +x
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../../../.."
exec server/src/test/scripts/verify-security.sh --hello-world-only

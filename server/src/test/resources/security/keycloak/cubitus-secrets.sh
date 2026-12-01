#!/usr/bin/env bash
# Keycloak accepts secret values through environment variables; Compose receives file references only.
set +x
set -euo pipefail

load_secret() {
  local variable="$1" secret="$2" value=""
  # Read the entire bounded file; success means a NUL or the size limit was reached.
  if IFS= read -r -d '' -n 4099 value < "${secret_root:-/run/secrets}/$secret"; then
    printf 'Keycloak secret unavailable\n' >&2
    return 1
  fi
  if [[ "$value" == *$'\n' ]]; then
    value=${value%$'\n'}
    value=${value%$'\r'}
  fi
  if [[ -z "$value" || "${#value}" -gt 4096 || "$value" == *$'\r'* || "$value" == *$'\n'* ]]; then
    printf 'Keycloak secret unavailable\n' >&2
    return 1
  fi
  export "$variable=$value"
  unset value
}

main() {
  local secret_root=/run/secrets
  load_secret KC_DB_PASSWORD keycloak-db-password
  load_secret KC_BOOTSTRAP_ADMIN_PASSWORD keycloak-admin-password
  load_secret CUBITUS_TEST_SUBJECT_A_PASSWORD subject-a-password
  load_secret CUBITUS_TEST_SUBJECT_B_PASSWORD subject-b-password
  load_secret CUBITUS_TEST_SUBJECT_C_PASSWORD subject-c-password
  load_secret CUBITUS_TEST_SUBJECT_D_PASSWORD subject-d-password
  exec /opt/keycloak/bin/kc.sh "$@"
}

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
  main "$@"
fi

#!/usr/bin/env bash

set -euo pipefail

export LC_ALL=C

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
server_dir="$(cd "$script_dir/../../.." && pwd)"
war="$server_dir/target/cubitus-xmla-server-11.1.0.0-SNAPSHOT.war"
runtime_dependencies="$server_dir/target/runtime-dependencies.txt"

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
expanded="$tmp/war"

fail() {
  printf 'FAIL: %s\n' "$*" >&2
  exit 1
}

require_file() {
  local path="$1"
  local description="$2"
  test -f "$path" || fail "$description is missing: $path"
}

compare_sets() {
  local expected="$1"
  local actual="$2"
  local description="$3"

  if ! cmp -s "$expected" "$actual"; then
    printf 'FAIL: %s differ.\n' "$description" >&2
    printf 'Missing entries:\n' >&2
    comm -23 "$expected" "$actual" >&2 || true
    printf 'Unexpected entries:\n' >&2
    comm -13 "$expected" "$actual" >&2 || true
    printf 'Full diff:\n' >&2
    diff -u "$expected" "$actual" >&2 || true
    exit 1
  fi
}

command -v jar >/dev/null 2>&1 || fail "JDK jar command is not available"
command -v jdeps >/dev/null 2>&1 || fail "JDK jdeps command is not available"
require_file "$war" "XMLA server WAR"
test -s "$runtime_dependencies" \
  || fail "Maven runtime dependency report is missing or empty: $runtime_dependencies"

mkdir "$expanded"
(
  cd "$expanded"
  jar -xf "$war"
)

cup_root="$expanded/WEB-INF/classes/java_cup"
test -d "$cup_root/runtime" || fail "CUP runtime class directory is missing"

printf '%s\n' \
  'java_cup/runtime/Scanner.class' \
  'java_cup/runtime/Symbol.class' \
  'java_cup/runtime/lr_parser.class' \
  'java_cup/runtime/virtual_parse_stack.class' \
  > "$tmp/expected-cup-classes"

find "$cup_root" -mindepth 1 -type f -printf 'java_cup/%P\n' \
  | sort -u > "$tmp/actual-cup-classes"
compare_sets \
  "$tmp/expected-cup-classes" \
  "$tmp/actual-cup-classes" \
  "complete packaged loose java_cup tree"

find "$cup_root" -mindepth 1 -type d -printf '%P\n' \
  | sort -u > "$tmp/actual-cup-directories"
printf '%s\n' runtime > "$tmp/expected-cup-directories"
compare_sets \
  "$tmp/expected-cup-directories" \
  "$tmp/actual-cup-directories" \
  "packaged loose java_cup directories"

unexpected_cup_nodes="$(find "$cup_root" -mindepth 1 \
  ! -type f ! -type d -print)"
if test -n "$unexpected_cup_nodes"; then
  printf 'FAIL: unexpected non-file nodes found in loose java_cup tree:\n%s\n' \
    "$unexpected_cup_nodes" >&2
  exit 1
fi

awk -F: '
  /^[[:space:]]*[[:alnum:]_.-]+:/ {
    path = $NF
    sub(/[[:space:]]+--[[:space:]]+module.*$/, "", path)
    sub(/^[[:space:]]+/, "", path)
    sub(/[[:space:]]+$/, "", path)
    if (path ~ /\.jar$/) {
      count = split(path, parts, "/")
      print parts[count]
    }
  }
' "$runtime_dependencies" | tee "$tmp/runtime-jar-inventory" \
  | sort -u > "$tmp/expected-runtime-jars"

test -s "$tmp/expected-runtime-jars" \
  || fail "no runtime JARs were parsed from $runtime_dependencies"

runtime_lib="$expanded/WEB-INF/lib"
test -d "$runtime_lib" || fail "WEB-INF/lib is missing from the WAR"
find "$runtime_lib" -maxdepth 1 -type f -name '*.jar' -printf '%f\n' \
  | sort -u > "$tmp/actual-runtime-jars"
compare_sets \
  "$tmp/expected-runtime-jars" \
  "$tmp/actual-runtime-jars" \
  "Maven runtime dependencies and packaged WEB-INF/lib JARs"

postgresql_runtime_count="$(grep -Fxc 'postgresql-42.7.14.jar' \
  "$tmp/runtime-jar-inventory" || true)"
test "$postgresql_runtime_count" -eq 1 \
  || fail "expected exactly one postgresql-42.7.14.jar in Maven runtime dependencies, found $postgresql_runtime_count"
postgresql_war_count="$(find "$runtime_lib" -maxdepth 1 -type f \
  -name 'postgresql-42.7.14.jar' -printf '.\n' | wc -l)"
test "$postgresql_war_count" -eq 1 \
  || fail "expected exactly one postgresql-42.7.14.jar in WEB-INF/lib, found $postgresql_war_count"

nimbus_runtime_count="$(grep -Ec '^nimbus-jose-jwt-.*\.jar$' \
  "$tmp/runtime-jar-inventory" || true)"
test "$nimbus_runtime_count" -eq 1 \
  && grep -Fxq 'nimbus-jose-jwt-10.10.jar' "$tmp/runtime-jar-inventory" \
  || fail "expected exactly one nimbus-jose-jwt-10.10.jar in Maven runtime dependencies"
nimbus_war_count="$(find "$runtime_lib" -maxdepth 1 -type f \
  -name 'nimbus-jose-jwt-*.jar' -printf '.\n' | wc -l)"
test "$nimbus_war_count" -eq 1 \
  || fail "expected exactly one Nimbus JAR in WEB-INF/lib, found $nimbus_war_count"
require_file "$runtime_lib/nimbus-jose-jwt-10.10.jar" "Nimbus 10.10 runtime JAR"

unexpected_crypto="$(grep -Ei '^(gson|jcip[^-]*|tink[^-]*|bc[^-]*)-.*\.jar$' \
  "$tmp/runtime-jar-inventory" "$tmp/actual-runtime-jars" || true)"
test -z "$unexpected_crypto" \
  || fail "unexpected Gson, JCIP, Tink, or Bouncy Castle companion JARs: $unexpected_crypto"

mondrian_count="$(find "$runtime_lib" -maxdepth 1 -type f \
  -name 'mondrian-11.1.0.0-SNAPSHOT.jar' -printf '.\n' | wc -l)"
test "$mondrian_count" -eq 1 \
  || fail "expected exactly one mondrian-11.1.0.0-SNAPSHOT.jar, found $mondrian_count"
mondrian_jar="$runtime_lib/mondrian-11.1.0.0-SNAPSHOT.jar"

excluded_jars="$(find "$runtime_lib" -maxdepth 1 -type f \
  \( -iname '*java-cup*' -o -iname '*javacc*' \
     -o -iname '*servlet-api*' -o -iname '*jsp-api*' \) -print)"
if test -n "$excluded_jars"; then
  printf 'FAIL: excluded CUP, JavaCC, Servlet API, or JSP API JARs were packaged:\n%s\n' \
    "$excluded_jars" >&2
  exit 1
fi

packaged_sources="$(find "$expanded" -type f \
  \( -name '*.java' -o -name '*.cup' -o -name '*.jj' \) -print)"
if test -n "$packaged_sources"; then
  printf 'FAIL: source or parser-generator input files were packaged:\n%s\n' \
    "$packaged_sources" >&2
  exit 1
fi

require_file "$expanded/META-INF/licenses/LICENSE.TXT" "project license notice"
require_file "$expanded/META-INF/licenses/CUP-10k-LICENSE.txt" "CUP license notice"
require_file "$expanded/META-INF/licenses/NIMBUS-JOSE-JWT-APACHE-2.0-LICENSE.txt" "Nimbus Apache-2.0 license notice"

for packaged_jar in "$runtime_lib"/*.jar; do
  if ! jar tf "$packaged_jar" > "$tmp/packaged-jar-entries"; then
    fail "could not inspect packaged JAR: $packaged_jar"
  fi
  forbidden_entries="$(awk \
    '/(^|\/)(org\/javacc\/|javacc\/|java_cup\/|jakarta\/servlet\/|javax\/servlet\/)/' \
    "$tmp/packaged-jar-entries")"
  if test -n "$forbidden_entries"; then
    printf 'FAIL: JavaCC, CUP, Servlet API, or JSP API package entries found in %s:\n%s\n' \
      "$packaged_jar" "$forbidden_entries" >&2
    exit 1
  fi
done

if ! jdeps --ignore-missing-deps --multi-release 17 -verbose:class \
    --class-path "$expanded/WEB-INF/classes:$runtime_lib/*" \
    "$mondrian_jar" "$expanded/WEB-INF/classes" \
    > "$tmp/cup-jdeps" 2>&1; then
  cat "$tmp/cup-jdeps" >&2
  fail "jdeps could not analyze the CUP runtime closure"
fi

awk '
  {
    for (field = 1; field <= NF; field++) {
      class_name = $field
      if (class_name ~ /^java_cup\.runtime\.[[:alnum:]_$]+$/) {
        sub(/\$.*/, "", class_name)
        gsub(/\./, "/", class_name)
        print class_name ".class"
      }
    }
  }
' "$tmp/cup-jdeps" | sort -u > "$tmp/actual-cup-closure"

compare_sets \
  "$tmp/expected-cup-classes" \
  "$tmp/actual-cup-closure" \
  "jdeps CUP runtime closure"

health_class="$expanded/WEB-INF/classes/org/cubitus/server/HealthServlet.class"
require_file "$health_class" "HealthServlet bytecode"
if ! jdeps --ignore-missing-deps -verbose:class \
    "$health_class" > "$tmp/health-jdeps" 2>&1; then
  cat "$tmp/health-jdeps" >&2
  fail "jdeps could not analyze HealthServlet independence"
fi

if health_coupling="$(grep -E \
    'mondrian[.]|org[.]olap4j[.]|java[.]sql[.]|javax[.]sql[.]|org[.]cubitus[.]server[.]DatasourceConfigResolver' \
    "$tmp/health-jdeps")"; then
  printf 'FAIL: HealthServlet has forbidden engine, OLAP, SQL, or datasource coupling:\n%s\n' \
    "$health_coupling" >&2
  exit 1
fi

printf 'PASS: XMLA WAR runtime contents, CUP closure, notices, and health independence verified.\n'

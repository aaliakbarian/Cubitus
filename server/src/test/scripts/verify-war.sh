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

cup_classes="$expanded/WEB-INF/classes/java_cup/runtime"
test -d "$cup_classes" || fail "CUP runtime class directory is missing"

printf '%s\n' \
  'java_cup/runtime/Scanner.class' \
  'java_cup/runtime/Symbol.class' \
  'java_cup/runtime/lr_parser.class' \
  'java_cup/runtime/virtual_parse_stack.class' \
  > "$tmp/expected-cup-classes"

find "$cup_classes" -type f -name '*.class' -printf 'java_cup/runtime/%P\n' \
  | sort -u > "$tmp/actual-cup-classes"
compare_sets \
  "$tmp/expected-cup-classes" \
  "$tmp/actual-cup-classes" \
  "packaged CUP runtime classes"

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
' "$runtime_dependencies" | sort -u > "$tmp/expected-runtime-jars"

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

for packaged_jar in "$runtime_lib"/*.jar; do
  if ! jar tf "$packaged_jar" > "$tmp/packaged-jar-entries"; then
    fail "could not inspect packaged JAR: $packaged_jar"
  fi
  tool_entries="$(awk '/(^|\/)org\/javacc\/|(^|\/)javacc\//' \
    "$tmp/packaged-jar-entries")"
  if test -n "$tool_entries"; then
    printf 'FAIL: JavaCC tool package entries found in %s:\n%s\n' \
      "$packaged_jar" "$tool_entries" >&2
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

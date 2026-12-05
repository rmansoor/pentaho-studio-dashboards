#!/usr/bin/env bash
# Builds the backend jar + web app and assembles dist/studio-dashboards (+ zip).
# Needs pentaho-studio-common next to this repo: its jar installed (cd java && mvn install) and its
# web package checked out (linked as @studio/common).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
PENTAHO_LIB="${PENTAHO_LIB:-$HOME/Downloads/pentaho-server/tomcat/webapps/pentaho/WEB-INF/lib}"
PENTAHO_VERSION="${PENTAHO_VERSION:-$(ls "$PENTAHO_LIB" | sed -n 's/^pentaho-platform-core-\(.*\)\.jar$/\1/p' | head -1)}"
JACKSON_VERSION="${JACKSON_VERSION:-$(ls "$PENTAHO_LIB" | sed -n 's/^jackson-databind-\(.*\)\.jar$/\1/p' | head -1)}"
MVN_SETTINGS="${MVN_SETTINGS:-$ROOT/../maven-config/settings.xml}"
COMMON_JAR="${COMMON_JAR:-$HOME/.m2/repository/org/pentaho/studio/studio-common/0.1.0/studio-common-0.1.0.jar}"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21 2>/dev/null || true)}"
export JAVA_HOME

if [[ "${SKIP_BACKEND:-0}" != "1" ]]; then
  (cd "$ROOT/backend" && mvn -q -B ${MVN_SETTINGS:+-s "$MVN_SETTINGS"} -Dpentaho.lib="$PENTAHO_LIB" \
    -Dpentaho.version="$PENTAHO_VERSION" -Djackson.version="$JACKSON_VERSION" package)
fi
if [[ "${SKIP_WEB:-0}" != "1" ]]; then
  # unit and component tests, with the coverage gate on params.ts / exec.ts (vite.config.ts); SKIP_TESTS=1 skips
  if [[ "${SKIP_TESTS:-0}" != "1" ]]; then
    (cd "$ROOT/frontend" && npm run -s test:coverage)
  fi
  (cd "$ROOT/frontend" && npm run -s build)
fi

OUT="$ROOT/dist/studio-dashboards"
rm -rf "$OUT" && mkdir -p "$OUT/lib" "$OUT/resources/web"
cp "$ROOT/plugin/plugin.xml" "$ROOT/plugin/plugin.spring.xml" "$ROOT/plugin/settings.xml" "$OUT/"
cp "$ROOT/backend/target/studio-dashboards-backend.jar" "$COMMON_JAR" "$OUT/lib/"
# the widget assistant's Anthropic SDK and what it needs (CWBA-151)
cp "$ROOT/backend/target/lib/"*.jar "$OUT/lib/"
cp -R "$ROOT/frontend/dist/." "$OUT/resources/web/"
(cd "$ROOT/dist" && rm -f studio-dashboards.zip && zip -qr studio-dashboards.zip studio-dashboards)
echo "Assembled $OUT and dist/studio-dashboards.zip"

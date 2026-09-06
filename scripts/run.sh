#!/usr/bin/env sh
set -eu

PROJECT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
JAR="$PROJECT_DIR/build/campusindex.jar"
if [ ! -f "$JAR" ]; then
  "$PROJECT_DIR/scripts/build.sh"
fi
if [ "$#" -eq 0 ]; then
  set -- serve
fi
cd "$PROJECT_DIR"
if [ -n "${JAVA_HOME:-}" ]; then
  JAVA="$JAVA_HOME/bin/java"
else
  JAVA=java
fi
exec "$JAVA" --add-modules jdk.httpserver -jar "$JAR" "$@"

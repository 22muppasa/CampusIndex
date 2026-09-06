#!/usr/bin/env sh
set -eu

PROJECT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
BUILD_DIR="$PROJECT_DIR/build"
CLASSES_DIR="$BUILD_DIR/classes"
TEST_CLASSES_DIR="$BUILD_DIR/test-classes"
cd "$PROJECT_DIR"

if [ -n "${JAVA_HOME:-}" ]; then
  JAVAC="$JAVA_HOME/bin/javac"
  JAVA="$JAVA_HOME/bin/java"
  JAR="$JAVA_HOME/bin/jar"
else
  JAVAC=javac
  JAVA=java
  JAR=jar
fi

rm -rf -- "$BUILD_DIR"
mkdir -p "$CLASSES_DIR" "$TEST_CLASSES_DIR"
find src/main/java -name '*.java' -print > "$BUILD_DIR/main-sources.txt"
"$JAVAC" --release 21 --add-modules jdk.httpserver -Xlint:all -Werror \
  -d "$CLASSES_DIR" @"$BUILD_DIR/main-sources.txt"
cp -R "$PROJECT_DIR/src/main/resources/." "$CLASSES_DIR/"
"$JAR" --create --file "$BUILD_DIR/campusindex.jar" \
  --main-class edu.illinois.campusindex.Main -C "$CLASSES_DIR" .

if [ "${1:-}" != "--skip-tests" ]; then
  find src/test/java -name '*.java' -print > "$BUILD_DIR/test-sources.txt"
  "$JAVAC" --release 21 --add-modules jdk.httpserver -Xlint:all -Werror \
    -cp "$CLASSES_DIR" -d "$TEST_CLASSES_DIR" @"$BUILD_DIR/test-sources.txt"
  "$JAVA" --add-modules jdk.httpserver -cp "$CLASSES_DIR:$TEST_CLASSES_DIR" \
    edu.illinois.campusindex.TestRunner
fi

printf 'Built %s\n' "$BUILD_DIR/campusindex.jar"

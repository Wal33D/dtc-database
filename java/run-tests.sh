#!/bin/sh
# Compiles every .java file in this folder and runs the shared lookup cases
# (tests/lookup_cases.json) against data/dtc_codes.db. Then does the same for
# the Android wrapper, against the database in its assets (android/jvm-test),
# and runs the Android module's JUnit tests (dtc-database-android/src/test).
#
# Needs a JDK (8 or later), the sqlite-jdbc driver and JUnit 4. Point
# SQLITE_JDBC_JAR, JUNIT_JAR and HAMCREST_JAR at copies you already have, or
# the pinned releases are fetched once from Maven Central into java/build/ and
# checked against their SHA-256.
set -eu
cd "$(dirname "$0")"

mkdir -p build

# pinned_jar <your own copy, or empty> <Maven Central folder> <file> <SHA-256>
# Sets PINNED_JAR to your copy, or to build/<file>, fetched if it is not there.
pinned_jar() {
    PINNED_JAR="$1"
    if [ -z "$PINNED_JAR" ]; then
        PINNED_JAR="build/$3"
        if [ ! -f "$PINNED_JAR" ]; then
            curl -fsSL -o "$PINNED_JAR.part" "https://repo1.maven.org/maven2/$2/$3"
            if command -v sha256sum >/dev/null 2>&1; then
                GOT=$(sha256sum "$PINNED_JAR.part" | cut -d' ' -f1)
            else
                GOT=$(shasum -a 256 "$PINNED_JAR.part" | cut -d' ' -f1)
            fi
            if [ "$GOT" != "$4" ]; then
                rm -f "$PINNED_JAR.part"
                echo "$3: checksum mismatch ($GOT)" >&2
                exit 1
            fi
            mv "$PINNED_JAR.part" "$PINNED_JAR"
        fi
    fi
    if [ ! -f "$PINNED_JAR" ]; then
        echo "jar not found at $PINNED_JAR" >&2
        exit 1
    fi
}

pinned_jar "${SQLITE_JDBC_JAR:-}" org/xerial/sqlite-jdbc/3.41.2.2 sqlite-jdbc-3.41.2.2.jar \
    0cdab410947e04b6743df99cf1543267ddd107357d6f76948d145be590fd497d
JAR="$PINNED_JAR"
pinned_jar "${JUNIT_JAR:-}" junit/junit/4.13.2 junit-4.13.2.jar \
    8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3
JUNIT="$PINNED_JAR"
pinned_jar "${HAMCREST_JAR:-}" org/hamcrest/hamcrest-core/1.3 hamcrest-core-1.3.jar \
    66fdef91e9739348df7a096aa384a5685f4e875584cce89386a7a47251c4d8e9
JUNIT="$JUNIT:$PINNED_JAR"

# Every .java file here must compile under its own name.
rm -rf build/classes
mkdir -p build/classes
javac -d build/classes ./*.java
java -cp "build/classes:$JAR" com.dtcdatabase.LookupCasesTest \
    ../data/dtc_codes.db ../tests/lookup_cases.json

# The Android wrapper, on the JVM: its real sources, compiled with stand-ins
# for the few Android classes it uses (android/jvm-test/README.md). No Android
# SDK or device is needed.
ANDROID=../android
rm -rf build/android-classes
mkdir -p build/android-classes
find "$ANDROID/jvm-test" "$ANDROID/dtc-database-android/src/main/java" -name '*.java' \
    > build/android-sources.txt
javac -d build/android-classes @build/android-sources.txt
java -cp "build/android-classes:$JAR" com.dtcdatabase.AndroidLookupCasesTest \
    "$ANDROID/dtc-database-android/src/main/assets" ../tests/lookup_cases.json

# The Android module's JUnit tests, the ones Gradle runs as
# :dtc-database-android:testReleaseUnitTest: every *Test class under src/test,
# against the wrapper classes compiled above.
UNIT="$ANDROID/dtc-database-android/src/test/java"
rm -rf build/android-test-classes
mkdir -p build/android-test-classes
find "$UNIT" -name '*.java' > build/android-test-sources.txt
javac -cp "build/android-classes:$JUNIT" -d build/android-test-classes \
    @build/android-test-sources.txt
TESTS=$(find "$UNIT" -name '*Test.java' | sort \
    | sed -e "s|^$UNIT/||" -e 's|\.java$||' -e 's|/|.|g')
if [ -z "$TESTS" ]; then
    echo "no *Test.java under $UNIT" >&2
    exit 1
fi
# TESTS is left unquoted: one class name for each word.
java -cp "build/android-classes:build/android-test-classes:$JUNIT" \
    org.junit.runner.JUnitCore $TESTS

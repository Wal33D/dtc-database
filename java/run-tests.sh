#!/bin/sh
# Compiles every .java file in this folder and runs the shared lookup cases
# (tests/lookup_cases.json) against data/dtc_codes.db. Then does the same for
# the Android wrapper, against the database in its assets (android/jvm-test).
#
# Needs a JDK (8 or later) and the sqlite-jdbc driver. Point SQLITE_JDBC_JAR at
# a copy you already have, or the pinned release is fetched once from Maven
# Central into java/build/ and checked against its SHA-256.
set -eu
cd "$(dirname "$0")"

VERSION=3.41.2.2
SHA256=0cdab410947e04b6743df99cf1543267ddd107357d6f76948d145be590fd497d

mkdir -p build
JAR="${SQLITE_JDBC_JAR:-}"
if [ -z "$JAR" ]; then
    JAR="build/sqlite-jdbc-$VERSION.jar"
    if [ ! -f "$JAR" ]; then
        curl -fsSL -o "$JAR.part" \
            "https://repo1.maven.org/maven2/org/xerial/sqlite-jdbc/$VERSION/sqlite-jdbc-$VERSION.jar"
        if command -v sha256sum >/dev/null 2>&1; then
            GOT=$(sha256sum "$JAR.part" | cut -d' ' -f1)
        else
            GOT=$(shasum -a 256 "$JAR.part" | cut -d' ' -f1)
        fi
        if [ "$GOT" != "$SHA256" ]; then
            rm -f "$JAR.part"
            echo "sqlite-jdbc $VERSION: checksum mismatch ($GOT)" >&2
            exit 1
        fi
        mv "$JAR.part" "$JAR"
    fi
fi
if [ ! -f "$JAR" ]; then
    echo "sqlite-jdbc jar not found at $JAR" >&2
    exit 1
fi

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

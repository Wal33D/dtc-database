#!/bin/sh
# Compiles every .java file in this folder and runs the shared lookup cases
# (tests/lookup_cases.json) against data/dtc_codes.db.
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

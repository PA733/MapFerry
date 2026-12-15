#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
artifact=com/vaadin/external/google/android-json/0.0.20131108.vaadin1
jar=${ANDROID_JSON_JAR:-"$HOME/.m2/repository/$artifact/android-json-0.0.20131108.vaadin1.jar"}
if [[ ! -r "$jar" ]]; then
    echo "Set ANDROID_JSON_JAR to the android-json runtime jar, or run ./gradlew :core:check from the project root." >&2
    exit 1
fi
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
mapfile -t sources < <(find src/main/java src/test/java -name '*.java')
javac --release 17 -encoding UTF-8 -cp "$jar" -d "$out" "${sources[@]}"
java -cp "$out:$jar:src/test/resources" com.ypemc.mapferry.core.PlaceSearchTest

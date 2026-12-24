#!/usr/bin/env bash
# Build an isolated debug APK without touching the regular application or its data.
set -eu
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
echo "Benchmark project: $work"
cp -r gradle gradle.properties settings.gradle.kts build.gradle.kts gradlew "$work/"
mkdir "$work/app"
cp -r app/src app/build.gradle.kts app/proguard-rules.pro "$work/app/"
sed -i 's/applicationId = "com.noteit.app"/applicationId = "com.noteit.syncbench"/' "$work/app/build.gradle.kts"
grep -q 'applicationId = "com.noteit.syncbench"' "$work/app/build.gradle.kts"
dest="$work/app/src/main/java/com/noteit/app"
cp tools/syncbench/Bench.kt "$dest/MainActivity.kt"
cp tools/syncbench/SyncRoundTrip.kt "$dest/"
cd "$work"
bash gradlew --offline assembleDebug
echo "$work/app/build/outputs/apk/debug/app-debug.apk"

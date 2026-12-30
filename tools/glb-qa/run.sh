#!/usr/bin/env bash
set -eu
: "${GRADLE_HOME:?set GRADLE_HOME to Gradle 9.4.1}"
: "${JSON_JAR:?set JSON_JAR to org.json 20250517}"
qa=${OUT_TEMP:-.research/glb-host}
out=${OUT:-dist/checks/glb-host}
p=app/src/main/java/app/hoshino/harness/ui/preview
libs="$GRADLE_HOME/lib"
cp="$libs/kotlin-stdlib-2.3.0.jar:$JSON_JAR"
mkdir -p "$qa" "$out"
java -Xmx480m -XX:ActiveProcessorCount=2 -cp "$libs/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
 -jvm-target 17 -no-stdlib -no-reflect -cp "$cp" "$p/GlbMesh.kt" "$p/GlbSurface.kt" tools/glb-qa/Sample.kt -d "$qa/mesh.jar"
java -Xmx300m -XX:ActiveProcessorCount=2 -cp "$qa/mesh.jar:$cp" app.hoshino.harness.ui.preview.SampleKt \
 app/src/test/resources/m4/gyroscope.glb "$qa"
python3 tools/glb-qa/egl.py --mesh "$qa" --out "$out" "$@"
python3 tools/glb-qa/egl.py --mesh "$qa" --out "$out/chunks" --chunk-test

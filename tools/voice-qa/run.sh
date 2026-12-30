#!/usr/bin/env bash
# Run from the repository root, using a local Gradle 9.4.1 distribution and pinned ONNX Runtime jar.
set -eu
: "${GRADLE_HOME:?point GRADLE_HOME at Gradle 9.4.1}"
: "${ORT_JAR:?point ORT_JAR at onnxruntime-1.22.0.jar}"
: "${MELO_DIR:?point MELO_DIR at the vits-melo-tts-zh_en model}"
echo "41bb3b51b6a2e489cd39f538d5a1c74e4333845ab1ccad63e752b6f19ebeee45  $ORT_JAR" | sha256sum --check -
out="${1:-dist/checks/speech}"
qa="${2:-.research/part2/voice-qa}"
assets=app/src/main/assets/voice
p=core-bridge/src/main/java/dev/hoshino/bridge/voice
j=app/src/main/java/app/hoshino/harness/voice
libs="$GRADLE_HOME/lib"
cp="$libs/kotlin-stdlib-2.3.0.jar:$ORT_JAR"
mkdir -p "$out" "$qa"
java -Xmx670m -XX:ActiveProcessorCount=3 -cp "$libs/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
 -jvm-target 17 -no-stdlib -no-reflect -cp "$cp" "$p/VoiceWindow.kt" "$p/LogMel80.kt" "$p/ScreenGrammar.kt" "$p/CommandCtc.kt" \
 "$j/LocalSpeech.kt" tools/voice-qa/VoiceEval.kt -d "$qa/voice-eval.jar"
rc=0
for suite in dev challenge stress; do
  src="$qa/$suite"
  if [ ! -f "$src/manifest.json" ]; then
    python3 tools/voice-qa/make-cases.py "$src" --model "$MELO_DIR" --suite "$suite"
  fi
  python3 - "$src" <<'PY'
from pathlib import Path
import json, sys, hashlib
d=Path(sys.argv[1])
for x in json.loads((d/'manifest.json').read_text()):
    assert hashlib.sha256((d/(x['id']+'.wav')).read_bytes()).hexdigest()==x['sha256']
PY
  java -Xmx500m -XX:ActiveProcessorCount=3 -cp "$qa/voice-eval.jar:$cp" app.hoshino.harness.voice.VoiceEvalKt \
   "$assets" "$src" "$src/eval.tsv" "$src" vad >"$out/$suite.log"
  python3 tools/voice-qa/report.py "$out/$suite.log" "$out/$suite.json" "$src/manifest.json" || rc=1
done
exit "$rc"

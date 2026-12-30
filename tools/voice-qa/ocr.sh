#!/usr/bin/env bash
set -euo pipefail
out="$1"
image="$2"
qa=".research/part2/voice-qa"
p="app/src/main/java/app/hoshino/harness/phone/ocr"
ocr=app/src/main/assets/ocr
libs="$GRADLE_HOME/lib"
cp="$libs/kotlin-stdlib-2.3.0.jar:$ORT_JAR"
det="$ocr/ch_PP-OCRv4_det_infer.onnx"
rec="$ocr/ch_PP-OCRv4_rec_infer.onnx"
mkdir -p "$qa" "$out"
{
  echo "41bb3b51b6a2e489cd39f538d5a1c74e4333845ab1ccad63e752b6f19ebeee45  $ORT_JAR"
  echo "d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9  $det"
  echo "48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b  $rec"
} | sha256sum --check -
sha256sum "$image" "$det" "$rec" "$p/OcrPipeline.kt" > "$out/sources.sha256"
{
 echo 'package app.hoshino.harness.phone.ocr'
 sed -n '/^data class OcrLine/,/^}/p' "$p/OcrModel.kt"
} > "$qa/OcrLine.kt"
java -Xmx600m -XX:ActiveProcessorCount=3 -cp "$libs/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
 -jvm-target 17 -no-stdlib -no-reflect -cp "$cp" "$p/OcrPipeline.kt" "$qa/OcrLine.kt" tools/voice-qa/OcrBench.kt -d "$qa/ocr-eval.jar"
java -Xmx550m -XX:ActiveProcessorCount=4 -cp "$qa/ocr-eval.jar:$cp" app.hoshino.harness.phone.ocr.OcrBenchKt \
 "$det" "$rec" "$image" "${OCR_THREADS:-2}" | tee "$out/metrics.tsv"

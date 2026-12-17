#!/usr/bin/env bash
# Runs the JVM tests for the pure-Kotlin parts (no Android, no model needed).
# Needs: kotlinc on PATH (kotlinc >= 2.x), java, python3 with numpy + librosa (pip install numpy librosa)
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
SRC="$HERE/../app/src/main/java/com/example/qurancoach"
KLIB="$(dirname "$(readlink -f "$(which kotlinc)")")/../lib"
CO="$KLIB/kotlinx-coroutines-core-jvm.jar"
P=com/example/qurancoach

echo "== unit: LogMel vs numpy/librosa reference, Align, WordTracker =="
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
mkdir -p "$W/u/$P"/{align,model,data}
cp "$SRC/align/Align.kt" "$W/u/$P/align/"; cp "$SRC/model/LogMel.kt" "$W/u/$P/model/"
cp "$HERE/unit/RefWordStub.kt" "$W/u/$P/data/"; cp "$HERE/unit/HeardStub.kt" "$W/u/$P/model/"
cp "$HERE/unit/Main.kt" "$W/u/Main.kt"; cp "$HERE/unit/ref.py" "$W/u/"
( cd "$W/u" && python3 ref.py && kotlinc Main.kt com -include-runtime -d t.jar 2>/dev/null && java -jar t.jar )

echo "== e2e: engine + corpus + segmenter with a fake model =="
mkdir -p "$W/e/$P"/{align,model,data,audio,engine} "$W/e/android/content"
cp "$SRC/align/Align.kt" "$W/e/$P/align/"; cp "$SRC/model/LogMel.kt" "$W/e/$P/model/"
cp "$SRC/data/Corpus.kt" "$W/e/$P/data/"; cp "$SRC/engine/RecitationEngine.kt" "$W/e/$P/engine/"
{ echo 'package com.example.qurancoach.audio'; echo 'import kotlin.math.sqrt'; echo 'const val SAMPLE_RATE = 16_000'; echo 'const val CHUNK_MS = 100'; sed -n '/^class PhraseSegmenter/,$p' "$SRC/audio/Audio.kt"; } > "$W/e/$P/audio/SegOnly.kt"
cp "$HERE/e2e/android_stub/content/Context.kt" "$W/e/android/content/"
cp "$HERE/e2e/FakePhonemeModel.kt" "$W/e/$P/model/PhonemeModel.kt"
cp "$HERE/e2e/Main.kt" "$W/e/Main.kt"; cp "$HERE/e2e/gen_mini.py" "$W/e/"
( cd "$W/e" && python3 gen_mini.py && kotlinc Main.kt com android -cp "$CO" -include-runtime -d t.jar 2>/dev/null && java -cp "t.jar:$CO" MainKt )

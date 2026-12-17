#!/bin/sh
# Headless build + test of the Android-free core (needs kotlinc on PATH).
# Optional: ANDROID_JAR=/path/to/android.jar also type-checks the UI files (MainActivity, CadView, LinetypePreview).
set -e
cd "$(dirname "$0")"
SRC=app/src/main/java/com/example/minicad
OUT=${TMPDIR:-/tmp}/minicad-tests
mkdir -p "$OUT"
CORE="$SRC/Model.kt $SRC/Geometry.kt $SRC/Modify.kt $SRC/Snap.kt $SRC/Engine.kt $SRC/Commands.kt $SRC/Dxf.kt $SRC/DxfReader.kt $SRC/Measure.kt $SRC/Units.kt $SRC/TextCodec.kt $SRC/ArcBuild.kt $SRC/Dimension.kt $SRC/Selection.kt $SRC/PolyBulge.kt $SRC/Ellipse.kt $SRC/Hatch.kt $SRC/Spline.kt"
if [ -n "$ANDROID_JAR" ]; then
  echo "== compiling full app against $ANDROID_JAR"
  kotlinc -cp "$ANDROID_JAR" $CORE $SRC/MainActivity.kt $SRC/CadView.kt $SRC/LinetypePreview.kt -d "$OUT/app.jar"
fi
kotlinc $CORE tests/Tests.kt -d "$OUT/t.jar"
kotlin -cp "$OUT/t.jar" com.example.minicad.TestsKt

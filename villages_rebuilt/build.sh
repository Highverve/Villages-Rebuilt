#!/usr/bin/env bash
# Builds villages_rebuilt-1.0.0.jar against the launcher's installed NeoForge 21.1.267 libraries.
# Usage (Git Bash): ./build.sh 
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd -W 2>/dev/null || pwd)"
source "$(dirname "$0")/../build-env.sh"

CP="$LW/net/neoforged/neoforge/21.1.267/neoforge-21.1.267-client.jar"
CP="$CP;$LW/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-srg.jar"
CP="$CP;$LW/net/neoforged/neoforge/21.1.267/neoforge-21.1.267-universal.jar"
for j in $(cd "$LB" && find . -name '*.jar' | grep -vE "net/neoforged/neoforge/|net/minecraft/client/" | sed 's|^\./||'); do
  CP="$CP;$LW/$j"
done

for j in "$MC_MODS"/Jade-1.21.1-NeoForge-*.jar "$MC_MODS"/waystones-neoforge-1.21.1-*.jar "$MC_MODS"/TravelersTitles-1.21.1-NeoForge-*.jar; do
  CP="$CP;$(cygpath -m "$j")"
done

OUT="$HERE/build"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
# classpath and sources go in an argument file: the command line got too long for Windows
ARGS="$OUT/javac-args.txt"
{
  echo "-cp"
  echo "\"$CP\""
  find "$HERE/src" -name '*.java' | while IFS= read -r f; do echo "\"$f\""; done
} > "$ARGS"
"$JDK/javac" --release 21 -encoding UTF-8 -nowarn -proc:none -d "$OUT/classes" "@$ARGS"
cp -r "$HERE/res/." "$OUT/classes/"
cp "$HERE/../LICENSE" "$OUT/classes/META-INF/LICENSE" 2>/dev/null || { mkdir -p "$OUT/classes/META-INF"; cp "$HERE/../LICENSE" "$OUT/classes/META-INF/LICENSE"; }
"$JDK/jar" --create --file "$OUT/villages_rebuilt-1.0.0.jar" -C "$OUT/classes" .
echo "Built $OUT/villages_rebuilt-1.0.0.jar"

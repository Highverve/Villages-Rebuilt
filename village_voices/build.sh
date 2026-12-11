#!/usr/bin/env bash
# Builds village_voices-1.1.0.jar against the launcher's installed NeoForge 21.1.267 libraries.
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

CP="$CP;$HERE/../action_text/build/action_text-1.0.0.jar;$HERE/../villages_rebuilt/build/villages_rebuilt-1.1.0.jar"
OUT="$HERE/build"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
"$JDK/javac" --release 21 -encoding UTF-8 -nowarn -proc:none -d "$OUT/classes" -cp "$CP" "$HERE"/src/io/github/highverve/villagevoices/*.java
cp -r "$HERE/res/." "$OUT/classes/"
cp "$HERE/../LICENSE" "$OUT/classes/META-INF/LICENSE" 2>/dev/null || { mkdir -p "$OUT/classes/META-INF"; cp "$HERE/../LICENSE" "$OUT/classes/META-INF/LICENSE"; }
"$JDK/jar" --create --file "$OUT/village_voices-1.1.0.jar" -C "$OUT/classes" .
echo "Built $OUT/village_voices-1.1.0.jar"

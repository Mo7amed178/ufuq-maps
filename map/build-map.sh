#!/bin/zsh
# Builds map/<area>.pmtiles from the latest Geofabrik extract, then (optionally) pushes it to the phone.
#   ./map/build-map.sh                 -> gcc-states (Saudi + Gulf)
#   ./map/build-map.sh monaco          (tiny test area)
#   ./map/build-map.sh gcc-states --push
set -e
cd "$(dirname "$0")"
AREA=${1:-gcc-states}
JAR=planetiler.jar

# Planetiler needs Java 25+. Use $PLANETILER_JAVA, else Homebrew's openjdk, else whatever "java" is.
JAVA=${PLANETILER_JAVA:-}
if [[ -z $JAVA ]]; then
  for c in /opt/homebrew/opt/openjdk/bin/java /opt/homebrew/opt/openjdk@26/bin/java /opt/homebrew/opt/openjdk@25/bin/java java; do
    v=$("$c" -version 2>&1 | head -1 | sed -E 's/.*version "([0-9]+).*/\1/') || continue
    if [[ $v -ge 25 ]]; then JAVA=$c; break; fi
  done
fi
[[ -z $JAVA ]] && { echo "Need Java 25 or newer (brew install openjdk)"; exit 1; }
PLANETILER_VERSION=0.11.2

if [[ ! -f $JAR ]]; then
  echo "Downloading Planetiler $PLANETILER_VERSION ..."
  curl -fL -o $JAR "https://github.com/onthegomap/planetiler/releases/download/v$PLANETILER_VERSION/planetiler.jar"
fi

"$JAVA" -Xmx4g -jar $JAR generate-custom \
  --schema=drive-map.yml \
  --area="$AREA" \
  --download \
  --tmpdir=data/tmp \
  --output="$AREA.pmtiles" \
  --force

echo "Built map/$AREA.pmtiles"

if [[ "$2" == "--push" ]]; then
  adb push "$AREA.pmtiles" /sdcard/Android/data/com.mj.osmdrive/files/map.pmtiles
  echo "Pushed to phone. Restart the app."
fi

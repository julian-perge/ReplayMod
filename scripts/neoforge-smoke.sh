#!/usr/bin/env bash
# Smoke check for the NeoForge 1.21.1 build.
# It builds the mod, starts the dev client with SmokeTest.java switched on, and checks what the client made:
# a recording, a screenshot of the replay viewer and a rendered MP4 of 5 seconds or more.
#
# Usage: scripts/neoforge-smoke.sh <plain|sodium-iris> <evidence dir>
#   plain        the mod alone
#   sodium-iris  the mod plus copies of the Sodium, Sodium Extra and Iris jars from SMOKE_GRAPHICS_MODS
# Environment:
#   SMOKE_REPO           the checkout to test (default: the checkout which holds this script)
#   SMOKE_GRAPHICS_MODS  the folder with the graphics jars (default: the All of Create instance)
set -u

setup=${1:?usage: neoforge-smoke.sh <plain|sodium-iris> <evidence dir>}
evidence=${2:?usage: neoforge-smoke.sh <plain|sodium-iris> <evidence dir>}
repo=${SMOKE_REPO:-$(cd "$(dirname "$0")/.." && pwd)}
graphics_mods=${SMOKE_GRAPHICS_MODS:-$HOME/Documents/curseforge/minecraft/Instances/All of Create/mods}
project=1.21.1-neoforge
run_dir="$repo/versions/$project/run/smoke-$setup"
failures=0

pass() { echo "PASS  $1"; }
fail() { echo "FAIL  $1"; failures=$((failures + 1)); }
check() {
    local description=$1
    shift
    if "$@" >/dev/null 2>&1; then pass "$description"; else fail "$description"; fi
}
not() { ! "$@"; }

case "$setup" in
    plain | sodium-iris) ;;
    *) echo "unknown setup: $setup" >&2; exit 2 ;;
esac

mkdir -p "$evidence"
evidence=$(cd "$evidence" && pwd)
rm -f "$evidence"/*.mcpr "$evidence"/*.png "$evidence"/render.mp4 "$evidence"/result.txt "$evidence"/client.log

echo "== smoke check: $setup, repo $repo, commit $(git -C "$repo" rev-parse --short HEAD)"

echo "== build"
if (cd "$repo" && ./gradlew ":$project:build"); then
    pass "gradle :$project:build"
else
    fail "gradle :$project:build"
fi

echo "== client run"
rm -rf "$run_dir"
mkdir -p "$run_dir/mods"
# Without these options the client opens the accessibility screen first, pauses when its window loses focus,
# and shows the Social Interactions toast in the replay.
cat >"$run_dir/options.txt" <<'EOF'
joinedFirstServer:true
onboardAccessibility:false
pauseOnLostFocus:false
tutorialStep:none
soundCategory_master:0.0
EOF
if [ "$setup" = sodium-iris ]; then
    for name in sodium-neoforge sodium-extra-neoforge iris-neoforge; do
        jar=$(find "$graphics_mods" -maxdepth 1 -name "$name-*.jar" | head -n 1)
        if [ -n "$jar" ] && cp "$jar" "$run_dir/mods/"; then
            pass "copied $(basename "$jar")"
        else
            fail "no $name jar in $graphics_mods"
        fi
    done
fi
(cd "$repo" && ./gradlew ":$project:runClient" \
    "-Preplaymod.smokeTest=$evidence" \
    "-Preplaymod.smokeTest.ffmpeg=$(command -v ffmpeg)" \
    "-Preplaymod.smokeTest.runDir=run/smoke-$setup")
echo "runClient exit code: $?"
[ -f "$run_dir/logs/latest.log" ] && cp "$run_dir/logs/latest.log" "$evidence/client.log"

echo "== results"
check "the client reports PASS in result.txt" grep -qx PASS "$evidence/result.txt"
if [ "$setup" = sodium-iris ]; then
    check "the client loaded Sodium" grep -q -E "Sodium [0-9][^ ]* \(sodium\)" "$evidence/client.log"
    check "the client loaded Iris" grep -q -E "Iris [0-9][^ ]* \(iris\)" "$evidence/client.log"
    check "ReplayMod found the Flawless Frames hook of Sodium" not grep -q "Sodium has no Flawless Frames hook" "$evidence/client.log"
fi

recording=$(find "$run_dir/replay_recordings" -maxdepth 1 -name '*.mcpr' 2>/dev/null | head -n 1)
if [ -n "$recording" ]; then
    cp "$recording" "$evidence/recording.mcpr"
fi
check "recording.mcpr exists" test -s "$evidence/recording.mcpr"
check "recording.mcpr holds packet data" sh -c "[ \"\$(unzip -p '$evidence/recording.mcpr' recording.tmcpr | head -c 1 | wc -c)\" -eq 1 ]"
check "recording.mcpr is for Minecraft 1.21.1" sh -c "unzip -p '$evidence/recording.mcpr' metaData.json | grep -q '\"mcversion\":\"1.21.1\"'"

for shot in viewer-list.png viewer.png; do
    check "$shot is a PNG of 20 kB or more" sh -c "file '$evidence/$shot' | grep -q 'PNG image data' && [ \$(wc -c <'$evidence/$shot') -ge 20000 ]"
done

duration=$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$evidence/render.mp4" 2>/dev/null)
echo "render.mp4 duration: ${duration:-none}"
check "render.mp4 lasts 5 seconds or more" awk -v d="${duration:-0}" 'BEGIN { exit !(d >= 5) }'
check "render.mp4 is 1280x720 H.264" sh -c "ffprobe -v error -select_streams v:0 -show_entries stream=codec_name,width,height -of csv=p=0 '$evidence/render.mp4' | grep -qx 'h264,1280,720'"

frame=1
for second in 1 3 5; do
    ffmpeg -v error -y -ss "$second" -i "$evidence/render.mp4" -frames:v 1 "$evidence/frame-$frame.png" 2>/dev/null
    # A frame of one flat colour compresses to a few kB.
    check "frame-$frame.png (second $second) is a PNG of 50 kB or more" sh -c "[ \$(wc -c <'$evidence/frame-$frame.png') -ge 50000 ]"
    frame=$((frame + 1))
done
check "frame-1.png and frame-3.png differ" sh -c "[ -s '$evidence/frame-1.png' ] && [ -s '$evidence/frame-3.png' ] && ! cmp -s '$evidence/frame-1.png' '$evidence/frame-3.png'"

echo "== $failures check(s) failed"
[ "$failures" -eq 0 ]

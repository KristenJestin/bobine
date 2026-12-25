#!/bin/bash
# The emulator's job (`.github/workflows/android-emulator.yml`), from the repository's root on a
# GitHub runner (ubuntu, the Android SDK and NDK, KVM): the films the tests play, generated with
# ffmpeg; the debug APK (the Rust core in it) and its test APK; an x86_64 emulator (API 34,
# google_apis); the instrumentation tests (`app/src/androidTest`), then their screenshots and
# report, copied to $OUT:
#   $OUT/screens/<test>-<step>.png, $OUT/instrument.txt, $OUT/logcat.txt, and $OUT/again.txt for
#   the failed tests run again alone
#   OUT=<folder> apps/android/emulator.sh
set -euo pipefail
started=$SECONDS
android=$(pwd)/apps/android
out=${OUT:?the folder the screenshots and the report go to}
mkdir -p "$out"
log=$(mktemp -d)
sdk=$ANDROID_HOME/cmdline-tools/latest/bin
adb=$ANDROID_HOME/platform-tools/adb
image="system-images;android-34;google_apis;x86_64"
media=$android/app/build/emulator-media
# avdmanager and the emulator look for the AVD in different places unless both are told the one.
export ANDROID_USER_HOME=$log/android-user
export ANDROID_AVD_HOME=$ANDROID_USER_HOME/avd
mkdir -p "$ANDROID_AVD_HOME"
step() { echo "== $(( SECONDS - started )) s: $*"; }

step "KVM for the runner's user"
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' |
  sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null
sudo udevadm control --reload-rules
sudo udevadm trigger --name-match=kvm

# The system image is kept between runs by the workflow's cache; sdkmanager skips what is there.
step "the emulator and its image"
yes | "$sdk/sdkmanager" --licenses >/dev/null 2>&1 || true
"$sdk/sdkmanager" --install emulator platform-tools "$image" >"$log/sdkmanager.log" 2>&1 ||
  { tail -20 "$log/sdkmanager.log"; exit 1; }
echo no | "$sdk/avdmanager" create avd --force -n bobine -k "$image" -d pixel_6 >"$log/avd.log" 2>&1 ||
  { tail -20 "$log/avd.log"; exit 1; }
# No window, no sound, a cold boot. The GPU is software (SwiftShader): mpv draws with it, and
# decodes in software, as the emulator has no hardware decoder for the app.
"$ANDROID_HOME/emulator/emulator" -avd bobine -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu swiftshader_indirect -camera-back none -camera-front none >"$out/emulator.log" 2>&1 &
emulator_pid=$!

# The films, invented: a dark picture with a white frame at its edges and a moving cyan square,
# never yellow nor magenta, the subtitles' colours, so the tests find a subtitle by its colour.
step "the films, while it boots"
command -v ffmpeg >/dev/null || tools/install-packages.sh -qq ffmpeg >/dev/null
mkdir -p "$media"
cat >"$log/plain.srt" <<'EOF'
1
00:00:00,000 --> 00:00:20,000
<font color="#FFFF00">Every subtitle stays whole, inside the screen,
in Fit and Fill, stretched, and zoomed in too.</font>
EOF
cat >"$log/styled.ass" <<'EOF'
[Script Info]
ScriptType: v4.00+
PlayResX: 640
PlayResY: 480
WrapStyle: 0
ScaledBorderAndShadow: yes

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Dialogue,Roboto,30,&H00FF00FF,&H000000FF,&H00000000,&H80000000,-1,-1,0,0,100,100,0,0,1,3,2,2,20,20,24,1
Style: Sign,Roboto,22,&H00FF00FF,&H000000FF,&H00FFFFFF,&H00000000,-1,0,0,0,100,100,0,0,1,2,0,7,10,10,10,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
Dialogue: 0,0:00:00.00,0:00:20.00,Dialogue,,0,0,0,,A styled line, bold and italic,\Nwith its outline and its shadow
Dialogue: 0,0:00:00.00,0:00:20.00,Sign,,0,0,0,,{\pos(40,40)}THE INVENTED CINEMA
EOF
film() { # <size> <x264|x265 args…> -- <subtitle inputs and their tags…> <output>; $seconds long, 20 by default
  local size=$1 length=${seconds:-20}
  shift
  ffmpeg -v error -y -f lavfi -i "color=c=0x1f3b5c:s=$size:r=24:d=$length" -f lavfi -i "color=c=0x40c0c0:s=80x80:r=24:d=$length" \
    -f lavfi -i "sine=frequency=440:duration=$length" "$@"
}
film 640x480 -i "$log/plain.srt" -i "$log/styled.ass" \
  -filter_complex "[0][1]overlay=x='mod(t*100,560)':y=200,drawbox=x=0:y=0:w=iw:h=ih:color=white:t=4[v]" \
  -map "[v]" -map 2:a -map 3 -map 4 -c:v libx264 -preset veryfast -pix_fmt yuv420p -c:a aac -c:s copy \
  -metadata:s:s:0 language=eng -metadata:s:s:0 title=Plain -metadata:s:s:1 language=fre -metadata:s:s:1 title=Styled \
  -disposition:s:0 default -disposition:s:1 0 "$media/film-4x3-h264.mkv"
# The 4:3 film, two minutes long with its subtitle all along: a test that leaves the app while it
# plays (the small window) does not depend on the runner being fast enough to beat its end.
sed 's/00:00:20,000/00:02:00,000/' "$log/plain.srt" >"$log/long.srt"
seconds=120 film 640x480 -i "$log/long.srt" \
  -filter_complex "[0][1]overlay=x='mod(t*100,560)':y=200,drawbox=x=0:y=0:w=iw:h=ih:color=white:t=4[v]" \
  -map "[v]" -map 2:a -map 3 -c:v libx264 -preset veryfast -pix_fmt yuv420p -c:a aac -c:s copy \
  -metadata:s:s:0 language=eng -metadata:s:s:0 title=Plain -disposition:s:0 default "$media/film-4x3-long-h264.mkv"
film 960x400 -i "$log/plain.srt" \
  -filter_complex "[0][1]overlay=x='mod(t*100,880)':y=160,drawbox=x=0:y=0:w=iw:h=ih:color=white:t=4[v]" \
  -map "[v]" -map 2:a -map 3 -c:v libx265 -preset ultrafast -x265-params log-level=error -pix_fmt yuv420p \
  -c:a aac -c:s copy -metadata:s:s:0 language=eng -metadata:s:s:0 title=Plain -disposition:s:0 default \
  "$media/film-cinema-hevc.mkv"
# The server's conversion of the 4:3 film, as Jellyfin sends one: an HLS playlist and its segments,
# no subtitle in the picture; and its SRT as a file beside it.
film 640x480 -filter_complex "[0][1]overlay=x='mod(t*100,560)':y=200,drawbox=x=0:y=0:w=iw:h=ih:color=white:t=4[v]" \
  -map "[v]" -map 2:a -c:v libx264 -preset veryfast -pix_fmt yuv420p -c:a aac \
  -f hls -hls_time 4 -hls_list_size 0 -hls_segment_filename "$media/converted-%d.ts" "$media/converted.m3u8"
cp "$log/plain.srt" "$media/plain.srt"
# An authority made for this run, and the certificate it signs for `localhost`: the fake server's
# https (TlsOnTheEmulatorTest). Its keys stay in this run's scratch folder and the test APK.
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=Bobine test authority" \
  -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign" \
  -keyout "$log/authority.key" -out "$media/test-authority.pem" 2>/dev/null
# An authority on Ed25519, which FFmpeg's mbedTLS cannot read, as a phone's store may hold one.
openssl req -x509 -newkey ed25519 -nodes -days 2 -subj "/CN=Bobine unreadable authority" \
  -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign" \
  -keyout "$log/unreadable.key" -out "$media/unreadable-authority.pem" 2>/dev/null
openssl req -newkey rsa:2048 -nodes -subj "/CN=localhost" -keyout "$log/localhost.key" -out "$log/localhost.csr" 2>/dev/null
printf 'subjectAltName=DNS:localhost\nbasicConstraints=CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n' \
  >"$log/localhost.ext"
openssl x509 -req -in "$log/localhost.csr" -CA "$media/test-authority.pem" -CAkey "$log/authority.key" \
  -CAserial "$log/authority.srl" -CAcreateserial -days 2 -extfile "$log/localhost.ext" -out "$log/localhost.pem" 2>/dev/null
# The ciphers Android's PKCS12 reads.
openssl pkcs12 -export -in "$log/localhost.pem" -inkey "$log/localhost.key" -passout pass:bobine \
  -keypbe PBE-SHA1-3DES -certpbe PBE-SHA1-3DES -macalg sha1 -out "$media/localhost.p12"
ls -l "$media"

step "Rust's Android targets and cargo-ndk"
"$android/rust.sh"

# Gradle's downloads are the one step that needs the network (Maven Central answered 429 once): a
# build that failed on one is tried again; a build that failed on the code is not.
step "the debug APK and its test APK"
for attempt in 1 2 3; do
  status=0
  "$android/gradle.sh" :app:assembleDebug :app:assembleDebugAndroidTest >"$log/gradle.log" 2>&1 || status=$?
  [ "$status" -eq 0 ] && break
  if [ "$attempt" -lt 3 ] && grep -qE 'Could not (resolve|GET|HEAD|download)|429|Connection reset|timed out' "$log/gradle.log"; then
    echo "attempt $attempt failed on a download, again in 20 s"
    sleep 20
    continue
  fi
  grep -E '^e: |error:|FAILED|What went wrong' -A4 "$log/gradle.log" | head -80
  exit "$status"
done

step "waiting for the emulator to boot"
kill -0 "$emulator_pid" 2>/dev/null || { echo "the emulator stopped"; tail -30 "$out/emulator.log"; exit 1; }
timeout 300 "$adb" wait-for-device || { echo "no emulator in 5 minutes"; tail -40 "$out/emulator.log"; exit 1; }
for _ in $(seq 1 180); do
  [ "$("$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break
  sleep 2
done
[ "$("$adb" shell getprop sys.boot_completed | tr -d '\r')" = 1 ] || { tail -30 "$out/emulator.log"; exit 1; }
# No animation to wait for, the screen on and unlocked.
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
  "$adb" shell settings put global "$scale" 0
done
"$adb" shell svc power stayon true
# The system's "Viewing full screen" hint, shown the first time an app hides the bars, dims the
# screen under it: told it was seen already.
"$adb" shell settings put secure immersive_mode_confirmations confirmed
# On a slow runner the system's own "System UI isn't responding" stayed over every test after it.
"$adb" shell settings put global hide_error_dialogs 1
"$adb" shell wm dismiss-keyguard || true

step "the instrumentation tests"
"$adb" install -r "$android/app/build/outputs/apk/debug/app-debug.apk" >/dev/null
"$adb" install -r "$android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk" >/dev/null
# TEMPORARY (#349): the small window's class looped, alone and after Marks, a big logcat for each,
# the screens and the dumps of each run kept apart; then stop.
"$adb" logcat -G 16M || true
mkdir -p "$out/repeat"
failures=0
mediaclass=org.bobine.app.MediaControlsOnTheEmulatorTest
for i in 1 2 3 4 5 6 7 8 9; do
  classes=$mediaclass
  [ "$i" -gt 6 ] && classes=org.bobine.app.MarksOnTheEmulatorTest,$mediaclass
  step "repeat $i: $classes"
  "$adb" logcat -c
  "$adb" shell rm -rf /sdcard/Android/data/org.bobine.app/files/screens || true
  timeout 600 "$adb" shell am instrument -w -r -e class "'$classes'" \
    org.bobine.app.test/androidx.test.runner.AndroidJUnitRunner >"$out/repeat/run-$i.txt" 2>&1 </dev/null || true
  "$adb" logcat -d >"$out/repeat/run-$i-logcat.txt" 2>&1 || true
  "$adb" pull /sdcard/Android/data/org.bobine.app/files/screens "$out/repeat/screens-$i" >/dev/null 2>&1 || true
  if grep -q '^OK (' "$out/repeat/run-$i.txt"; then
    echo "passed"
  else
    failures=$((failures + 1))
    grep -E 'AssertionError' "$out/repeat/run-$i.txt" | head -3 || true
  fi
done
echo "repeat: $failures failed of 9"
[ "$failures" = 0 ]
exit
"$adb" logcat -c
set +e
timeout 2700 "$adb" shell am instrument -w -r org.bobine.app.test/androidx.test.runner.AndroidJUnitRunner \
  >"$out/instrument.txt" 2>&1
status=$?
set -e
# A test that hangs: where every thread of the app was, Java and native, in the artefact.
if [ "$status" -eq 124 ]; then
  echo "::error::the tests did not finish in 45 minutes: the app's threads are in stacks.txt"
  "$adb" root >/dev/null 2>&1 && "$adb" wait-for-device
  pid=$("$adb" shell pidof org.bobine.app | tr -d '\r')
  { "$adb" shell debuggerd -j "$pid"; "$adb" shell debuggerd -b "$pid"; } >"$out/stacks.txt" 2>&1 || true
fi
"$adb" logcat -d >"$out/logcat.txt" 2>&1 || true
"$adb" pull /sdcard/Android/data/org.bobine.app/files/screens "$out/" >/dev/null 2>&1 ||
  echo "::warning::no screenshot to pull"
grep -E 'INSTRUMENTATION_STATUS: (test|stack)=|OK \(|FAILURES|Tests run|INSTRUMENTATION_CODE|shortMsg' \
  "$out/instrument.txt" | tail -80
ls "$out/screens" 2>/dev/null || true

# On a slow runner a test out of the whole suite fails now and then by chance: up to three failed
# tests run again, each alone, before they are called real. One that passes alone is a flake, said in
# a warning, never hidden; more of them, a crash or a suite cut short is a failure at once.
failed_tests() { # <instrument.txt>: `<class>#<test>`, one a line
  tr -d '\r' <"$1" | sed -nE 's/^[0-9]+\) ([A-Za-z0-9_]+)\(([A-Za-z0-9_.]+)\)$/\2#\1/p'
}
passed=0
if grep -q '^OK (' "$out/instrument.txt"; then
  passed=1
else
  mapfile -t failed < <(failed_tests "$out/instrument.txt")
  count=$(tr -d '\r' <"$out/instrument.txt" | sed -nE 's/^Tests run: [0-9]+,  Failures: ([0-9]+)$/\1/p')
  if [ "${#failed[@]}" -ge 1 ] && [ "${#failed[@]}" -le 3 ] && [ "${#failed[@]}" = "$count" ]; then
    passed=1
    for name in "${failed[@]}"; do
      step "again, alone: $name"
      # Quoted for the device's shell too.
      timeout 300 "$adb" shell am instrument -w -r -e class "'$name'" \
        org.bobine.app.test/androidx.test.runner.AndroidJUnitRunner >"$log/again.txt" 2>&1 </dev/null || true
      cat "$log/again.txt" >>"$out/again.txt"
      if grep -q '^OK (1 test)' "$log/again.txt"; then
        echo "::warning::failed once, passed alone: $name"
      else
        echo "::error::failed again, alone: $name"
        passed=0
      fi
    done
  fi
fi
step "done"
[ "$passed" = 1 ]

#!/bin/sh
# Builds lambdac.apk with the Android SDK tools (no Gradle, no downloads).
#   ./build.sh            build
#   ./build.sh install    build, install on the connected phone and open it
# The lexer, parser and code generators come from ../lambdac/src.
set -e
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
BT="$SDK/build-tools/36.0.0"
JAR="$SDK/platforms/android-36/android.jar"
CORE=../lambdac
[ -f "$JAR" ] || { echo "Android SDK platform 36 not found in $SDK" >&2; exit 1; }

rm -rf build
mkdir -p build/gen build/classes build/dex build/assets/examples
cp "$CORE"/examples/*.lmb "$CORE"/atleast.lmb "$CORE"/quantifier.lmb build/assets/examples/
# the cheat sheet is the last code block of the manual
awk '/^## 16\. Cheat sheet/{s=1} s&&/^```/{n++; next} s&&n==1' "$CORE/MANUAL.md" > build/assets/cheatsheet.txt
[ -s build/assets/cheatsheet.txt ] || { echo "cheat sheet not found in MANUAL.md" >&2; exit 1; }

"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/app.apk -I "$JAR" --manifest AndroidManifest.xml --java build/gen -A build/assets build/res.zip
javac --release 17 -Xlint:-options -cp "$JAR" -d build/classes \
    $(ls "$CORE"/src/lambdac/*.java | grep -v -e '/Main.java' -e '/Toolchain.java') \
    $(find src build/gen -name '*.java')
"$BT/d8" --release --min-api 26 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && jar uf0M ../app.apk classes.dex)
"$BT/zipalign" -f 4 build/app.apk build/aligned.apk

# standard Android debug key: fine for your own phone, not for the Play Store
KEY="$HOME/.android/debug.keystore"
[ -f "$KEY" ] || keytool -genkeypair -keystore "$KEY" -storepass android -keypass android -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
"$BT/apksigner" sign --ks "$KEY" --ks-pass pass:android --out lambdac.apk build/aligned.apk
rm -f lambdac.apk.idsig
echo "built $(pwd)/lambdac.apk"

if [ "$1" = install ]; then
    ADB="$SDK/platform-tools/adb"
    # An adb server started before USB access was granted keeps refusing the phone.
    # In that case use a temporary server on another port, and stop it afterwards.
    if ! "$ADB" get-state >/dev/null 2>&1; then
        export ANDROID_ADB_SERVER_PORT=5038
        trap '"$ADB" kill-server' EXIT
        "$ADB" start-server >/dev/null 2>&1
        n=0
        until "$ADB" get-state >/dev/null 2>&1; do
            n=$((n + 1))
            if [ $n -ge 10 ]; then
                echo "No usable phone. Plug it in, unlock it and allow USB debugging." >&2
                "$ADB" devices -l >&2
                exit 1
            fi
            sleep 1
        done
    fi
    "$ADB" install -r lambdac.apk
    "$ADB" shell am start -n lambdac.android/.MainActivity
fi

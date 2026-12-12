#!/usr/bin/env bash
# Builds build/app.apk with plain SDK tools (no Gradle).
#   ./build.sh           build
#   ./build.sh test      run every test/**/*Test.java (plain Java, main() with exit code)
#   ./build.sh install   build + adb install -r
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
BT="$SDK/build-tools/${BUILD_TOOLS_VERSION:-35.0.0}"
PLATFORM="$SDK/platforms/android-35/android.jar"

if [ "${1:-}" = "test" ]; then
    # Everything compiles against android.jar, the tests run without it: only plain-Java classes can be tested.
    rm -rf build/test && mkdir -p build/test/gen
    "$BT/aapt2" compile --dir res -o build/test/res.zip
    "$BT/aapt2" link -o build/test/r.apk -I "$PLATFORM" --min-sdk-version 34 --manifest AndroidManifest.xml --java build/test/gen build/test/res.zip
    javac --release 17 -Xlint:-options -encoding UTF-8 -classpath "$PLATFORM" -d build/test $(find src test build/test/gen -name '*.java')
    for t in $(cd test && find . -name '*Test.java' | sort); do
        t="${t#./}"; t="${t%.java}"
        java -cp build/test "${t//\//.}"
    done
    exit 0
fi

rm -rf build && mkdir -p build/gen build/classes build/dex
# WikDict en-ru, not in git
DICT=../dict/en-ru.sqlite3
[ -f "$DICT" ] || [ -f assets/dict.tsv ] || ../tools/get_dict.sh
if [ ! -f assets/dict.tsv ] || [ "$DICT" -nt assets/dict.tsv ] || [ ../tools/build_dict.py -nt assets/dict.tsv ]; then
    mkdir -p assets && python3 ../tools/build_dict.py "$DICT" assets/dict.tsv
fi
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk -I "$PLATFORM" --manifest AndroidManifest.xml --java build/gen -A assets \
    --min-sdk-version 34 --target-sdk-version 35 --version-code 6 --version-name 0.6 build/res.zip
javac --release 17 -Xlint:-options -encoding UTF-8 -classpath "$PLATFORM" -d build/classes \
    $(find src build/gen -name '*.java')
"$BT/d8" --debug --min-api 34 --lib "$PLATFORM" --output build/dex $(find build/classes -name '*.class')
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk
[ -f debug.keystore ] || keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
    -alias debug -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Audiobook Companion Debug" >/dev/null 2>&1
"$BT/apksigner" sign --ks debug.keystore --ks-pass pass:android --ks-key-alias debug --out build/app.apk build/aligned.apk
echo "APK: $(pwd)/build/app.apk"
[ "${1:-}" != "install" ] || "$SDK/platform-tools/adb" install -r build/app.apk

#!/usr/bin/env bash
# Builds build/app.apk with plain SDK tools (no Gradle).
#   ./build.sh           build
#   ./build.sh test      run every test/**/*Test.java (plain Java, main() with exit code)
#   ./build.sh api34     check app sources against the Android 14 APIs (minSdk); needs platforms;android-34
#   ./build.sh install   build + adb install -r
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
BT="$SDK/build-tools/${BUILD_TOOLS_VERSION:-35.0.0}"
PLATFORM="$SDK/platforms/android-35/android.jar"

if [ "${1:-}" = "api34" ]; then
    # Compiles against android-34 only, so a call to an API added after Android 14 fails to compile. The JDK's own classes are
    # replaced by Android 14's core stubs, but the host JDK still supplies what the stubs lack, so every java.* and javax.* class
    # (nested ones too) that the bytecode refers to must exist in android.jar.
    API34="$SDK/platforms/android-34"
    if [ ! -f "$API34/android.jar" ] || [ ! -f "$API34/core-for-system-modules.jar" ]; then
        echo "Android SDK Platform 34 is required: $API34 (sdkmanager \"platforms;android-34\")" >&2
        exit 1
    fi
    rm -rf build/api34 && mkdir -p build/api34/gen
    "$BT/aapt2" compile --dir res -o build/api34/res.zip
    "$BT/aapt2" link -o build/api34/r.apk -I "$API34/android.jar" --min-sdk-version 34 --manifest AndroidManifest.xml \
        --java build/api34/gen build/api34/res.zip
    javac -source 17 -target 17 -Xlint:-options -encoding UTF-8 -classpath "$API34/android.jar" \
        --limit-modules java.base --patch-module "java.base=$API34/core-for-system-modules.jar" -d build/api34 \
        $(find src build/api34/gen -name '*.java')
    jar tf "$API34/android.jar" | sed -n -E 's/^(javax?\/.*)\.class$/\1/p' | sort -u > build/api34/android-java.txt
    # Only class entries and type descriptors of the constant pool: string literals such as "assets/java/x" are not references.
    find build/api34/com -name '*.class' -print0 | xargs -0 javap -v 2>/dev/null > build/api34/javap.txt
    { grep -E '= Class ' build/api34/javap.txt | sed -n 's|.*// ||p' | grep -oE 'javax?/[A-Za-z0-9_/$]+' || true
      grep -E '= Utf8 +[][()A-Za-z0-9_/$;<>:.+*-]+$' build/api34/javap.txt | grep -oE 'Ljavax?/[A-Za-z0-9_/$]+' | cut -c2- || true
    } | sort -u \
        | grep -v -E '^java/lang/(Record|invoke/(LambdaMetafactory|StringConcatFactory|MethodHandles\$Lookup)|runtime/ObjectMethods)$' \
        > build/api34/used-java.txt
    MISSING=$(comm -23 build/api34/used-java.txt build/api34/android-java.txt)
    if [ -n "$MISSING" ]; then
        echo "Java classes missing on Android 14:" >&2
        echo "$MISSING" >&2
        exit 1
    fi
    echo "API 34: OK"
    exit 0
fi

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
if [ ! -f assets/dict.tsv ] || [ "$DICT" -nt assets/dict.tsv ] || [ ../tools/build_dict.py -nt assets/dict.tsv ]; then
    [ -f "$DICT" ] || ../tools/get_dict.sh
    mkdir -p assets && python3 ../tools/build_dict.py "$DICT" assets/dict.tsv
fi
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk -I "$PLATFORM" --manifest AndroidManifest.xml --java build/gen -A assets -A notices \
    --min-sdk-version 34 --target-sdk-version 35 --version-code 13 --version-name 0.13 build/res.zip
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

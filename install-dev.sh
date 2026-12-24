#!/bin/zsh
# Builds and installs the test copy "Ufuq Dev" (com.mj.osmdrive.dev) on the main profile.
# It sits beside the real Ufuq: all testing happens on this one, the real app is never touched.
# Optional: ./install-dev.sh 13   -> version 0.1.13-dev
set -e
cd "$(dirname "$0")"
ADB=${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}
RUN=${1:+-Prun=$1}
./gradlew assembleDebug -q -Pdev $RUN
# "-i com.android.vending": marks the app as installed by Play Store, so a real car head unit shows it.
$ADB install -r -d --user 0 -i com.android.vending app/build/outputs/apk/debug/app-debug.apk
$ADB shell pm grant --user 0 com.mj.osmdrive.dev android.permission.ACCESS_FINE_LOCATION || true
$ADB shell pm grant --user 0 com.mj.osmdrive.dev android.permission.ACCESS_COARSE_LOCATION || true
echo "Installed Ufuq Dev on main profile."

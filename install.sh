#!/bin/zsh
# Builds and installs Ufuq Maps on the main profile only (not Dual Messenger / work profile).
set -e
cd "$(dirname "$0")"
ADB=${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}
./gradlew assembleDebug -q
# "-i com.android.vending": marks the app as installed by Play Store, so a real car head unit shows it.
$ADB install -r -d --user 0 -i com.android.vending app/build/outputs/apk/debug/app-debug.apk
$ADB shell pm grant --user 0 com.mj.osmdrive android.permission.ACCESS_FINE_LOCATION || true
$ADB shell pm grant --user 0 com.mj.osmdrive android.permission.ACCESS_COARSE_LOCATION || true
echo "Installed on main profile."

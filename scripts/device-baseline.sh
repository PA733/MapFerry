#!/usr/bin/env bash
set -euo pipefail

# Print just the version information needed for a Maps compatibility report.
if [[ $# -gt 1 ]]; then
  echo "Usage: $0 [adb-serial]" >&2
  exit 2
fi
serial=${1:-${ANDROID_SERIAL:-}}
if [[ -z $serial ]]; then
  devices=$(adb devices)
  mapfile -t online < <(awk '$2 == "device" { print $1 }' <<< "$devices")
  if [[ ${#online[@]} -ne 1 ]]; then
    echo "需要一台已授权且在线的设备。多设备时请传入 adb serial。" >&2
    exit 1
  fi
  serial=${online[0]}
fi

device=(adb -s "$serial")
model=$("${device[@]}" shell getprop ro.product.model)
release=$("${device[@]}" shell getprop ro.build.version.release)
sdk=$("${device[@]}" shell getprop ro.build.version.sdk)
package_info=$("${device[@]}" shell dumpsys package com.google.android.apps.maps)
version=$(awk '/^[[:space:]]*versionName=/ { sub(/^[[:space:]]*/, ""); sub(/\r$/, ""); print; exit }' <<< "$package_info")
code=$(awk '/^[[:space:]]*versionCode=/ { print $1; exit }' <<< "$package_info")
if [[ -z $version || -z $code ]]; then
  echo "未能读取 Google Maps 版本，请确认设备已安装 com.google.android.apps.maps。" >&2
  exit 1
fi
printf 'Device: %s\nAndroid: %s (API %s)\nGoogle Maps: %s %s\n' "${model%$'\r'}" "${release%$'\r'}" "${sdk%$'\r'}" "$version" "$code"

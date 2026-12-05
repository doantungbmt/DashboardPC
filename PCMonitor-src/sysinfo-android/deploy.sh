#!/usr/bin/env bash
# Cai PCMonitor.apk len dien thoai qua adb MANG (192.168.42.x:5555), khong can tat USB tethering.
#   ./deploy.sh           cai ban PCMonitor.apk hien co
#   ./deploy.sh --build   build roi cai
#
# adb mang chi can bat MOT LAN, va phai bat lai sau moi lan DIEN THOAI khoi dong lai
# (PC khoi dong lai thi khong sao):
#   tat USB tethering tren dien thoai -> adb tcpip 5555 -> mo lai app (app tu bat lai tethering)
set -e
cd "$(dirname "$0")"
[ "${1:-}" = "--build" ] && ./build.sh

IF=$(ip -4 -o addr | awk '/192\.168\.42\./{print $2; exit}')
[ -n "$IF" ] || { echo "Chua co mang USB tethering toi dien thoai."; exit 1; }
PHONE=$(ip -4 neigh show dev "$IF" | awk '/lladdr/{print $1; exit}')
PHONE=${PHONE:-192.168.42.129}
DEV="$PHONE:5555"

if ! adb connect "$DEV" | grep -q "connected"; then
    echo "Khong ket noi duoc adb $DEV. Dien thoai vua khoi dong lai? Bat lai adb mang (xem dau file)."
    exit 1
fi
adb -s "$DEV" install -r PCMonitor.apk
adb -s "$DEV" shell am start -n vn.sysinfo.monitor/.MainActivity >/dev/null
echo "Da cai: $(adb -s "$DEV" shell dumpsys package vn.sysinfo.monitor | grep -m1 versionName | tr -d '\r ')"

#!/usr/bin/env bash
# Restore packages disabled by watch7-batch1.txt
# Usage: ./restore-watch7-batch1.sh <watch_ip:port> [adb_path]
set -u
DEV="${1:?usage: $0 <ip:port> [adb_path]}"
ADB="${2:-E:/Android/Sdk/platform-tools/adb.exe}"
DIR="$(cd "$(dirname "$0")" && pwd)"
while IFS= read -r pkg; do
  case "$pkg" in ''|\#*) continue ;; esac
  "$ADB" -s "$DEV" shell pm enable --user 0 "$pkg"
done < "$DIR/watch7-batch1.txt"

#!/bin/sh
# Host check in Linux / WSL. No Android device, USB node or libusb installation.
set -eu
cd "$(dirname "$0")/../../../.."
dir=$(mktemp -d .scratch/native.XXXXXX)
export TMPDIR="$PWD/$dir"
trap 'rm -rf "$dir"' EXIT
jdk=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")
usb=third_party/rtl/libusb
sed '/^#define USE_SYSTEM_LOGGING_FACILITY/d' "$usb/android/config.h" > "$dir/config.h"
cc -std=gnu11 -O1 -g -pthread -fsanitize=undefined -fno-sanitize-recover=all \
  -I"$dir" -Ithird_party/rtl -I"$jdk/include" -I"$jdk/include/linux" -I"$usb/libusb" -I"$usb/libusb/os" \
  "$usb"/libusb/*.c "$usb"/libusb/os/*.c third_party/rtl/fm.c \
  -Wl,--wrap=ioctl,--wrap=opendir,--wrap=nanosleep,--wrap=libusb_control_transfer,--wrap=libusb_bulk_transfer \
  app/src/test/jni/sdr6_test.c -o "$dir/test"
"$dir/test" > "$dir/trace"
# Complete vendor control sequence at 90.3 MHz, including retune and stop.
# Audit open 2..86 + 91..92, FM start 1..120, retune 93..94 + 98..120, stop 1..16.
# Then registers 1b/14/16/15 for the 206-step upstream sweep (SHA-256
# 449c4e53a9b2b1f0e011aab233dc6d71764b61918e252107f2bbcc9535530730).
echo "25fc00a152493cc0d2147cd7e56eee407a0481552019367cf2bd745d4549c858  $dir/trace" | sha256sum -c -

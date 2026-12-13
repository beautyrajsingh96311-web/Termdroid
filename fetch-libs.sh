#!/bin/bash
# Fetches extra Termux libraries that proot needs (runs before every Gradle build).
set -e
D="$(cd "$(dirname "$0")" && pwd)/app/src/main/jniLibs/arm64-v8a"; mkdir -p "$D"
[ -f "$D/libandroid-shmem.so" ] && exit 0
B=https://packages.termux.dev/apt/termux-main
W=$(mktemp -d); cd "$W"
curl -s $B/dists/stable/main/binary-aarch64/Packages > P
F=$(awk '$1=="Package:"{m=($2=="libandroid-shmem")} m&&$1=="Filename:"{print $2}' P | head -1)
curl -sL "$B/$F" -o s.deb; ar x s.deb; mkdir out; tar xf data.tar.* -C out
cp "$(find out -name 'libandroid-shmem.so' | head -1)" "$D/libandroid-shmem.so"
ls -l "$D"

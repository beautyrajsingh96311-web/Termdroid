#!/bin/bash
# Fetches Termux's unsquashfs and its libraries (for ISO import). Runs before every Gradle build.
set -e
ROOT="$(cd "$(dirname "$0")" && pwd)"
D="$ROOT/app/src/main/jniLibs/arm64-v8a"; A="$ROOT/app/src/main/assets"; mkdir -p "$D" "$A"
[ -f "$D/libunsquashfs.so" ] && [ -f "$A/sonames.txt" ] && exit 0
B=https://packages.termux.dev/apt/termux-main
W=$(mktemp -d); cd "$W"
curl -s $B/dists/stable/main/binary-aarch64/Packages > P
fname() { awk -v p="$1" '$1=="Package:"{m=($2==p)} m&&$1=="Filename:"{print $2}' P | head -1; }
depsof() { awk -v p="$1" '$1=="Package:"{m=($2==p)} m&&$1=="Depends:"{sub(/^Depends: /,""); print}' P | head -1 | tr ',' '\n' | sed 's/([^)]*)//g; s/|.*//; s/ //g' | grep -v '^$' || true; }
todo="squashfs-tools"; seen=" "; mkdir -p out
while [ -n "$todo" ]; do
  set -- $todo; p=$1; shift; todo="$*"
  case "$seen" in *" $p "*) continue;; esac
  seen="$seen$p "
  f=$(fname "$p"); [ -z "$f" ] && continue
  curl -sL "$B/$f" -o pkg.deb; ar x pkg.deb; tar xf data.tar.* -C out; rm -f data.tar.* control.tar.* debian-binary pkg.deb
  for d in $(depsof "$p"); do case "$d" in lib*|zlib) todo="$todo $d";; esac; done
done
cp "$(find out -path '*/bin/unsquashfs' -type f | head -1)" "$D/libunsquashfs.so"
: > "$A/sonames.txt"; i=0
while IFS= read -r f; do
  s=$(readelf -d "$f" 2>/dev/null | sed -n 's/.*SONAME.*\[\(.*\)\].*/\1/p' | head -1)
  [ -z "$s" ] && s=$(basename "$f")
  case "$s" in libc.so|libm.so|libdl.so|liblog.so|libandroid.so) continue;; esac
  i=$((i+1)); cp "$f" "$D/libsq$i.so"; echo "$s libsq$i.so" >> "$A/sonames.txt"
done < <(find out \( -name '*.so' -o -name '*.so.*' \) -type f)
cat "$A/sonames.txt"

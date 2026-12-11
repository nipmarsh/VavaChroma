#!/bin/sh
# Builds the release files in dist/:
#   chroma-toolbox-<version>.apk          the app (standard install, from a USB stick)
#   README-USB.txt                        its instructions, as copied onto the stick
#   chroma-root-kit-<version>.zip         the root install (advanced, from a computer)
#   SHA256SUMS
#   sh tools/make-release.sh
set -eu
cd "$(dirname "$0")/.."
V=$(sed -n 's/.*--version-name \([^ ]*\).*/\1/p' tools/build-apk.sh)
[ -n "$V" ] || { echo "no --version-name in tools/build-apk.sh"; exit 1; }
sh tools/build-apk.sh
rm -rf dist
mkdir -p "dist/chroma-root-kit-$V"
cp build/chroma-toolbox.apk "dist/chroma-toolbox-$V.apk"
cp docs/README-USB.txt dist/README-USB.txt
K="dist/chroma-root-kit-$V"
cp root/README-ROOT.txt root/chroma-root.py root/backup.sh root/install.sh root/patch-services.py root/chroma.rc root/chroma-hook.sh \
    app/assets/chroma-cec-standby.sh "$K/"
(cd dist && zip -q -r -X "chroma-root-kit-$V.zip" "chroma-root-kit-$V" && rm -rf "chroma-root-kit-$V")
(cd dist && shasum -a 256 ./*.apk ./*.zip README-USB.txt | sed 's| \./| |' > SHA256SUMS)
ls -l dist
cat dist/SHA256SUMS

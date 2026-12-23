#!/bin/bash
# Host JUnit tests of Prism's plain-Java rules (core/ + tests/), run in the build container with the
# tree's own JDK and JUnit 4.12 + hamcrest-core 1.3 from prebuilts. Nothing touches the projector.
# One-line progress bar sized to the terminal; exits non-zero when compiling or a test fails.
# usage: tools/aosp/test-core.sh
. "$(dirname "$0")/../config.sh"; cd "$CHROMA_REPO"
APP=tools/aosp/device/chroma/apps/Prism
D="docker run --rm -i --platform linux/amd64 -v $CHROMA_DOCKER_VOLUME:/aosp"
line() {
    local cols w f i b= t
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    f=$(($1 * w / 100))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  %s' "$b" "$1" "$2")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}
line 0 "Starting docker"
chroma_docker >/dev/null 2>&1
mkdir -p "$CHROMA_LOGS"; LOG=$CHROMA_LOGS/test-core.log
# colima shares only the home folder, so the sources go in through stdin.
COPYFILE_DISABLE=1 tar --no-xattrs -C "$APP" -cf - core tests 2>/dev/null | $D "$CHROMA_DOCKER_IMAGE" bash -c '
  set -o pipefail
  M2=/aosp/prebuilts/tools/common/m2/repository
  CP=$M2/junit/junit/4.12/junit-4.12.jar:$M2/org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar
  # Android 16 has no such prebuilts: the jars its own build made from external/junit and external/hamcrest
  I=/aosp/out/soong/.intermediates/external
  [ -f $M2/junit/junit/4.12/junit-4.12.jar ] || CP=$I/junit/junit/linux_glibc_common/javac/junit.jar:$I/hamcrest/hamcrest-core/hamcrest/linux_glibc_common/javac/hamcrest.jar
  J=$(ls -d /aosp/prebuilts/jdk/jdk*/linux-x86/bin 2>/dev/null | sort -V | tail -1)
  [ -x "$J/javac" ] || { echo "NO JDK under /aosp/prebuilts/jdk"; exit 2; }
  W=$(mktemp -d) && cd $W && tar -xf - && mkdir out
  echo "STEP compile ($J)"
  $J/javac -encoding UTF-8 -d out -cp $CP $(find core tests -name "*.java") || { echo "COMPILE FAILED"; exit 3; }
  T=$(cd tests && find . -name "*Test.java" | sed "s|^\./||; s|\.java$||; s|/|.|g")
  [ -n "$T" ] || { echo "NO TESTS FOUND under tests/"; exit 5; }
  echo "STEP test $T"
  $J/java -cp out:$CP org.junit.runner.JUnitCore $T || { echo "TESTS FAILED"; exit 4; }
  echo "TESTS PASSED"' > "$LOG" 2>&1 &
pid=$!; start=$(date +%s)
while kill -0 $pid 2>/dev/null; do
    e=$(($(date +%s) - start))
    if grep -q "^STEP test" "$LOG"; then line 70 "Running JUnit  ${e}s"
    elif grep -q "^STEP compile" "$LOG"; then line 35 "Compiling core/ and tests/  ${e}s"
    else line 10 "Starting the build container  ${e}s"; fi
    sleep 1
done
wait $pid; rc=$?
if [ $rc -ne 0 ] || ! grep -q "^TESTS PASSED" "$LOG" || ! grep -qE '^OK \([1-9][0-9]* tests?\)' "$LOG"; then
    line 100 "FAILED (exit $rc), log: $LOG"; echo
    grep -vE '^\s+at (org\.junit|sun\.|java\.)' "$LOG" | tail -40
    exit 1
fi
line 100 "$(grep -E '^OK \(' "$LOG")  log: $LOG"; echo
echo "CORE TESTS DONE"

# The system partition is 1,887,436,800 bytes (make-ota-release.py and the MBOOT rollback script are built for exactly
# that size): an image over it cannot be flashed. Sourced by build.sh; testable alone (tools/tests/test_android_mix.py).
CHROMA_SYSTEM_MAX=1887436800

# chroma_size_gate IMAGE: prints "BUILD FAILED: system.img is <n> bytes, over 1887436800" and returns 1 when too big.
chroma_size_gate() {
    local n
    [ -f "$1" ] && [ -r "$1" ] || { echo "BUILD FAILED: no readable system image at $1"; return 1; }
    n=$(wc -c < "$1" | tr -d ' ') || return 1
    if [ "$n" -gt "$CHROMA_SYSTEM_MAX" ]; then
        echo "BUILD FAILED: system.img is $n bytes, over $CHROMA_SYSTEM_MAX"
        return 1
    fi
}

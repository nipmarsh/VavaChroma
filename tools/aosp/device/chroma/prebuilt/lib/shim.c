/* Android 9 HIDL interface libs reference android::hardware::details::gBnConstructorMap,
   which Android 13's libhidlbase no longer exports. Layout (32-bit ARM):
   std::mutex (4 bytes) then an empty libc++ std::map (begin, end.left, size). */
struct cmap { int mutex; void *begin; void *left; unsigned size; };
__attribute__((visibility("default")))
struct cmap gBn __asm__("_ZN7android8hardware7details17gBnConstructorMapE") = { 0, &gBn.left, 0, 0 };
/* Built (the result, libchroma_hidlp9.so, is kept in the repository next to this file) with:
   zig cc -target arm-linux-musleabi -mcpu=cortex_a9 -shared -nostdlib -fPIC -O2 \
       -Wl,-soname,libchroma_hidlp9.so -Wl,--hash-style=both -o libchroma_hidlp9.so shim.c */

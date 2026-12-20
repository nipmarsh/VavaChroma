#!/usr/bin/env python3
"""LiveTV's source search screens drawn in Prism's look (user 2026-12-20, mockup A; org.chroma.compat.SourceLook).
LiveTV keeps its logic: when the screens show and hide, the input name it writes, the rotate animation it starts.
Two calls go in, nothing else changes:

1. com/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity, the one method that keeps the "Searching for source" view
   (iput-object vX, p0, ...->load:Landroid/widget/RelativeLayout;, in preInit()): right after it,
   SourceLook.searching(vX). vX still holds the view after the iput; the call writes no register.
2. com/mediatek/wwtv/tvcenter/nav/view/TwinkleView.init()V (the search timeout screen): right after it keeps
   windows_right (the last view it looks up), SourceLook.timeout(p0).

The compat dex (org.chroma.compat) must be added to LiveTV by the build for these calls to resolve.

usage: hook-source-search.py SMALI_DIR  prints 1 = searching screen, 2 = timeout screen, their sum (3), or 0 when
neither class is in that dex (hooked now or already). Exit 1 when a method is not in the expected shape (VAVA
changed it). Running it twice changes nothing.
"""
import os
import re
import sys

MAIN = 'com/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity.smali'
MAIN_CLS = 'Lcom/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity;'
TWINKLE = 'com/mediatek/wwtv/tvcenter/nav/view/TwinkleView.smali'
TWINKLE_CLS = 'Lcom/mediatek/wwtv/tvcenter/nav/view/TwinkleView;'
LOOK = 'Lorg/chroma/compat/SourceLook;'
MARK = '    # chroma: Prism look (hook-source-search.py)'
LOAD_PUT = re.compile(r'^\s*iput-object (v\d+), p0, %s->load:Landroid/widget/RelativeLayout;\s*$' % re.escape(MAIN_CLS))
RIGHT_PUT = re.compile(r'^\s*iput-object (v\d+), p0, %s->windows_right:Landroid/widget/RelativeLayout;\s*$'
                       % re.escape(TWINKLE_CLS))
INIT = '.method public init()V'


def fail(msg):
    sys.stderr.write('hook-source-search: %s\n' % msg)
    raise SystemExit(1)


def method_of(lines, i):
    """Index of the .method line that contains line i."""
    return next(k for k in range(i, -1, -1) if lines[k].startswith('.method '))


def hook_main(path):
    lines = open(path).read().split('\n')
    hits = [i for i, l in enumerate(lines) if LOAD_PUT.match(l)]
    if len(hits) != 1:
        fail('%s: "load" is kept %d times, expected 1' % (path, len(hits)))
    i = hits[0]
    reg = LOAD_PUT.match(lines[i]).group(1)
    m = method_of(lines, i)
    if ' static ' in lines[m]:
        fail('%s: "load" is kept in a static method' % path)
    if int(reg[1:]) > 15:
        fail('%s: "load" is in %s, not one of v0-v15' % (path, reg))
    call = '    invoke-static {%s}, %s->searching(Landroid/view/ViewGroup;)V' % (reg, LOOK)
    if lines[i + 1:i + 3] == ['', call]:
        return
    if any('%s->searching(' % LOOK in l for l in lines):
        fail('%s: SourceLook.searching is called somewhere else' % path)
    lines[i + 1:i + 1] = ['', call, MARK]
    open(path, 'w').write('\n'.join(lines))


def hook_twinkle(path):
    lines = open(path).read().split('\n')
    start = next((i for i, l in enumerate(lines) if l == INIT), None)
    if start is None:
        fail('%s: init()V not found' % path)
    end = next(i for i in range(start, len(lines)) if lines[i].startswith('.end method'))
    hits = [i for i in range(start, end) if RIGHT_PUT.match(lines[i])]
    if len(hits) != 1:
        fail('%s: init() keeps windows_right %d times, expected 1' % (path, len(hits)))
    if not any('->inflate(ILandroid/view/ViewGroup;)Landroid/view/View;' in l for l in lines[start:hits[0]]):
        fail('%s: init() no longer inflates its layout before windows_right' % path)
    i = hits[0]
    call = '    invoke-static {p0}, %s->timeout(Landroid/view/ViewGroup;)V' % LOOK
    if lines[i + 1:i + 3] == ['', call]:
        return
    if any('%s->timeout(' % LOOK in l for l in lines):
        fail('%s: SourceLook.timeout is called somewhere else' % path)
    lines[i + 1:i + 1] = ['', call, MARK]
    open(path, 'w').write('\n'.join(lines))


def main():
    d = sys.argv[1]
    mask = 0
    p = os.path.join(d, MAIN)
    if os.path.exists(p):
        hook_main(p)
        mask |= 1
    p = os.path.join(d, TWINKLE)
    if os.path.exists(p):
        hook_twinkle(p)
        mask |= 2
    print(mask)


if __name__ == '__main__':
    main()

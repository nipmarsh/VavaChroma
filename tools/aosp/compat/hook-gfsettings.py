#!/usr/bin/env python3
"""VAVA Settings, Personalization page: call org.chroma.compat.SettingsHook so the page gets an
"Interface" item (home screen choice). usage: hook-gfsettings.py SMALI_DIR  (prints 1 when hooked, 0
if absent)

CustomFragment.initData() fills menuInfoList (screensaver, key tone, Alexa): the item is added before
its return. onChildClick() gets a first check that opens the choice when the clicked item is ours.
"""
import os
import sys

F = 'com/smc/gf/setting/custom/CustomFragment.smali'
CLS = 'Lcom/smc/gf/setting/custom/CustomFragment;'
ADD = ('    invoke-virtual {p0}, %s->getActivity()Landroid/support/v4/app/FragmentActivity;\n'
       '    move-result-object v0\n'
       '    iget-object v1, p0, %s->menuInfoList:Ljava/util/List;\n'
       '    invoke-static {v0, v1, p0}, Lorg/chroma/compat/SettingsHook;->addInterfaceItem(Landroid/content/Context;Ljava/util/List;Ljava/lang/Object;)V\n'
       ) % (CLS, CLS)
CLICK = ('    invoke-virtual {p0}, %s->getActivity()Landroid/support/v4/app/FragmentActivity;\n'
         '    move-result-object v0\n'
         '    iget-object v1, p0, %s->menuInfoList:Ljava/util/List;\n'
         '    invoke-static {v0, v1, p2}, Lorg/chroma/compat/SettingsHook;->onClick(Landroid/content/Context;Ljava/util/List;I)Z\n'
         '    move-result v0\n'
         '    if-eqz v0, :chroma_not_interface\n'
         '    return-void\n'
         '    :chroma_not_interface\n') % (CLS, CLS)
SUPER = ('    invoke-super {p0, p1, p2}, Lcom/smc/gf/setting/base/RightBaseFragment;->onChildClick'
         '(Lcom/smc/gf/setting/widget/RightChildView;I)V\n')


def main():
    p = os.path.join(sys.argv[1], F)
    if not os.path.exists(p):
        print(0)
        return
    s = open(p).read()
    if 'SettingsHook' in s:
        print(1)
        return
    a = s.index('.method protected initData()V')
    b = s.index('.end method', a)
    body = s[a:b]
    if body.count('    return-void\n') < 1:
        raise SystemExit('CustomFragment.initData: unexpected shape')
    body = body.replace('    return-void\n', ADD + '    return-void\n')
    s = s[:a] + body + s[b:]
    if s.count(SUPER) != 1:
        raise SystemExit('CustomFragment.onChildClick: unexpected shape')
    s = s.replace(SUPER, SUPER + CLICK)
    open(p, 'w').write(s)
    print(1)


if __name__ == '__main__':
    main()

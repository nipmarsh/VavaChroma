#!/usr/bin/env python3
"""Point VAVA's Android 9 code at the chroma-compat layer (org.chroma.compat, compat/src).

usage: rewrite.py RULES SMALI_DIR...   (prints the number of rewritten classes per directory)

Rules file, one rule per line ('#' starts a comment):
  = OLD NEW        plain text replacement: types, static methods and static fields
                   (sget/sput/invoke-static keep working when only the owner changes)
  M OWNER;->name(ARGS)RET  COMPAT;->name
                   instance method of an Android class -> static compat method that takes the
                   object first: invoke-virtual {v1, v2}, LA;->m(I)Z
                                -> invoke-static {v1, v2}, LCompat;->m(LA;I)Z
  F OWNER;->name:TYPE  COMPAT;->name
                   instance field read -> static getter that takes the object:
                   iget vA, vB, LA;->f:T -> invoke-static {vB}, LCompat;->f(LA;)T + move-result vA
                   A write to such a field stops the rewrite: none of VAVA's apps does one.
  C OWNER;-><init>(ARGS)V  COMPAT;->name
                   constructor -> static factory: "new-instance vX, LA;" becomes "const vX, 0" and
                   invoke-direct {vX, args}, LA;-><init>(ARGS)V becomes
                   invoke-static {vX, args}, LCompat;->name(Ljava/lang/Object;ARGS)LA; + move-result-object vX
                   (the factory ignores its first parameter, the null left in vX)
A rule may end with "if=TEXT": it then applies only to classes that contain TEXT.
"""
import os
import re
import sys

INVOKE = re.compile(r'^(\s*)invoke-(virtual|interface|direct|super)(/range)? \{([^}]*)\}, (\S+)$')
FIELD = re.compile(r'^(\s*)([is])(get|put)(-\S+)? (\S+), (?:(\S+), )?(\S+)$')


def load(path):
    plain, methods, fields = [], {}, {}
    for line in open(path):
        line = line.split('#', 1)[0].strip()
        if not line:
            continue
        parts = line.split()
        cond = parts.pop()[3:] if parts[-1].startswith('if=') else None
        kind, old, new = parts
        if kind == 'C':
            owner, rest = old.split('->')
            args = rest[rest.index('(') + 1:rest.index(')')]
            methods[old] = ('%s(Ljava/lang/Object;%s)%s' % (new, args, owner), cond, 'C')
            continue
        if kind == '=':
            plain.append((old, new, cond))
        elif kind == 'M':
            owner, rest = old.split('->')
            args = rest[rest.index('(') + 1:rest.index(')')]
            ret = rest[rest.index(')') + 1:]
            methods[old] = ('%s(%s%s)%s' % (new, owner, args, ret), cond)
        elif kind == 'F':
            owner, rest = old.split('->')
            ftype = rest.split(':', 1)[1]
            fields[old] = ('%s(%s)%s' % (new, owner, ftype), ftype, cond)
        else:
            raise SystemExit('bad rule: ' + line)
    return plain, methods, fields


def move_result(ftype):
    if ftype in ('J', 'D'):
        return 'move-result-wide'
    if ftype.startswith('L') or ftype.startswith('['):
        return 'move-result-object'
    return 'move-result'


def regnum(r):
    return int(r[1:]) if r.startswith('v') else None


def rewrite_file(path, plain, methods, fields):
    src = open(path).read()
    ok = lambda cond: cond is None or cond in src
    ctors = {k: v[0] for k, v in methods.items() if len(v) > 2 and k in src and ok(v[1])}
    methods = {k: v[0] for k, v in methods.items() if len(v) == 2 and k in src and ok(v[1])}
    fields = {k: v[:2] for k, v in fields.items() if k in src and ok(v[2])}
    plain = [(o, n) for o, n, c in plain if o in src and ok(c)]
    if not methods and not fields and not plain and not ctors:
        return False
    out = []
    owners = {k.split('->')[0] for k in ctors}
    pending = {}   # register -> index in out of its new-instance line
    for line in src.split('\n'):
        m = re.match(r'^(\s*)new-instance (\S+), (\S+)$', line)
        if m and m.group(3) in owners:
            pending[m.group(2)] = len(out)
            out.append(line)
            continue
        m = INVOKE.match(line)
        if m and m.group(5) in ctors:
            ind, _, rng, regs, ref = m.groups()
            reg = regs.split(',')[0].split('..')[0].strip()
            if rng or reg not in pending:
                raise SystemExit('%s: constructor %s without its new-instance' % (path, ref))
            n = regnum(reg)
            const = 'const/4' if n is not None and n < 16 else 'const/16'
            out[pending.pop(reg)] = '%s%s %s, 0x0' % (ind, const, reg)
            out.append('%sinvoke-static {%s}, %s' % (ind, regs, ctors[ref]))
            out.append('%smove-result-object %s' % (ind, reg))
            continue
        m = INVOKE.match(line)
        if m and m.group(5) in methods:
            ind, _, rng, regs, ref = m.groups()
            out.append('%sinvoke-static%s {%s}, %s' % (ind, rng or '', regs, methods[ref]))
            continue
        m = FIELD.match(line)
        if m and m.group(7) in fields and m.group(2) == 'i':
            ind, _, op, _, dst, obj, ref = m.groups()
            if op == 'put':
                raise SystemExit('%s: write to %s, not supported' % (path, ref))
            call, ftype = fields[ref]
            n = regnum(obj)
            if obj.startswith('p') or (n is not None and n > 15):
                out.append('%sinvoke-static/range {%s .. %s}, %s' % (ind, obj, obj, call))
            else:
                out.append('%sinvoke-static {%s}, %s' % (ind, obj, call))
            out.append('%s%s %s' % (ind, move_result(ftype), dst))
            continue
        out.append(line)
    text = '\n'.join(out)
    for o, n in plain:
        text = text.replace(o, n)
    if text != src:
        open(path, 'w').write(text)
        return True
    return False


def main():
    plain, methods, fields = load(sys.argv[1])
    for d in sys.argv[2:]:
        n = 0
        for root, _, files in os.walk(d):
            for f in files:
                if f.endswith('.smali') and rewrite_file(os.path.join(root, f), plain, methods, fields):
                    n += 1
        print('%s %d' % (d, n))


if __name__ == '__main__':
    main()

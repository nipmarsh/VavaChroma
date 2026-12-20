#!/usr/bin/env python3
"""app/assets/chroma-backup.sh runs under Android's mksh, whose $(( )) is 32-bit signed. mksh is not installed
on the Mac (checked at run time; used if present), so this test does two things:
 1. STATIC: no $(( )) in the script may contain a byte-size source (blockdev --getsize64, stat -c %s, $s, $have,
    $want, a size from the layout); sizes pass through b2kb (awk), so $(( )) only sees KB or 4 KiB blocks.
 2. RUN: b2kb extracted from the script is run in bash (and mksh if found) with values above 2 GiB / 4 GiB /
    25 GB / 2 TB and compared with exact Python integer division; plus the KB sums and 4 KiB block counts.
python3 tools/tests/test_backup_arith.py"""
import os, re, shutil, subprocess, unittest

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SH = os.path.join(REPO, 'app/assets/chroma-backup.sh')
SRC = open(SH).read()
BIG = [0, 1023, 1024, 2**31 - 1, 2**31, 2**31 + 1023, 3 * 2**30, 2**32, 2**32 + 4096, 25 * 2**30 + 4096,
       27548 * 2**20, 2**41]


def helper():
    m = re.search(r"^b2kb\(\) \{.*\}", SRC, re.M)
    assert m, 'b2kb not found'
    return m.group(0)


def run(shell, code):
    return subprocess.run([shell, '-c', helper() + '\n' + code], capture_output=True, text=True, timeout=8).stdout


class T(unittest.TestCase):
    def test_static(self):
        bad = re.compile(r'getsize64|stat -c|\$\{?(s|have|want)\b|\bsize\b')
        seen = 0
        for i, line in enumerate(SRC.splitlines(), 1):
            if line.lstrip().startswith('#'):
                continue
            for m in re.finditer(r'\$\(\((.*?)\)\)', line):
                seen += 1
                expr = re.sub(r'\$\((b2kb|kb) [^)]*\)', 'KB', m.group(1))   # these return KB
                self.assertIsNone(bad.search(expr), 'line %d: byte size inside $(( )): %s' % (i, line))
        self.assertGreater(seen, 10)
        self.assertNotRegex(SRC, r'\[ [^\]]*-(gt|lt|ge|le|eq) [^\]]*stat -c')   # no 32-bit test on a byte count

    def shells(self):
        return ['bash'] + ([shutil.which('mksh')] if shutil.which('mksh') else [])

    def test_b2kb(self):
        for sh in self.shells():
            for v in BIG:
                self.assertEqual(run(sh, 'b2kb %d' % v), str(v // 1024), (sh, v))

    def test_blocks_and_sums(self):
        for sh in self.shells():
            for v in BIG:
                v -= v % 4096
                out = run(sh, 's=%d; c=$(( $(b2kb $s) / 4 )); echo $c' % v)
                self.assertEqual(out.strip(), str(v // 4096), (sh, v))
            sizes = [25 * 2**30, 3 * 2**30 + 4096, 2**31]
            out = run(sh, 'T=16; for s in %s; do T=$((T + $(b2kb $s))); done; echo $T' % ' '.join(map(str, sizes)))
            self.assertEqual(out.strip(), str(16 + sum(s // 1024 for s in sizes)))

    def test_no_new_writes(self):
        # the script may only write under $OUT/$STICK/status/tmp files; never to a partition device
        self.assertNotRegex(SRC, r'(of=|>\s*|tee( -a)? )\$\(?dev|of=\$d\b|of=/dev|>\s*/dev/block')


if __name__ == '__main__':
    unittest.main()

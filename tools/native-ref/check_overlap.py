import struct, glob, os, sys

P = 0x4000

def phdrs(p):
    d = open(p, 'rb').read()
    e_phoff, = struct.unpack_from("<Q", d, 0x20)
    es, n = struct.unpack_from("<HH", d, 0x36)
    out = []
    for i in range(n):
        b = e_phoff + i * es
        t, fl = struct.unpack_from("<II", d, b)
        off, va, pa, fsz, msz, al = struct.unpack_from("<QQQQQQ", d, b + 8)
        if t == 1:
            out.append((off, va, fsz, msz, al, fl))
    return out

for f in sorted(glob.glob(sys.argv[1] + "/*.so")):
    ld = phdrs(f)
    segs = []
    for off, va, fsz, msz, al, fl in ld:
        s = va - (va % P)
        e = (va + msz + P - 1) // P * P
        segs.append((s, e, va, off, msz, al, fl))
    overlap = []
    for i in range(len(segs)):
        for j in range(i + 1, len(segs)):
            if segs[i][0] < segs[j][1] and segs[j][0] < segs[i][1]:
                overlap.append((i, j))
    offal = all(s[3] % P == 0 for s in segs)
    vaal = all(s[2] % P == 0 for s in segs)
    print("%-30s off16k=%-5s vaddr16k=%-5s overlap16k=%s %s" % (
        os.path.basename(f), offal, vaal, overlap if overlap else "-",
        [hex(s[5]) for s in segs]))

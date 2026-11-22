#!/usr/bin/env python3
# 扫描一组 .so，检查 16KB 页对齐合规性（PT_LOAD 的 p_align 与 p_offset/p_vaddr 同余）
import glob, os, re, struct, subprocess, sys

READELF = r"D:/Apps/Android/Sdk/ndk/27.1.12297006/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-readelf.exe"
PAGE = 0x4000


def parse_phdrs(path):
    with open(path, "rb") as f:
        d = f.read()
    if d[:4] != b"\x7fELF":
        return None, []
    is64 = d[4] == 2
    if not is64:
        return ("ELF32", d[4]), []
    e_phoff, = struct.unpack_from("<Q", d, 0x20)
    e_phentsize, e_phnum = struct.unpack_from("<HH", d, 0x36)
    loads = []
    for i in range(e_phnum):
        base = e_phoff + i * e_phentsize
        p_type, p_flags = struct.unpack_from("<II", d, base)
        p_offset, p_vaddr, p_paddr, p_filesz, p_memsz, p_align = struct.unpack_from("<QQQQQQ", d, base + 8)
        if p_type == 1:  # PT_LOAD
            loads.append((p_offset, p_vaddr, p_filesz, p_memsz, p_align, p_flags))
    return ("ELF64", len(loads)), loads


def check(path):
    info, loads = parse_phdrs(path)
    results = []
    for (off, vaddr, fsz, msz, align, flags) in loads:
        r = "R" if flags & 4 else "-"
        r += "W" if flags & 2 else "-"
        r += "X" if flags & 1 else "-"
        ok_align = align >= PAGE
        # 同余：p_vaddr ≡ p_offset (mod align)。取 max(align, PAGE) 检查更严
        mod = max(align, PAGE)
        congruent = (vaddr - off) % mod == 0
        results.append(dict(off=off, vaddr=vaddr, fsz=fsz, msz=msz, align=align,
                            rwx=r, ok_align=ok_align, congruent=congruent))
    return info, results


def notes(path):
    try:
        out = subprocess.run([READELF, "-n", path], capture_output=True, text=True, timeout=60).stdout
    except Exception as e:
        return "ERR " + str(e)
    props = []
    for line in out.splitlines():
        if "aarch64 feature:" in line or "BTI" in line or "PAC" in line:
            props.append(line.strip())
    return " | ".join(props) if props else "(no gnu property notes)"


def main(dirs):
    files = []
    for d in dirs:
        files += sorted(glob.glob(os.path.join(d, "*.so")))
    print(f"{'file':34s} {'LOAD Align':22s} {'>=0x4000':9s} {'congruent':9s} note")
    print("-" * 120)
    bad = []
    for f in files:
        info, res = check(f)
        if not res:
            print(f"{os.path.basename(f):34s} {'<no PT_LOAD / not ELF64>':22s}")
            bad.append((f, "not elf"))
            continue
        aligns = [hex(r["align"]) for r in res]
        ok = all(r["ok_align"] for r in res)
        cong = all(r["congruent"] for r in res)
        n = notes(f)
        print(f"{os.path.basename(f):34s} {','.join(aligns):22s} {str(ok):9s} {str(cong):9s} {n}")
        if not ok or not cong:
            bad.append((f, "align/congruence"))
        for i, r in enumerate(res):
            if not r["congruent"]:
                print(f"    !! LOAD{i}: off={hex(r['off'])} vaddr={hex(r['vaddr'])} align={hex(r['align'])} diff_mod={hex((r['vaddr']-r['off']) % max(r['align'],PAGE))}")
    print("\nBAD:", len(bad), "/", len(files))
    for f, why in bad:
        print("  ", os.path.basename(f), why)


if __name__ == "__main__":
    main(sys.argv[1:] or ["."])

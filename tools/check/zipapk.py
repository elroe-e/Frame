"""Adds dex files and native libraries to an APK, with libraries compressed, because Android unpacks them on installing."""
import os, sys, zipfile
base, dex, lib, out = sys.argv[1:]
with zipfile.ZipFile(base) as src, zipfile.ZipFile(out, 'w') as z:
    def add(name, data, stored, align=4):
        i = zipfile.ZipInfo(name, (2008, 1, 1, 0, 0, 0))
        i.compress_type = zipfile.ZIP_STORED if stored else zipfile.ZIP_DEFLATED
        if stored:
            at = z.fp.tell() + 30 + len(name)
            pad = -at % align
            if 0 < pad < 4: pad += align
            i.extra = (b'\x35\xd9' + (pad - 4).to_bytes(2, 'little') + bytes(pad - 4)) if pad else b''
        z.writestr(i, data)
    for n in src.namelist(): add(n, src.read(n), src.getinfo(n).compress_type == zipfile.ZIP_STORED)
    for f in sorted(os.listdir(dex)):
        if f.endswith('.dex'): add(f, open(os.path.join(dex, f), 'rb').read(), False)
    for abi in os.listdir(lib):
        for f in sorted(os.listdir(os.path.join(lib, abi))): add(f'lib/{abi}/{f}', open(os.path.join(lib, abi, f), 'rb').read(), False)

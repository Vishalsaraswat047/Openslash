#!/usr/bin/env python3
"""Normalize APK zip entry names to forward slashes.

Windows aapt2 stores asset entries with backslash separators
(assets/slash-assistant\\index.html), which Android's AssetManager cannot
reliably resolve (intermittent ERR_FILE_NOT_FOUND in WebView). Rewrite the
zip with '/' names, preserving each entry's compression; resources.arsc is
always STORED (required for mmap + R+ install checks; zipalign afterwards
pads it to a 4-byte boundary).

Usage: normalize-apk.py <in.apk> <out.apk>
"""
import sys
import zipfile


def main() -> int:
    if len(sys.argv) != 3:
        print("usage: normalize-apk.py <in.apk> <out.apk>", file=sys.stderr)
        return 2
    src_path, dst_path = sys.argv[1], sys.argv[2]
    with zipfile.ZipFile(src_path, "r") as zin, zipfile.ZipFile(dst_path, "w") as zout:
        for info in zin.infolist():
            name = info.filename.replace("\\", "/")
            data = zin.read(info.filename)
            zi = zipfile.ZipInfo(name, date_time=info.date_time)
            zi.external_attr = info.external_attr
            zi.comment = info.comment
            if name.endswith(".arsc") or name.endswith(".so"):
                zi.compress_type = zipfile.ZIP_STORED
            else:
                zi.compress_type = zipfile.ZIP_DEFLATED
            zout.writestr(zi, data)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

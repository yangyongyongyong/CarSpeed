#!/usr/bin/env python3
"""
Generate a deterministic byte-for-byte APK incremental patch (CSPATCH1) by
anchoring on unchanged ZIP entries between old_apk and new_apk.

Format inside gzip stream:
  magic:      b"CSPATCH1" (8 bytes)
  old_size:   uint64 big-endian
  new_size:   uint64 big-endian
  old_sha256: 32 bytes raw
  new_sha256: 32 bytes raw
  ops:
    0x01 + uint64(old_offset) + uint32(length)   # COPY from old_apk
    0x02 + uint32(length) + bytes[length]        # INSERT raw bytes
    0x00                                         # EOF
"""

import gzip
import hashlib
import struct
import sys
import zipfile
from pathlib import Path

MAGIC = b"CSPATCH1"
OP_EOF = 0
OP_COPY = 1
OP_INSERT = 2
MAX_CHUNK_LEN = 0x7FFF_FFFF


def zip_entry_spans(path: Path, data: bytes) -> list[tuple[str, int, int, int, int, int]]:
    """Return (filename, crc, compress_size, compress_type, header_offset, data_offset) for each entry."""
    entries = []
    with zipfile.ZipFile(path, "r") as zf:
        for info in zf.infolist():
            hoff = info.header_offset
            if hoff < 0 or hoff + 30 > len(data):
                continue
            if data[hoff : hoff + 4] != b"PK\x03\x04":
                continue
            fname_len, extra_len = struct.unpack_from("<HH", data, hoff + 26)
            data_off = hoff + 30 + fname_len + extra_len
            if data_off + info.compress_size > len(data):
                continue
            entries.append((info.filename, info.CRC, info.compress_size, info.compress_type, hoff, data_off))
    return entries


def build_patch(old_path: Path, new_path: Path, out_path: Path) -> tuple[int, int]:
    old_data = old_path.read_bytes()
    new_data = new_path.read_bytes()
    old_sha = hashlib.sha256(old_data).digest()
    new_sha = hashlib.sha256(new_data).digest()

    old_entries = zip_entry_spans(old_path, old_data)
    new_entries = zip_entry_spans(new_path, new_data)

    # Index old entries by (filename, crc, compress_size, compress_type) and fallback by (crc, compress_size, compress_type)
    by_name = {}
    by_sig = {}
    for fname, crc, csize, ctype, hoff, doff in old_entries:
        if csize <= 0:
            continue
        by_name.setdefault((fname, crc, csize, ctype), []).append((hoff, doff))
        by_sig.setdefault((crc, csize, ctype), []).append((hoff, doff))

    matches: list[tuple[int, int, int]] = []  # (new_off, old_off, length)
    for fname, crc, csize, ctype, n_hoff, n_doff in new_entries:
        if csize < 64:
            continue
        candidates = by_name.get((fname, crc, csize, ctype)) or by_sig.get((crc, csize, ctype))
        if not candidates:
            continue
        n_payload = new_data[n_doff : n_doff + csize]
        matched = None
        for o_hoff, o_doff in candidates:
            if old_data[o_doff : o_doff + csize] == n_payload:
                matched = (o_hoff, o_doff)
                break
        if matched is None:
            continue
        o_hoff, o_doff = matched
        n_start = n_doff
        o_start = o_doff
        length = csize
        # Also include local file header if identical
        n_hlen = n_doff - n_hoff
        o_hlen = o_doff - o_hoff
        if n_hlen == o_hlen and old_data[o_hoff:o_doff] == new_data[n_hoff:n_doff]:
            n_start = n_hoff
            o_start = o_hoff
            length += n_hlen
        matches.append((n_start, o_start, length))

    # Sort and resolve any overlaps
    matches.sort(key=lambda m: (m[0], -m[2]))
    clean_matches: list[tuple[int, int, int]] = []
    cursor = 0
    for n_start, o_start, length in matches:
        if n_start < cursor:
            delta = cursor - n_start
            if delta >= length:
                continue
            n_start += delta
            o_start += delta
            length -= delta
        # Merge contiguous COPY blocks if adjacent in both old and new
        if clean_matches:
            pn, po, plen = clean_matches[-1]
            if pn + plen == n_start and po + plen == o_start and plen + length <= MAX_CHUNK_LEN:
                clean_matches[-1] = (pn, po, plen + length)
                cursor = n_start + length
                continue
        clean_matches.append((n_start, o_start, length))
        cursor = n_start + length

    out_path.parent.mkdir(parents=True, exist_ok=True)
    with open(out_path, "wb") as raw_out, gzip.GzipFile(fileobj=raw_out, mode="wb", compresslevel=9, mtime=0) as gz:
        gz.write(MAGIC)
        gz.write(struct.pack(">QQ", len(old_data), len(new_data)))
        gz.write(old_sha)
        gz.write(new_sha)
        pos = 0
        for n_start, o_start, length in clean_matches:
            if n_start > pos:
                write_insert(gz, new_data[pos:n_start])
            write_copy(gz, o_start, length)
            pos = n_start + length
        if pos < len(new_data):
            write_insert(gz, new_data[pos:])
        gz.write(bytes([OP_EOF]))

    copied = sum(m[2] for m in clean_matches)
    return copied, out_path.stat().st_size


def write_copy(gz, old_off: int, length: int) -> None:
    while length > 0:
        chunk = min(length, MAX_CHUNK_LEN)
        gz.write(struct.pack(">BQI", OP_COPY, old_off, chunk))
        old_off += chunk
        length -= chunk


def write_insert(gz, payload: bytes) -> None:
    view = memoryview(payload)
    offset = 0
    total = len(view)
    while offset < total:
        chunk = min(total - offset, 1_048_576)
        gz.write(struct.pack(">BI", OP_INSERT, chunk))
        gz.write(view[offset : offset + chunk])
        offset += chunk


def main() -> int:
    if len(sys.argv) != 4:
        print(f"Usage: {sys.argv[0]} <old.apk> <new.apk> <out.cpatch>", file=sys.stderr)
        return 2
    old_path = Path(sys.argv[1])
    new_path = Path(sys.argv[2])
    out_path = Path(sys.argv[3])
    copied, patch_size = build_patch(old_path, new_path, out_path)
    new_size = new_path.stat().st_size
    print(f"copied={copied} ({copied*100.0/new_size:.1f}%) patch_bytes={patch_size} ({patch_size/1024/1024:.2f} MB)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

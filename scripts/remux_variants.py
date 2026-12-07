"""
Generates MP4 remux variants of a source clip to find out which container
features the target device's parser rejects.

The X clip carries edts + ctts + stco. We produce several variants, each dropping
one feature, so a device test can tell us exactly which box breaks parsing.

Usage: python scripts/remux_variants.py <input.mp4> <outdir>
"""
import struct
import sys
import os


def u32(v):
    return struct.pack(">I", v & 0xFFFFFFFF)


def u16(v):
    return struct.pack(">H", v & 0xFFFF)


def u8(v):
    return struct.pack(">B", v & 0xFF)


def box(kind, payload):
    return u32(8 + len(payload)) + kind + payload


def full_box(kind, version, flags, payload):
    return box(kind, u8(version) + (u32(flags)[1:]) + payload)


def find_boxes(data, start, end):
    out = []
    p = start
    while p + 8 <= end:
        size = struct.unpack(">I", data[p:p + 4])[0]
        kind = data[p + 4:p + 8]
        hdr = 8
        if size == 1:
            size = struct.unpack(">Q", data[p + 8:p + 16])[0]
            hdr = 16
        elif size == 0:
            size = end - p
        if size < hdr or p + size > end + 1:
            break
        out.append((kind.decode("latin1"), p, hdr, size))
        p += size
    return out


class Clip:
    """Everything needed to rebuild a single-video-track MP4."""

    def __init__(self, path):
        self.data = open(path, "rb").read()
        self.boxes = find_boxes(self.data, 0, len(self.data))
        self._parse()

    def _parse(self):
        top = {k: (p, h, s) for k, p, h, s in self.boxes}
        moov_p, moov_h, moov_s = top["moov"]
        self.moov_children = find_boxes(self.data, moov_p + moov_h, moov_p + moov_s)

        trak = [b for b in self.moov_children if b[0] == "trak"][0]
        self.trak_children = find_boxes(self.data, trak[1] + trak[2], trak[1] + trak[3])

        mdia = [b for b in self.trak_children if b[0] == "mdia"][0]
        self.mdia_children = find_boxes(self.data, mdia[1] + mdia[2], mdia[1] + mdia[3])

        minf = [b for b in self.mdia_children if b[0] == "minf"][0]
        self.minf_children = find_boxes(self.data, minf[1] + minf[2], minf[1] + minf[3])

        stbl = [b for b in self.minf_children if b[0] == "stbl"][0]
        self.stbl_children = find_boxes(self.data, stbl[1] + stbl[2], stbl[1] + stbl[3])

        # Raw payloads we may keep verbatim.
        # NOTE: keys hold the box *payload* (header stripped). Anything that gets
        # re-emitted into a rebuilt container must be re-wrapped with box().
        self.raw = {}
        for kind, p, h, s in self.stbl_children + self.minf_children + self.mdia_children:
            self.raw.setdefault(kind, self.data[p + h:p + s])

        # Sample table.
        stsz = self.get_stbl("stsz")
        fixed = struct.unpack(">I", stsz[4:8])[0]
        count = struct.unpack(">I", stsz[8:12])[0]
        if fixed:
            self.sizes = [fixed] * count
        else:
            self.sizes = list(struct.unpack(">%dI" % count, stsz[12:12 + 4 * count]))

        stco = self.get_stbl("stco")
        n = struct.unpack(">I", stco[4:8])[0]
        self.chunk_offsets = list(struct.unpack(">%dI" % n, stco[8:8 + 4 * n]))

        stsc = self.get_stbl("stsc")
        m = struct.unpack(">I", stsc[4:8])[0]
        self.stsc = [struct.unpack(">III", stsc[8 + 12 * i:20 + 12 * i]) for i in range(m)]

        stts = self.get_stbl("stts")
        e = struct.unpack(">I", stts[4:8])[0]
        self.stts = [struct.unpack(">II", stts[8 + 8 * i:16 + 8 * i]) for i in range(e)]

        # mdhd timescale
        mdhd = self.raw["mdhd"]
        ver = mdhd[0]
        self.timescale = struct.unpack(">I", mdhd[20:24] if ver == 1 else mdhd[12:16])[0]

        # Resolve every sample's file offset.
        self.offsets = self._expand_offsets()

    def get_stbl(self, kind):
        for k, p, h, s in self.stbl_children:
            if k == kind:
                return self.data[p + h:p + s]
        return None

    def _spc(self, chunk_index):
        per = self.stsc[0][1]
        for first, cnt, _ in self.stsc:
            if chunk_index + 1 >= first:
                per = cnt
            else:
                break
        return per

    def _expand_offsets(self):
        offsets = []
        si = 0
        for ci, co in enumerate(self.chunk_offsets):
            off = co
            for _ in range(self._spc(ci)):
                if si >= len(self.sizes):
                    break
                offsets.append(off)
                off += self.sizes[si]
                si += 1
            if si >= len(self.sizes):
                break
        return offsets

    def sample_bytes(self, i):
        o = self.offsets[i]
        return self.data[o:o + self.sizes[i]]


def build(clip, drop_edts=False, drop_ctts=False, single_chunk=True, fixed_delta=None):
    """Rebuilds the MP4, optionally dropping container features."""
    samples = [clip.sample_bytes(i) for i in range(len(clip.sizes))]

    # ---- stsd (unchanged: avc1 + avcC), re-wrapped as a proper box ----
    stsd = box(b"stsd", clip.raw["stsd"])

    # ---- stts ----
    if fixed_delta is not None:
        stts_payload = u32(1) + u32(len(samples)) + u32(fixed_delta)
    else:
        entries = clip.stts
        body = u32(len(entries))
        for c, d in entries:
            body += u32(c) + u32(d)
        stts_payload = body

    stts = box(b"stts", u32(0) + stts_payload)

    # ---- ctts ----
    ctts = b""
    if not drop_ctts and "ctts" in clip.raw:
        ctts = box(b"ctts", clip.raw["ctts"])
    # ---- stsc / stsz / stco (single contiguous chunk) ----
    if single_chunk:
        stsc = box(b"stsc", u32(0) + u32(1) + u32(1) + u32(len(samples)) + u32(1))
        stsz = box(b"stsz", u32(0) + u32(0) + u32(len(samples)) + b"".join(u32(s) for s in clip.sizes))
        # Offset filled in by caller; placeholder for now.
        stco = None
    else:
        stsc = box(b"stsc", u32(0) + u32(len(clip.stsc)) +
                   b"".join(u32(a) + u32(b) + u32(c) for a, b, c in clip.stsc))
        stsz = box(b"stsz", u32(0) + u32(0) + u32(len(samples)) + b"".join(u32(s) for s in clip.sizes))
        stco = box(b"stco", u32(0) + u32(len(clip.chunk_offsets)) +
                   b"".join(u32(o) for o in clip.chunk_offsets))

    stss = box(b"stss", clip.raw["stss"]) if "stss" in clip.raw else b""

    def assemble(mdat_offset):
        stco_final = stco if stco else box(
            b"stco", u32(0) + u32(1) + u32(mdat_offset)
        )
        stbl = box(b"stbl", stsd + stts + ctts + stss + stsc + stsz + stco_final)
        minf = box(b"minf", box(b"vmhd", u32(1) + b"\x00" * 8) +
                   box(b"dinf", box(b"dref", u32(0) + u32(1) + box(b"url ", u32(1)))) +
                   stbl)
        mdhd = box(b"mdhd", u32(0) + u32(0) + u32(0) + u32(clip.timescale) +
                   u32(sum(c * d for c, d in clip.stts)) + u32(0))
        mdia = box(b"mdia", mdhd + box(b"hdlr", clip.raw["hdlr"]) + minf)
        trak_children = []
        for k, p, h, s in clip.trak_children:
            if k == "edts" and drop_edts:
                continue
            if k == "mdia":
                trak_children.append(mdia)
            elif k == "edts" and drop_edts:
                continue
            else:
                trak_children.append(clip.data[p:p + s])
        if drop_edts:
            trak_children = [b for b in trak_children if not (b[4:8] == b"edts")]
        trak = box(b"trak", b"".join(trak_children))

        mvhd = box(b"mvhd", u32(0) + u32(0) + u32(0) + u32(1000) +
                   u32(sum(c * d for c, d in clip.stts) * 1000 // max(1, clip.timescale)) + u32(0x00010000) +
                   u16(0x0100) + b"\x00" * 10 +
                   u32(0x00010000) + u32(0) + u32(0) +
                   u32(0) + u32(0x00010000) + u32(0) +
                   u32(0) + u32(0) + u32(0x40000000) +
                   b"\x00" * 24 + u32(2))
        moov = box(b"moov", mvhd + trak)

        ftyp = box(b"ftyp", b"isom" + u32(0x200) + b"isomiso2avc1mp41")
        return ftyp, moov

    # Two-pass: moov size is independent of the offset value, so build once to
    # learn the size, then rebuild with the real mdat offset.
    ftyp, moov = assemble(0)
    mdat_offset = len(ftyp) + len(moov) + 8
    ftyp, moov = assemble(mdat_offset)
    mdat_payload = b"".join(samples)
    mdat = u32(8 + len(mdat_payload)) + b"mdat" + mdat_payload
    return ftyp + moov + mdat


def main():
    src = sys.argv[1] if len(sys.argv) > 1 else "screenshots/src.mp4"
    outdir = sys.argv[2] if len(sys.argv) > 2 else "build/remux"
    os.makedirs(outdir, exist_ok=True)
    clip = Clip(src)

    variants = {
        "v1_asis": dict(),
        "v2_no_edts": dict(drop_edts=True),
        "v3_no_ctts": dict(drop_ctts=True),
        "v4_no_edts_no_ctts": dict(drop_edts=True, drop_ctts=True),
        "v5_rebuilt_all": dict(drop_edts=True, drop_ctts=True, fixed_delta=1),
    }
    for name, kw in variants.items():
        data = build(clip, **kw)
        path = os.path.join(outdir, name + ".mp4")
        open(path, "wb").write(data)
        print(f"{name}: {len(data)} bytes -> {path}")

    print(f"\nsource: {len(clip.sizes)} samples, timescale={clip.timescale}, "
          f"stts_entries={len(clip.stts)}, has_ctts={'ctts' in clip.raw}")


if __name__ == "__main__":
    main()

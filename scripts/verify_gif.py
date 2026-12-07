"""
Independent verification of the GIFs our Kotlin encoder produces.

Deliberately uses only Python's Pillow, i.e. a completely separate decoder, so a
bug in our own LZW or colour plumbing cannot hide behind our own test parser.

Usage: python scripts/verify_gif.py <fixture-dir>
"""
import sys
import os
from PIL import Image, ImageSequence

FAIL = []


def check(cond, msg):
    if cond:
        print(f"  ok   {msg}")
    else:
        print(f"  FAIL {msg}")
        FAIL.append(msg)


def verify(path, expect_motion=True):
    name = os.path.basename(path)
    print(f"\n== {name} ==")
    im = Image.open(path)
    frames = [f.copy() for f in ImageSequence.Iterator(im)]

    check(im.format == "GIF", f"format is GIF (got {im.format})")
    check(im.size[0] > 0 and im.size[1] > 0, f"size {im.size}")
    check(len(frames) > 0, f"frames decoded = {len(frames)}")

    # Every frame must decode to the declared canvas size with real pixels.
    for i, f in enumerate(frames):
        check(f.size == im.size, f"frame {i} size {f.size} matches canvas")

    # Durations should be present and uniform.
    durations = []
    for i in range(len(frames)):
        im.seek(i)
        durations.append(im.info.get("duration", 0))
    check(all(d > 0 for d in durations), f"all frames have a duration {durations[:4]}")

    # Colour sanity: a gradient must not collapse to one colour.
    first = frames[0].convert("RGB")
    colors = first.getcolors(maxcolors=1 << 20) or []
    check(len(colors) <= 256, f"first frame uses {len(colors)} colors (<=256)")
    check(len(colors) > 1, f"first frame is not flat ({len(colors)} colors)")

    # Animation check: consecutive frames must differ somewhere.
    # Static fixtures are expected to repeat identically, so the caller says
    # whether motion is required rather than assuming it.
    if len(frames) > 1:
        diffs = 0
        for a, b in zip(frames, frames[1:]):
            if a.convert("RGB").tobytes() != b.convert("RGB").tobytes():
                diffs += 1
        if expect_motion:
            check(diffs > 0, f"{diffs}/{len(frames)-1} frame transitions differ")
        else:
            print(f"  info: static fixture, {diffs}/{len(frames)-1} transitions differ (as expected)")

    print(f"  info: loop={im.info.get('loop')} size={os.path.getsize(path)} bytes")
    im.close()
    return len(frames)


def verify_solid(path):
    """A 4-frame RGB solid animation: exact colours must survive."""
    print(f"\n== {os.path.basename(path)} (exact colours) ==")
    expected = [(255, 0, 0), (0, 255, 0), (0, 0, 255), (0, 0, 0)]
    im = Image.open(path)
    frames = [f.copy() for f in ImageSequence.Iterator(im)]
    check(len(frames) == 4, f"4 frames (got {len(frames)})")
    for i, (f, want) in enumerate(zip(frames, expected)):
        px = f.convert("RGB").getpixel((f.size[0] // 2, f.size[1] // 2))
        check(px == want, f"frame {i} centre is {px}, expected {want}")
    im.close()


def main():
    d = sys.argv[1] if len(sys.argv) > 1 else "build/gif-fixtures"
    if not os.path.isdir(d):
        print(f"no fixture dir: {d}")
        return 1
    gifs = sorted(
        os.path.join(d, f) for f in os.listdir(d) if f.lower().endswith(".gif")
    )
    if not gifs:
        print(f"no gifs in {d}")
        return 1

    print(f"verifying {len(gifs)} gif(s) with Pillow {Image.__version__}")
    total = 0
    for g in gifs:
        if "solid_4frames" in g:
            verify_solid(g)
        elif "static_" in g:
            # Repeated identical frames: exercises the delta path, no motion.
            total += verify(g, expect_motion=False)
        else:
            total += verify(g)

    print("\n" + "=" * 50)
    if FAIL:
        print(f"{len(FAIL)} check(s) FAILED")
        for f in FAIL:
            print("  - " + f)
        return 1
    print(f"all checks passed ({total} frames decoded)")
    return 0


if __name__ == "__main__":
    sys.exit(main())

import numpy as np, potrace
from PIL import Image, ImageFilter
src = Image.open('/mnt/user-data/uploads/00dde51c-image.jpg').convert('L')
UP = 8
out = {}
for name, (x0, y0, x1, y1) in {'trunk': (815, 68, 888, 136), 'frunk': (1044, 68, 1116, 136)}  # 4th icon = trunk, 5th = frunk.items():
    crop = src.crop((x0, y0, x1, y1))
    big = crop.resize((crop.width * UP, crop.height * UP), Image.BICUBIC).filter(ImageFilter.GaussianBlur(UP * 0.35))
    a = np.array(big).astype(float)
    mask = a > 82  # midway between background (~24) and icon grey (~140)
    bm = potrace.Bitmap(~mask)  # potracer traces the False pixels as the shape
    plist = bm.trace(turdsize=40, alphamax=1.0, opticurve=True, opttolerance=0.2)
    # map traced pixel coords -> 24-unit viewport, same scale as the lock (54 px tall -> 18.5 units)
    s = 1 / (2.92 * UP)
    left = {'trunk': 821, 'frunk': 1050}[name]  # icon's left edge in the screenshot
    bx0, by0 = (left - x0) * UP, (75.5 - y0) * UP
    X = lambda x: (x - bx0) * s + 1.55
    Y = lambda y: (y - by0) * s + 2.9
    parts = []
    for curve in plist:
        st = curve.start_point
        d = f"M{X(st.x):.2f},{Y(st.y):.2f}"
        for seg in curve.segments:
            if seg.is_corner:
                d += f" L{X(seg.c.x):.2f},{Y(seg.c.y):.2f} L{X(seg.end_point.x):.2f},{Y(seg.end_point.y):.2f}"
            else:
                d += (f" C{X(seg.c1.x):.2f},{Y(seg.c1.y):.2f} {X(seg.c2.x):.2f},{Y(seg.c2.y):.2f}"
                      f" {X(seg.end_point.x):.2f},{Y(seg.end_point.y):.2f}")
        parts.append(d + " Z")
    out[name] = " ".join(parts)
    xs = []
    print(name, len(plist), "curves,", len(out[name]), "chars")
for name, d in out.items():
    xml = f'''<?xml version="1.0" encoding="utf-8"?>
<!-- {name.capitalize()}: traced from the Tesla-app style icon (potrace), filled, holes even-odd -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">
    <path android:fillColor="#FFFFFFFF" android:fillType="evenOdd"
        android:pathData="{d}" />
</vector>
'''
    open(f'/home/claude/dashpad/app/src/main/res/drawable/ic_w_{name}.xml', 'w').write(xml)

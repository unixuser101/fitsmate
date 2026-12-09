"""Builds core/src/main/resources/stars.bin, FitsMate's plate-solving star catalogue.

Source: the gaia-catalog package (PyPI, MIT code), which holds Gaia DR3 stars to G = 10 with
Hipparcos 2 for the brightest. Positions are moved by their proper motion to epoch 2026.0.

Gaia DR3 data: ESA/Gaia/DPAC, CC BY-SA 3.0 IGO. This derived file is shared under the same licence.

Colours: B-V for each star, from Stellarium's star catalogues (stars_0 to stars_3, Gaia DR3 with
Hipparcos, GPL-2.0-or-later program, catalogue data from Gaia and Hipparcos), matched by Gaia
source id, else by position (within 2 arcseconds and 1 magnitude). Used for photometric colour
calibration.

Format (big-endian): b'FMST', u32 version 2, u32 count; then per star, sorted by declination:
i32 RA in micro-degrees, i32 Dec in micro-degrees, u8 magnitude as round((G + 2) * 10),
u8 B-V as round((B-V + 0.5) * 50), 0 to 254, or 255 when unknown.

Usage: python3 -I tools/make_star_catalog.py <gaia_merged.bin> <out stars.bin> [stellarium stars_*.cat ...]
"""
import struct, sys
import numpy as np

src, out = sys.argv[1], sys.argv[2]
stel = sys.argv[3:]
b = open(src, 'rb').read()
assert b[:4] == b'GDR3'
n = struct.unpack('<Q', b[8:16])[0]
a = np.frombuffer(b[16:16 + n * 36], dtype=np.dtype([('id', '<i8'), ('ra', '<f8'), ('dec', '<f8'), ('mag', '<f4'), ('pmra', '<f4'), ('pmdec', '<f4')]))
years = 2026.0 - 2016.0
dec = np.clip(a['dec'] + a['pmdec'] * years / 3.6e6, -90, 90)
ra = (a['ra'] + a['pmra'] * years / 3.6e6 / np.maximum(np.cos(np.radians(a['dec'])), 1e-6)) % 360.0
order = np.argsort(dec, kind='stable')

# B-V from Stellarium: by Gaia id, then by position for the rest.
bv = np.full(n, np.nan)
if stel:
    sdt = np.dtype([('gaia', '<i8'), ('x0', '<i4'), ('x1', '<i4'), ('x2', '<i4'), ('dx0', '<i4'), ('dx1', '<i4'), ('dx2', '<i4'),
                    ('bv', '<i2'), ('vmag', '<i2'), ('plx', '<u2'), ('plxe', '<u2'), ('rv', '<i2'), ('sp', '<u2'), ('ot', 'u1'), ('hip', 'u1', 3)])
    parts = []
    for path in stel:
        bb = open(path, 'rb').read()
        magic, typ, major, minor, level, magmin = struct.unpack('<6I', bb[:24])
        assert magic == 0x835f040a and typ == 0, path
        parts.append(np.frombuffer(bb[28 + (20 * 4 ** level + 1) * 4:], dtype=sdt))
    st = np.concatenate(parts)
    x, y, z = st['x0'] / 2e9, st['x1'] / 2e9, st['x2'] / 2e9
    sra = np.degrees(np.arctan2(y, x)) % 360.0
    sdec = np.degrees(np.arcsin(np.clip(z, -1, 1)))
    sbv = st['bv'] / 1000.0
    byid = {int(i): k for k, i in enumerate(st['gaia']) if i != 0}
    for k, i in enumerate(a['id']):
        j = byid.get(int(i))
        if j is not None: bv[k] = sbv[j]
    # Position match (epoch 2016 both) on a 0.01 degree grid.
    cell = 0.01
    grid = {}
    for j in range(len(st)):
        grid.setdefault((int(sdec[j] / cell), int(sra[j] / cell)), []).append(j)
    for k in np.nonzero(np.isnan(bv))[0]:
        d0, r0 = a['dec'][k], a['ra'][k]
        best, bd = None, 2.0 / 3600
        for dd in (-1, 0, 1):
            for dr in (-1, 0, 1):
                for j in grid.get((int(d0 / cell) + dd, int(r0 / cell) + dr), ()):
                    sep = np.hypot((sra[j] - r0) * np.cos(np.radians(d0)), sdec[j] - d0)
                    if sep < bd and abs(st['vmag'][j] / 1000.0 - a['mag'][k]) < 1.0: best, bd = j, sep
        if best is not None: bv[k] = sbv[best]
    print('colours for', int(np.sum(~np.isnan(bv))), 'of', n, 'stars')

rec = np.zeros(n, dtype=np.dtype([('ra', '>i4'), ('dec', '>i4'), ('mag', 'u1'), ('bv', 'u1')]))
rec['ra'] = np.round(ra[order] * 1e6).astype(np.int64) % 360_000_000
rec['dec'] = np.round(dec[order] * 1e6)
rec['mag'] = np.clip(np.round((a['mag'][order] + 2) * 10), 0, 255)
b_v = bv[order]
rec['bv'] = np.where(np.isnan(b_v), 255, np.clip(np.round((np.nan_to_num(b_v) + 0.5) * 50), 0, 254))
with open(out, 'wb') as f:
    f.write(b'FMST'); f.write(struct.pack('>II', 2, n)); f.write(rec.tobytes())
print(n, 'stars written to', out)

"""Builds core/src/main/resources/stars.bin, FitsMate's plate-solving star catalogue.

Source: the gaia-catalog package (PyPI, MIT code), which holds Gaia DR3 stars to G = 10 with
Hipparcos 2 for the brightest. Positions are moved by their proper motion to epoch 2026.0.

Gaia DR3 data: ESA/Gaia/DPAC, CC BY-SA 3.0 IGO. This derived file is shared under the same licence.

Colours: B-V for each star, from Stellarium's star catalogues (stars_0 to stars_3, Gaia DR3 with
Hipparcos, GPL-2.0-or-later program, catalogue data from Gaia and Hipparcos), matched by Gaia
source id, else by position (within 2 arcseconds and 1 magnitude). Used for photometric colour
calibration.

Fainter stars, for the sparse fields of small telescopes (a Seestar's galaxy field holds only a
few stars to G = 10): AT-HYG v3.2 (Augmented Tycho-HYG, astronexus, CC BY-SA 4.0), which is
Tycho-2 (ESA 1997) with Hipparcos, to V = 12.5. Stars not already in the Gaia list are added, with
their Tycho position moved by proper motion from J2000 to 2026.0, V turned to G by the Gaia EDR3
Johnson relation (Riello et al. 2021), and their Tycho B-V.

Format (big-endian): b'FMST', u32 version 3, u32 count; then per star, sorted by declination:
u24 RA as round(RA / 360 * 2^24) (0.08 arcseconds), u24 Dec as round((Dec + 90) / 180 * 2^24),
u8 magnitude as round((G + 2) * 10), u8 B-V as round((B-V + 0.5) * 50), 0 to 254, or 255 when unknown.

Usage: python3 -I tools/make_star_catalog.py <gaia_merged.bin> <out stars.bin> [stellarium stars_*.cat ...] [--athyg athyg_v32-1.csv.gz athyg_v32-2.csv.gz]
"""
import struct, sys
import numpy as np

src, out = sys.argv[1], sys.argv[2]
rest = sys.argv[3:]
athyg = rest[rest.index('--athyg') + 1:] if '--athyg' in rest else []
stel = rest[:rest.index('--athyg')] if '--athyg' in rest else rest
FAINTEST = 12.5
b = open(src, 'rb').read()
assert b[:4] == b'GDR3'
n = struct.unpack('<Q', b[8:16])[0]
a = np.frombuffer(b[16:16 + n * 36], dtype=np.dtype([('id', '<i8'), ('ra', '<f8'), ('dec', '<f8'), ('mag', '<f4'), ('pmra', '<f4'), ('pmdec', '<f4')]))
years = 2026.0 - 2016.0
dec = np.clip(a['dec'] + a['pmdec'] * years / 3.6e6, -90, 90)
ra = (a['ra'] + a['pmra'] * years / 3.6e6 / np.maximum(np.cos(np.radians(a['dec'])), 1e-6)) % 360.0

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

gmag = a['mag'].astype(np.float64)

if athyg:
    import pandas as pd
    names = pd.read_csv(athyg[0], nrows=0).columns.tolist()
    cols = ['gaia', 'ra', 'dec', 'mag', 'ci', 'pm_ra', 'pm_dec']
    t = pd.concat([pd.read_csv(f, usecols=cols, dtype={'gaia': 'Int64'}, **({} if k == 0 else {'header': None, 'names': names}))
                   for k, f in enumerate(athyg)])
    t = t[(t['mag'] <= FAINTEST) & (t['mag'] > -5)]
    # Already listed: the same Gaia id, or a star within 3 arcseconds.
    ids = set(int(i) for i in a['id'])
    t = t[~t['gaia'].fillna(-1).astype(np.int64).isin(ids)]
    tyears = 2026.0 - 2000.0
    tdec = t['dec'].values + np.nan_to_num(t['pm_dec'].values) * tyears / 3.6e6
    tra = (t['ra'].values * 15 + np.nan_to_num(t['pm_ra'].values) * tyears / 3.6e6 / np.maximum(np.cos(np.radians(t['dec'].values)), 1e-6)) % 360.0
    tdec = np.clip(tdec, -90, 90)
    # Grid of 0.01 degree cells, searched in the 9 cells around each Tycho star.
    cell = 0.01
    def key(d, r): return np.floor(d / cell).astype(np.int64) * 100000 + np.floor(r / cell).astype(np.int64)
    gk = key(dec, ra); go = np.argsort(gk); gk = gk[go]
    keep = np.ones(len(t), dtype=bool)
    tk = key(tdec, tra)
    for dd in (-1, 0, 1):
        for dr in (-1, 0, 1):
            k = tk + dd * 100000 + dr
            lo = np.searchsorted(gk, k, 'left'); hi = np.searchsorted(gk, k, 'right')
            for m in range(int((hi - lo).max(initial=0))):
                has = lo + m < hi
                j = go[np.minimum(lo + m, n - 1)]
                sep = np.hypot((ra[j] - tra) * np.cos(np.radians(tdec)), dec[j] - tdec)
                keep &= ~(has & (sep < 3.0 / 3600))
    ci = t['ci'].values
    bvc = np.clip(np.nan_to_num(ci, nan=0.65), -0.5, 2.5)
    g_v = -0.02704 + 0.01424 * bvc - 0.2156 * bvc ** 2 + 0.01426 * bvc ** 3
    # Less 0.07, the median offset left against Gaia's own G where both list a star.
    tg = t['mag'].values + g_v - 0.07
    print('adding', int(keep.sum()), 'of', len(t), 'Tycho stars')
    ra = np.concatenate([ra, tra[keep]]); dec = np.concatenate([dec, tdec[keep]])
    gmag = np.concatenate([gmag, tg[keep]]); bv = np.concatenate([bv, ci[keep]])
    n = len(ra)

order = np.argsort(dec, kind='stable')
rec = np.zeros(n, dtype=np.dtype([('ra', 'u1', 3), ('dec', 'u1', 3), ('mag', 'u1'), ('bv', 'u1')]))
def u24(v):
    v = v.astype(np.int64)
    return np.stack([(v >> 16) & 255, (v >> 8) & 255, v & 255], axis=1).astype(np.uint8)
rec['ra'] = u24(np.round(ra[order] / 360.0 * 2 ** 24) % 2 ** 24)
rec['dec'] = u24(np.clip(np.round((dec[order] + 90) / 180.0 * 2 ** 24), 0, 2 ** 24 - 1))
rec['mag'] = np.clip(np.round((gmag[order] + 2) * 10), 0, 255)
b_v = bv[order]
rec['bv'] = np.where(np.isnan(b_v), 255, np.clip(np.round((np.nan_to_num(b_v) + 0.5) * 50), 0, 254))
with open(out, 'wb') as f:
    f.write(b'FMST'); f.write(struct.pack('>II', 3, n)); f.write(rec.tobytes())
print(n, 'stars written to', out)

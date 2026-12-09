"""Builds core/src/main/resources/stars.bin, FitsMate's plate-solving star catalogue.

Source: the gaia-catalog package (PyPI, MIT code), which holds Gaia DR3 stars to G = 10 with
Hipparcos 2 for the brightest. Positions are moved by their proper motion to epoch 2026.0.

Gaia DR3 data: ESA/Gaia/DPAC, CC BY-SA 3.0 IGO. This derived file is shared under the same licence.

Format (big-endian): b'FMST', u32 version 1, u32 count; then per star, sorted by declination:
i32 RA in micro-degrees, i32 Dec in micro-degrees, u8 magnitude as round((G + 2) * 10).

Usage: python3 -I tools/make_star_catalog.py <gaia_merged.bin> <out stars.bin>
"""
import struct, sys
import numpy as np

src, out = sys.argv[1], sys.argv[2]
b = open(src, 'rb').read()
assert b[:4] == b'GDR3'
n = struct.unpack('<Q', b[8:16])[0]
a = np.frombuffer(b[16:16 + n * 36], dtype=np.dtype([('id', '<i8'), ('ra', '<f8'), ('dec', '<f8'), ('mag', '<f4'), ('pmra', '<f4'), ('pmdec', '<f4')]))
years = 2026.0 - 2016.0
dec = np.clip(a['dec'] + a['pmdec'] * years / 3.6e6, -90, 90)
ra = (a['ra'] + a['pmra'] * years / 3.6e6 / np.maximum(np.cos(np.radians(a['dec'])), 1e-6)) % 360.0
order = np.argsort(dec, kind='stable')
rec = np.zeros(n, dtype=np.dtype([('ra', '>i4'), ('dec', '>i4'), ('mag', 'u1')]))
rec['ra'] = np.round(ra[order] * 1e6).astype(np.int64) % 360_000_000
rec['dec'] = np.round(dec[order] * 1e6)
rec['mag'] = np.clip(np.round((a['mag'][order] + 2) * 10), 0, 255)
with open(out, 'wb') as f:
    f.write(b'FMST'); f.write(struct.pack('>II', 1, n)); f.write(rec.tobytes())
print(n, 'stars written to', out)

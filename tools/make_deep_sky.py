"""Builds core/src/main/resources/deepsky.tsv, the deep-sky objects FitsMate names fields with.

Source: OpenNGC (https://github.com/mattiaverga/OpenNGC), NGC.csv and addendum.csv,
by Mattia Verga, CC BY-SA 4.0. This trimmed file is shared under the same licence.

Kept: every Messier and Caldwell object, and NGC/IC objects at least 1.5' across or brighter
than magnitude 13 (not single or double stars, duplicates or non-existent entries).
Columns: name, type, RA (deg), Dec (deg), size (arcmin), Messier number, Caldwell number, common names.

Usage: python3 -I tools/make_deep_sky.py NGC.csv addendum.csv out.tsv
"""
import csv, re, sys

def deg(ra, dec):
    h, m, s = (float(x) for x in ra.split(':'))
    sign = -1 if dec.startswith('-') else 1
    d, dm, ds = (float(x) for x in dec.lstrip('+-').split(':'))
    return 15 * (h + m / 60 + s / 3600), sign * (d + dm / 60 + ds / 3600)

def name(n):
    m = re.match(r'^(NGC|IC)0*(\d+)(.*)$', n)
    if m: return f'{m.group(1)} {m.group(2)}{m.group(3)}'
    m = re.match(r'^C0*(\d+)$', n)
    if m: return f'C {m.group(1)}'
    return n

rows = []
for path in sys.argv[1:3]:
    with open(path, newline='', encoding='utf-8') as f:
        for r in csv.DictReader(f, delimiter=';'):
            if r['Type'] in ('*', '**', 'Dup', 'NonEx', 'Other') or not r['RA']:
                continue
            caldwell = ''
            for ident in (r.get('Identifiers') or '').split(','):
                m = re.match(r'^C 0*(\d+)$', ident.strip())
                if m: caldwell = m.group(1)
            m = re.match(r'^C0*(\d+)$', r['Name'])
            if m: caldwell = m.group(1)
            messier = (r.get('M') or '').lstrip('0')
            size = float(r['MajAx']) if r['MajAx'] else 0.0
            mags = [float(x) for x in (r['V-Mag'], r['B-Mag']) if x]
            bright = min(mags) if mags else 99
            if not (messier or caldwell or size >= 1.5 or bright <= 13):
                continue
            ra, dec = deg(r['RA'], r['Dec'])
            rows.append((name(r['Name']), r['Type'], f'{ra:.5f}', f'{dec:.5f}', f'{size:.1f}', messier, caldwell, (r.get('Common names') or '').replace('\t', ' ')))
with open(sys.argv[3], 'w', encoding='utf-8', newline='\n') as f:
    f.write('# OpenNGC by Mattia Verga (github.com/mattiaverga/OpenNGC), CC BY-SA 4.0; trimmed for FitsMate.\n')
    f.write('name\ttype\tra\tdec\tsize\tm\tc\tcommon\n')
    for r in rows: f.write('\t'.join(r) + '\n')
print(len(rows), 'objects;', sum(1 for r in rows if r[5]), 'Messier;', sum(1 for r in rows if r[6]), 'Caldwell')

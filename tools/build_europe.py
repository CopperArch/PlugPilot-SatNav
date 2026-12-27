#!/usr/bin/env python3
"""Builds the offline rapid charger file for Europe outside the UK.
usage: build_europe.py <ocm-export/data> <osm folder with CC.json files> <assets dir>
Sources: Open Charge Map export, OpenStreetMap (Overpass, one file per country).
Same columns as chargers.tsv, plus the country code. Run after build_data.py and add_details.py."""
import collections, glob, json, math, os, re, sys
ocm, osm, out = sys.argv[1:4]
CC = 'AD AT BE BG CH CY CZ DE DK EE ES FI FR GR HR HU IE IS IT LI LT LU LV MC MT NL NO PL PT RO SE SI SK SM AL BA MD ME MK RS UA XK'.split()
R = json.load(open(ocm + '/referencedata.json'))
OPS = {o['ID']: o['Title'] for o in R['Operators']}
USE = {u['ID']: u.get('Title') or '' for u in R['UsageTypes']}
ST = {s['ID']: s.get('IsOperational') for s in R['StatusTypes']}
PLUG = {33: 'CCS', 2: 'CHAdeMO', 25: 'Type 2', 1036: 'Type 2'}
BRANDS = [('tesla', 'Tesla'), ('ionity', 'IONITY'), ('fastned', 'Fastned'), ('allego', 'Allego'), ('shell', 'Shell Recharge'), ('totalenergies', 'TotalEnergies'),
  ('total energies', 'TotalEnergies'), ('enbw', 'EnBW'), ('aral', 'Aral pulse'), ('electra', 'Electra'), ('izivia', 'Izivia'), ('powerdot', 'Powerdot'),
  ('power dot', 'Powerdot'), ('driveco', 'DRIVECO'), ('ewe go', 'EWE Go'), ('e.on', 'E.ON'), ('eon', 'E.ON'), ('lidl', 'Lidl'), ('kaufland', 'Kaufland'), ('aldi', 'ALDI'), ('mer', 'Mer'),
  ('recharge', 'Recharge'), ('circle k', 'Circle K'), ('eviny', 'Eviny'), ('kople', 'Kople'), ('clever', 'Clever'), ('iberdrola', 'Iberdrola'), ('endesa', 'Endesa X'),
  ('repsol', 'Repsol'), ('zunder', 'Zunder'), ('wenea', 'Wenea'), ('enel x', 'Enel X'), ('be charge', 'Plenitude'), ('plenitude', 'Plenitude'), ('ewiva', 'Ewiva'),
  ('free to x', 'Free To X'), ('atlante', 'Atlante'), ('neogy', 'Neogy'), ('gofast', 'GOFAST'), ('move', 'MOVE'), ('smatrics', 'SMATRICS'), ('greenway', 'GreenWay'),
  ('orlen', 'ORLEN'), ('pre', 'PRE'), ('čez', 'ČEZ'), ('mol', 'MOL Plugee'), ('esb', 'ESB'), ('ecars', 'ESB'), ('easygo', 'EasyGo'), ('applegreen', 'Applegreen'),
  ('ignitis', 'Ignitis'), ('bp pulse', 'bp pulse'), ('vattenfall', 'Vattenfall InCharge'), ('incharge', 'Vattenfall InCharge'), ('galp', 'Galp'), ('edp', 'EDP')]
ONLY = {'recharge': 'NO SE DK FI EE LV LT', 'move': 'CH', 'pre': 'CZ', 'mol': 'HU SK SI HR RO CZ', 'clever': 'DK', 'mer': 'DE AT NO SE', 'electra': 'FR BE IT ES CH LU DE AT'}
def brand(s, cc=''):
    l = (s or '').lower()
    for k, v in BRANDS:
        if k in ONLY and cc not in ONLY[k].split(): continue
        if re.search(r'(?<!\w)' + re.escape(k) + r'(?!\w)', l): return v
    s = re.sub(r'\s*\(.*?\)', '', s or '').strip()
    return '' if s.lower().startswith(('unknown', 'business owner', 'private')) else s[:40]
def clean(s): return re.sub(r'\s+', ' ', str(s or '')).strip()
def powers(t): return [float(x) for x in re.findall(r'(\d+(?:\.\d+)?)', t or '') if 0 < float(x) <= 1000]
def count(t):
    m = re.match(r'\d+', t or ''); return min(int(m[0]), 100) if m else 1
sites = []; n = collections.Counter()
for cc in CC:
    for f in glob.glob(f'{ocm}/{cc}/**/*.json', recursive=True):
        try: o = json.load(open(f))
        except ValueError: continue
        a = o.get('AddressInfo') or {}
        if not a.get('Latitude') or o.get('SubmissionStatusTypeID', 200) not in (100, 200) or ST.get(o.get('StatusTypeID')) is False: continue
        if 'private' in USE.get(o.get('UsageTypeID'), '').lower(): continue
        plugs = collections.Counter()
        for c in o.get('Connections') or []:
            p = c.get('PowerKW') or 0; k = PLUG.get(c.get('ConnectionTypeID'))
            if k and 0 < p <= 1000 and ST.get(c.get('StatusTypeID')) is not False: plugs[k, p] += c.get('Quantity') or 1
        ccs = [(p, q) for (k, p), q in plugs.items() if k == 'CCS' and p >= 50]
        if not ccs: continue
        op = brand(OPS.get(o.get('OperatorID')), cc); op = op or (brand(a.get('Title'), cc) if brand(a.get('Title'), cc) in dict(BRANDS).values() else '')
        addr = ', '.join(clean(a.get(k)) for k in ('AddressLine1', 'Postcode', 'Town') if clean(a.get(k)))
        sites.append([a['Latitude'], a['Longitude'], max(ccs)[0], sum(q for _, q in ccs), clean(a.get('Title'))[:60], op, addr[:90],
                      ';'.join(f'{k}:{p:g}:{q}' for (k, p), q in sorted(plugs.items(), key=lambda i: -i[0][1])), cc, (o.get('DateLastVerified') or '')[:4]]); n['ocm ' + cc] += 1
    p = f'{osm}/{cc}.json'
    if not os.path.exists(p): print('no OpenStreetMap file for', cc); continue
    for e in json.load(open(p))['elements']:
        t = e['tags']; c = e.get('center', e)
        if t.get('access') in ('private', 'no', 'permit', 'employees'): continue
        kw = max(powers(t.get('socket:type2_combo:output')) + powers(t.get('socket:tesla_supercharger_ccs:output')) or [0])
        if kw < 50: continue
        q = count(t.get('socket:type2_combo') or t.get('socket:tesla_supercharger_ccs'))
        op = brand(t.get('operator') or t.get('network') or t.get('brand'), cc)
        name = clean(t.get('name') or (op + ' ' + (t.get('addr:street') or '')).strip() or 'Charging station')[:60]
        addr = ', '.join(clean(t[k]) for k in ('addr:street', 'addr:postcode', 'addr:city') if t.get(k))
        sites.append([c['lat'], c['lon'], kw, q, name, op, addr[:90], f'CCS:{kw:g}:{q}', cc, '2026']); n['osm ' + cc] += 1
def dist(a, b): return math.hypot(a[0] - b[0], (a[1] - b[1]) * math.cos(math.radians(a[0]))) * 111195
grid = collections.defaultdict(list); keep = []
def near(s):
    c = int(s[0] * 200), int(s[1] * 200)
    # Degrees of longitude get short in the north, so look further sideways there
    w = 1 if s[0] < 55 else 2
    return [k for x in (-1, 0, 1) for y in range(-w, w + 1) for k in grid[c[0] + x, c[1] + y] if dist(k, s) < 150]
def put(s): grid[int(s[0] * 200), int(s[1] * 200)].append(s)
for l in open(out + '/chargers.tsv'):
    f = l.rstrip('\n').split('\t'); put([float(f[0]), float(f[1]), float(f[2]), int(f[3]), f[4], f[5], f[6], '', 'GB', ''])
for s in sorted(sites, key=lambda s: (s[9], s[2], s[3]), reverse=True):
    dup = next((k for k in near(s) if k[5] == s[5] or not k[5] or not s[5]), None)
    if dup is None: put(s); keep.append(s)
    elif dup[8] != 'GB':
        if s[3] > dup[3]: dup[3], dup[7] = s[3], s[7] if s[2] >= dup[2] else dup[7]
        dup[2] = max(dup[2], s[2]); dup[5] = dup[5] or s[5]; dup[6] = dup[6] or s[6]
keep.sort(key=lambda s: (s[0], s[1]))
with open(out + '/chargers_eu.tsv', 'w') as f:
    for s in keep: f.write('\t'.join([f'{s[0]:.5f}', f'{s[1]:.5f}', f'{s[2]:g}', str(s[3]), s[4], s[5], s[6], '', s[7], s[8]]) + '\n')
by = collections.Counter(s[8] for s in keep)
print('from', len(sites), 'kept', len(keep), '>=150 kW', sum(s[2] >= 150 for s in keep)); print(' '.join(f'{c}:{by[c]}' for c in CC))
print(collections.Counter(s[5] for s in keep).most_common(40))

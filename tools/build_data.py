#!/usr/bin/env python3
"""Builds the offline charger and camera files bundled in the app.
usage: build_data.py <ocm-export/data/GB> <referencedata.json> <osm chargers.json> <osm cameras.json> <assets dir>
Sources: Open Charge Map export, OpenStreetMap (Overpass). Tab separated output, one site per line."""
import collections, glob, json, math, re, sys
gb, ref, osm, cam, out = sys.argv[1:6]
R = json.load(open(ref))
OPS = {o['ID']: o['Title'] for o in R['Operators']}
USE = {u['ID']: u for u in R['UsageTypes']}
ST = {s['ID']: s.get('IsOperational') for s in R['StatusTypes']}
BRANDS = [('tesla', 'Tesla'), ('instavolt', 'InstaVolt'), ('gridserve', 'Gridserve'), ('electric highway', 'Gridserve'), ('ecotricity', 'Gridserve'), ('osprey', 'Osprey'),
  ('engenie', 'Osprey'), ('ionity', 'IONITY'), ('fastned', 'Fastned'), ('bp pulse', 'bp pulse'), ('bp-pulse', 'bp pulse'), ('chargemaster', 'bp pulse'), ('polar', 'bp pulse'),
  ('mfg', 'MFG'), ('motor fuel', 'MFG'), ('shell', 'Shell Recharge'), ('pod point', 'Pod Point'), ('geniepoint', 'GeniePoint'),
  ('chargeplace scotland', 'ChargePlace Scotland'), ('evyve', 'evyve'), ('applegreen', 'Applegreen'), ('be.ev', 'Be.EV'), ('allego', 'Allego'),
  ('believ', 'Believ'), ('sainsbury', 'Smart Charge'), ('smart charge', 'Smart Charge'), ('mer', 'Mer'), ('zest', 'Zest'), ('raw', 'RAW Charging'),
  ('ev network', 'The EV Network'), ('esb', 'ESB Energy'), ('wenea', 'Wenea'), ('swarco', 'Swarco'), ('evpoint', 'EV Point')]
def brand(s):
    l = (s or '').lower()
    for k, v in BRANDS:
        if re.search(r'\b' + re.escape(k) + r'\b', l): return v
    s = re.sub(r'\s*\(.*?\)', '', s or '').strip()
    return '' if s.lower().startswith(('unknown', 'business owner', 'private')) else s
def clean(s): return re.sub(r'\s+', ' ', str(s or '')).strip()
sites = []
for f in glob.glob(gb + '/*.json'):
    o = json.load(open(f)); a = o['AddressInfo']
    if o.get('SubmissionStatusTypeID', 200) not in (100, 200): continue
    if ST.get(o.get('StatusTypeID')) is False: continue
    u = USE.get(o.get('UsageTypeID'), {})
    if 'private' in (u.get('Title') or '').lower(): continue
    kw = n = 0
    for c in o.get('Connections') or []:
        if c.get('ConnectionTypeID') != 33 or ST.get(c.get('StatusTypeID')) is False: continue
        p = c.get('PowerKW') or 0
        if not 50 <= p <= 1000: continue
        kw = max(kw, p); n += c.get('Quantity') or 1
    if not kw: continue
    op = brand(OPS.get(o.get('OperatorID'))) or brand(a.get('Title')) if OPS.get(o.get('OperatorID')) else ''
    addr = ', '.join(clean(x) for x in (a.get('AddressLine1'), a.get('Town'), a.get('Postcode')) if clean(x))
    sites.append([a['Latitude'], a['Longitude'], kw, n, clean(a.get('Title')), op, addr, (o.get('DateLastVerified') or '')[:4]])
def powers(t): return [float(x) for x in re.findall(r'(\d+(?:\.\d+)?)', t or '') if 0 < float(x) <= 1000]
nocm = len(sites)
osmn = 0
for e in json.load(open(osm))['elements']:
    t = e['tags']; c = e.get('center', e)
    if t.get('access') in ('private', 'no', 'permit', 'employees') : continue
    kw = max(powers(t.get('socket:type2_combo:output')) + powers(t.get('socket:tesla_supercharger_ccs:output')) or [0])
    if kw < 50: continue
    q = re.match(r'\d+', t.get('socket:type2_combo', '')); op = brand(t.get('operator') or t.get('network') or t.get('brand'))
    name = clean(t.get('name') or (op + ' ' + (t.get('addr:street') or '')).strip() or 'Charging station')
    addr = ', '.join(clean(t[k]) for k in ('addr:street', 'addr:city', 'addr:postcode') if t.get(k))
    sites.append([c['lat'], c['lon'], kw, int(q[0]) if q else 1, name, op, addr, '2026']); osmn += 1
def dist(a, b):
    k = math.cos(math.radians(a[0])); return math.hypot((a[0]-b[0]), (a[1]-b[1])*k) * 111195
# merge duplicates: same place (150 m) and same or unknown operator
grid = collections.defaultdict(list); keep = []
for s in sorted(sites, key=lambda s: (s[7], s[2], s[3]), reverse=True):
    if not (49 < s[0] < 61.5 and -9 < s[1] < 2.2): continue
    c = (int(s[0]*200), int(s[1]*200)); dup = None
    for x in range(-1, 2):
        for y in range(-1, 2):
            for k in grid[c[0]+x, c[1]+y]:
                if dist(k, s) < 150 and (k[5] == s[5] or not k[5] or not s[5]): dup = k
    if dup:
        dup[2] = max(dup[2], s[2]); dup[3] = max(dup[3], s[3])
        dup[5] = dup[5] or s[5]; dup[6] = dup[6] or s[6]
    else: grid[c].append(s); keep.append(s)
keep.sort()
with open(out + '/chargers.tsv', 'w') as f:
    for s in keep: f.write('\t'.join([f'{s[0]:.5f}', f'{s[1]:.5f}', f'{s[2]:g}', str(s[3]), s[4], s[5], s[6]]) + '\n')
# cameras: nodes, with limit and the bearing a car travels when it is caught, where mapped
E = json.load(open(cam))['elements']; nodes = {e['id']: e for e in E if e['type'] == 'node'}
lim = {}
for e in E:
    if e['type'] == 'relation':
        for m in e['members']:
            if m['role'] == 'device' and m['ref'] in nodes and e['tags'].get('maxspeed'): lim[m['ref']] = e['tags']['maxspeed']
def mph(s):
    m = re.match(r'(\d+)\s*(mph)?', s or ''); return 0 if not m else int(m[1])
rows = sorted((e['lat'], e['lon'], mph(e['tags'].get('maxspeed') or lim.get(e['id']))) for e in nodes.values() if e['tags'].get('highway') == 'speed_camera')
with open(out + '/cameras.tsv', 'w') as f:
    for r in rows: f.write(f'{r[0]:.5f}\t{r[1]:.5f}\t{r[2]}\n')
print('ocm', nocm, 'osm', osmn, 'merged', len(keep), 'cameras', len(rows), 'with limit', sum(1 for r in rows if r[2]))
print(collections.Counter(s[5] for s in keep).most_common(45)); print('>=100kW', sum(s[2] >= 100 for s in keep), '>=150', sum(s[2] >= 150 for s in keep))

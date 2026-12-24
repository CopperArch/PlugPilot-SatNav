#!/usr/bin/env python3
"""Adds plug details and live-data keys to chargers.tsv, and any newer rapid sites from operators' open data.
usage: add_details.py <ocm-export/data/GB> <locations.geojson> <chargers.tsv>
locations.geojson: https://mcrdavid.github.io/OEVM/data/locations.geojson (operators' feeds, Open Government Licence v3.0)
Adds columns: live keys (comma separated), plugs as type:kW:count separated by ';'. Safe to run again."""
import collections, glob, json, math, re, sys
gb, geo, tsv = sys.argv[1:4]
src = open(__file__.replace('add_details', 'build_data')).read()
exec(src[src.index('BRANDS = '):src.index('def clean')])  # same operator names as build_data
OCM = {2: 'CHAdeMO', 33: 'CCS', 25: 'Type 2', 1036: 'Type 2', 1: 'Type 1', 27: 'Tesla', 30: 'Tesla'}
OCPI = {'IEC_62196_T2_COMBO': 'CCS', 'CHADEMO': 'CHAdeMO', 'IEC_62196_T2': 'Type 2', 'IEC_62196_T1': 'Type 1'}
NAMES = {'pod': 'Pod Point', 'lidl': 'Lidl', 'evolt': 'Swarco', 'pogo_charge': 'Pogo Charge', 'ezo': 'EZO', 'roam': 'Roam Charging', 'jolt': 'JOLT', 'arnold_clark_charge': 'Arnold Clark',
  'blink_charging_uk': 'Blink Charging', 'monta': 'Monta', 'source_ev': 'Source EV', 'clenergy_ev': 'Clenergy EV', 'connected_kerb': 'Connected Kerb', 'aldi': 'Aldi', 'chargepoint': 'ChargePoint',
  'ev_point': 'EV Point', 'esb_ecars': 'ESB Energy', 'go_zero': 'Go Zero', 'scottishpower_recharge': 'ScottishPower', 'connekt': 'Connekt', 'parkrecharge': 'ParkRecharge', 'globe_ev': 'Globe EV'}
def opname(o): return NAMES.get(o) or brand(o.replace('_', ' ')).replace('_', ' ')
def near(grid, y, x, m):
    k = math.cos(math.radians(y)); a, b = int(y * 100), int(x * 100)
    c = [(math.hypot(y - q[0], (x - q[1]) * k) * 111195, q) for i in (-1, 0, 1) for j in (-1, 0, 1) for q in grid[a + i, b + j]]
    return sorted((t for t in c if t[0] < m), key=lambda t: t[0])
def index(rows):
    g = collections.defaultdict(list)
    for r in rows: g[int(r[0] * 100), int(r[1] * 100)].append(r)
    return g
ocm = []
for f in glob.glob(gb + '/*.json'):
    o = json.load(open(f)); a = o['AddressInfo']; n = collections.Counter()
    for c in o.get('Connections') or []:
        if c.get('ConnectionTypeID') in OCM and c.get('PowerKW'): n[OCM[c['ConnectionTypeID']], c['PowerKW']] += c.get('Quantity') or 1
    if any(t == 'CCS' and p >= 50 for t, p in n): ocm.append((a['Latitude'], a['Longitude'], n))
live = []
for f in json.load(open(geo))['features']:
    p = f['properties']; x, y = f['geometry']['coordinates']
    ccs = [c['kw'] for c in p['cons'] if c['std'] == 'IEC_62196_T2_COMBO' and 50 <= (c['kw'] or 0) <= 1000]
    if ccs and not p['priv'] and not p['taxi'] and 49 < y < 61.5 and -9 < x < 2.2: live.append((y, x, opname(p['op']), p, max(ccs)))
ocmg, liveg = index(ocm), index(live)
rows = [l.rstrip('\n').split('\t')[:7] for l in open(tsv)]; used = set(); out = []
for r in rows:
    y, x = float(r[0]), float(r[1])
    m = [q for d, q in near(liveg, y, x, 150) if q[2].lower() == r[5].lower() or not r[5]]
    if m and not r[5]: m = [q for q in m if q[2] == m[0][2]]; r[5] = m[0][2]
    used.update(q[3]['key'] for q in m)
    if m: r[2] = f'{max(q[4] for q in m):g}'
    o = near(ocmg, y, x, 150)
    plugs = ';'.join(f'{t}:{p:g}:{n}' for (t, p), n in sorted(o[0][1][2].items(), key=lambda i: -i[0][1])) if o else f'CCS:{r[2]}:{r[3]}'
    out.append(r + [','.join(q[3]['key'] for q in m[:4]), plugs])
new = 0; have = index([(float(r[0]), float(r[1]), r) for r in out])
for q in live:
    if q[3]['key'] in used: continue
    same = [t for t in near(have, q[0], q[1], 150) if t[1][2][5].lower() == q[2].lower()]
    if same:  # another part of a site already added
        r = same[0][1][2]; r[7] = ','.join(filter(None, [r[7], q[3]['key']])); r[2] = f'{max(float(r[2]), q[4]):g}'; continue
    n = q[3]['evses'] if 'IEC_62196_T2' not in q[3]['plugs'] else max(1, q[3]['evses'] // 2)
    plugs = ';'.join(f"{OCPI.get(c['std'], c['std'])}:{c['kw']:g}:0" for c in q[3]['cons'] if c['kw'])
    name = re.sub(r'\s+', ' ', q[3]['name'] or '').replace('IONITY GmbH ', '').strip() or q[2]
    r = [f'{q[0]:.5f}', f'{q[1]:.5f}', f'{q[4]:g}', str(n), name, q[2], '', q[3]['key'], plugs]
    out.append(r); have[int(q[0] * 100), int(q[1] * 100)].append((q[0], q[1], r)); new += 1
# A site that changed hands: the old operator's entry goes when a live one is on the same spot
gone = [r for r in out if not r[7] and r[5] not in ('InstaVolt', 'Gridserve', 'Tesla') and any(t[1][2][7] and (t[0] < 40 or t[1][2][2] == r[2]) for t in near(have, float(r[0]), float(r[1]), 120))]
out = [r for r in out if r not in gone]; print('changed hands', len(gone))
out.sort(key=lambda r: (float(r[0]), float(r[1])))
with open(tsv, 'w') as f:
    for r in out: f.write('\t'.join(r) + '\n')
print('sites', len(out), 'new', new, 'with live data', sum(bool(r[7]) for r in out), '>=100 kW', sum(float(r[2]) >= 100 for r in out))
print(collections.Counter(r[5] for r in out).most_common(40))

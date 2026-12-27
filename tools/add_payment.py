#!/usr/bin/env python3
"""Adds how each charger is paid for, and the networks' websites.
usage: add_payment.py scan <ocm-export/data> <scan.json>     reads the export once (slow disk: several minutes)
       add_payment.py build <ocm-export/data> <scan.json> <assets dir>
Column 11 of chargers.tsv and chargers_eu.tsv: P pay on the spot, M membership or app needed, empty unknown.
networks.tsv: network, country, website. Only websites that answered when this ran are written."""
import collections, concurrent.futures as cf, glob, json, math, sys, urllib.request, urllib.error, ssl
CC = 'GB AD AT BE BG CH CY CZ DE DK EE ES FI FR GR HR HU IE IS IT LI LT LU LV MC MT NL NO PL PT RO SE SI SK SM AL BA MD ME MK RS UA XK'.split()
# Where Open Charge Map's address is missing, dead or for the wrong country. (network, country or '' for any)
FIX = {('EnBW', ''): 'https://www.enbw.com/elektromobilitaet/', ('Enel X', ''): 'https://www.enelxway.com/', ('Enel X', 'IT'): 'https://www.enel.it/it-it/mobilita-elettrica',
       ('TotalEnergies', ''): 'https://totalenergies.com/', ('TotalEnergies', 'GB'): 'https://totalenergies.co.uk/', ('Eviny', ''): 'https://hurtiglading.eviny.no/',
       ('Shell Recharge', ''): 'https://shellrecharge.com/', ('Shell Recharge', 'GB'): 'https://www.shell.co.uk/electric-vehicle-charging.html',
       ('EWE Go', ''): 'https://www.ewe-go.de/', ('Izivia', ''): 'https://izivia.com/', ('ESB', ''): 'https://esb.ie/what-we-do/ecars',
       ('Tesla', ''): 'https://www.tesla.com/support/charging/supercharging-other-evs', ('Tesla', 'GB'): 'https://www.tesla.com/en_gb/support/charging/supercharging-other-evs',
       ('GreenWay', 'PL'): 'https://greenwaynetwork.com/pl/', ('Lidl', 'GB'): 'https://www.lidl.co.uk/c/electric-vehicle-charging', ('ORLEN', 'PL'): 'https://orlencharge.pl/',
       ('Circle K', ''): 'https://www.circlek.com/', ('Uno-X', 'NO'): 'https://unox.no/', ('Norlys', 'DK'): 'https://norlys.dk/', ('Clever', 'DK'): 'https://clever.dk/',
       ('EVN', 'AT'): 'https://www.evn.at/', ('GOFAST', 'CH'): 'https://www.gofast.swiss/'}
def one(f):
    try: o = json.load(open(f))
    except (OSError, ValueError): return None
    a = o.get('AddressInfo') or {}
    if not a.get('Latitude') or not any(c.get('ConnectionTypeID') == 33 and (c.get('PowerKW') or 0) >= 50 for c in o.get('Connections') or []): return None
    return a['Latitude'], a['Longitude'], o.get('OperatorID'), o.get('UsageTypeID'), (o.get('DateLastVerified') or '')[:4]
def scan(src, out):
    fs = [f for c in CC for f in glob.glob(f'{src}/{c}/**/*.json', recursive=True)]; print(len(fs), 'files', flush=True)
    with cf.ThreadPoolExecutor(8) as e: r = [x for x in e.map(one, fs) if x]
    json.dump(r, open(out, 'w')); print(len(r), 'rapid sites')
def alive(u):
    """The address it ends up at when it works, or None."""
    for v in dict.fromkeys([u.replace('http://', 'https://', 1), u]):
        try:
            q = urllib.request.Request(v, headers={'User-Agent': 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/143.0 Safari/537.36', 'Accept': 'text/html'})
            with urllib.request.urlopen(q, timeout=12) as r: return v if r.status == 200 else None
        except urllib.error.HTTPError as e:
            if e.code in (401, 403, 405, 406, 429, 503): return v   # there, but refuses scripts
        except (OSError, ValueError, ssl.SSLError): pass
    return None
def build(src, scanned, out):
    R = json.load(open(src + '/referencedata.json')); web = {o['ID']: (o.get('WebsiteURL') or '').strip() for o in R['Operators']}; title = {o['ID']: o['Title'] for o in R['Operators']}
    use = {u['ID']: 'P' if u['IsPayAtLocation'] else 'M' if u['IsMembershipRequired'] else '' for u in R['UsageTypes']}
    g = collections.defaultdict(list)
    for x in json.load(open(scanned)): g[int(x[0] * 100), int(x[1] * 100)].append(x)
    def near(y, x):
        k = int(y * 100), int(x * 100); w = 1 if y < 55 else 2
        l = [(math.hypot(q[0] - y, (q[1] - x) * math.cos(math.radians(y))) * 111195, q) for i in (-1, 0, 1) for j in range(-w, w + 1) for q in g[k[0] + i, k[1] + j]]
        return sorted(((d, q) for d, q in l if d < 150), key=lambda t: t[0])
    votes = collections.defaultdict(collections.Counter); files = {}
    for name in ('chargers.tsv', 'chargers_eu.tsv'):
        rows = files[name] = [l.rstrip('\n').split('\t') for l in open(f'{out}/{name}')]
        for r in rows:
            r += [''] * (9 - len(r)); r[9:] = [r[9] if len(r) > 9 and r[9] else 'GB']; r.append('')
            l = near(float(r[0]), float(r[1]))
            if r[5]:
                for _, q in l[:1]:
                    if q[2]: votes[r[5], r[9]][q[2]] += 1
            pay = [use.get(q[3], '') for _, q in l]; r[10] = next((p for p in pay if p), '')
    pick = {}
    for k, v in votes.items():
        word = k[0].lower().split()[0]
        # The network's own entry: most sites, and a title that shares its name
        best = [i for i, n in v.most_common() if word[:5] in title.get(i, '').lower() and web.get(i)]
        if best: pick[k] = web[best[0]]
    for n, c in {(r[5], r[9]) for rows in files.values() for r in rows if r[5]}:
        u = FIX.get((n, c)) or FIX.get((n, ''))
        if u: pick[n, c] = u
    urls = sorted(set(pick.values())); print(len(pick), 'network/country pairs,', len(urls), 'websites', flush=True)
    with cf.ThreadPoolExecutor(24) as e: ok = dict(zip(urls, e.map(alive, urls)))
    print('dead:', [u for u in urls if not ok[u]])
    with open(out + '/networks.tsv', 'w') as f:
        for (n, c), u in sorted(pick.items()):
            if ok[u]: f.write(f'{n}\t{c}\t{ok[u]}\n')
    for name, rows in files.items():
        with open(f'{out}/{name}', 'w') as f:
            for r in rows: f.write('\t'.join(r) + '\n')
        have = {k for k in pick if ok[pick[k]]}
        print(name, len(rows), 'pay on the spot', sum(r[10] == 'P' for r in rows), 'member', sum(r[10] == 'M' for r in rows), 'with website', sum((r[5], r[9]) in have for r in rows))
        print('  no website:', collections.Counter(r[5] for r in rows if (r[5], r[9]) not in have).most_common(25))
if __name__ == '__main__': {'scan': scan, 'build': build}[sys.argv[1]](*sys.argv[2:])

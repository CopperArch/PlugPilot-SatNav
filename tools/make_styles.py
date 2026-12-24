#!/usr/bin/env python3
"""Builds the day and night map styles from OpenFreeMap's Liberty style. usage: make_styles.py <liberty.json> <assets dir>"""
import copy, json, sys
src, out = sys.argv[1:3]
base = json.load(open(src))
DAY = dict(bg='#F2F4F7', home='#EAEDF2', green='#CFE8D2', wood='#C2E0C8', water='#A9D3F2', sand='#F3EBD3', area='#E8EBF0', road='#FFFFFF', case='#D5DBE4',
  major='#FFFFFF', majorCase='#BFC9D8', mway='#9FB4D1', mwayCase='#7F97B9', rail='#C6CDD8', b='#E1E5EB', b3='#DDE2EA', text='#2B3442', soft='#66717F', halo='#FFFFFF', wtext='#4A7FA8', border='#A7B0BE')
NIGHT = dict(bg='#121821', home='#151C27', green='#16291F', wood='#14261D', water='#0B2A43', sand='#262519', area='#19212D', road='#2B3647', case='#1B2431',
  major='#3B4A61', majorCase='#202B3A', mway='#5A7296', mwayCase='#2C3B52', rail='#2A3342', b='#1D2633', b3='#222D3C', text='#DCE4EF', soft='#94A1B4', halo='#0E141C', wtext='#5E9BC8', border='#46536A')
def build(c, night):
    s = copy.deepcopy(base); s['name'] = 'Plug Pilot ' + ('night' if night else 'day'); keep = []
    s['sources'].pop('ne2_shaded', None)
    for l in s['layers']:
        i, p = l['id'], l.setdefault('paint', {}); sl = l.get('source-layer', '')
        if i == 'natural_earth' or 'shield-us' in i or i == 'road_shield_us' or 'hatching' in i or i in ('road_area_pattern', 'landcover_wetland', 'building'): continue
        if i in ('poi_r20', 'poi_r7'): continue
        if i == 'poi_r1': l['filter'] = ['all', l['filter'], ['match', ['get', 'class'], ['bus', 'railway', 'rail', 'entrance', 'bicycle_parking', 'gate', 'toilets'], False, True]]
        if i == 'poi_transit': l['minzoom'] = 15
        if i == 'background': p['background-color'] = c['bg']
        elif i == 'landuse_residential': p['fill-color'] = c['home']
        elif i == 'park': p['fill-color'] = c['green']; p.pop('fill-outline-color', None); p['fill-opacity'] = 0.8
        elif i == 'park_outline': continue
        elif i == 'landcover_wood': p['fill-color'] = c['wood']; p['fill-opacity'] = 0.8
        elif i in ('landcover_grass', 'landuse_pitch', 'landuse_track', 'landuse_cemetery'): p['fill-color'] = c['green']; p['fill-opacity'] = 0.7
        elif i == 'landcover_sand': p['fill-color'] = c['sand']
        elif i == 'landcover_ice': p['fill-color'] = c['area']
        elif i in ('landuse_hospital', 'landuse_school', 'aeroway_fill'): p['fill-color'] = c['area']
        elif i.startswith('aeroway'): p['line-color'] = c['road']
        elif i.startswith('waterway_') and l['type'] == 'line' or i == 'water': p['fill-color' if i == 'water' else 'line-color'] = c['water']
        elif i == 'building-3d': p['fill-extrusion-color'] = c['b3']; p['fill-extrusion-opacity'] = 0.75; l['minzoom'] = 15
        elif sl == 'transportation' and l['type'] == 'line':
            case = 'casing' in i
            if 'rail' in i: col = c['rail']
            elif 'motorway' in i: col = c['mwayCase'] if case else c['mway']
            elif any(k in i for k in ('trunk', 'secondary')) or i.endswith(('_link', 'link_casing')): col = c['majorCase'] if case else c['major']
            else: col = c['case'] if case else c['road']
            p['line-color'] = col
            if i.startswith('tunnel') : p['line-opacity'] = 0.6
        elif i.startswith('boundary'): p['line-color'] = c['border']
        elif l['type'] == 'symbol':
            if 'shield' not in i and 'arrow' not in i:
                p['text-color'] = c['wtext'] if 'water' in i else c['soft'] if ('name' in i or 'poi' in i or 'other' in i or 'state' in i) else c['text']
                p['text-halo-color'] = c['halo']; p['text-halo-width'] = 1.4; p.pop('text-halo-blur', None)
                f = l['layout'].get('text-font')
                if f and 'Italic' in str(f): l['layout']['text-font'] = ['Noto Sans Regular']
                if i in ('label_city', 'label_town'): l['layout']['text-font'] = ['Noto Sans Bold']
        keep.append(l)
    s['layers'] = keep; s['sprite'] = 'asset://sprite/ofm'; s['glyphs'] = 'asset://fonts/{fontstack}/{range}.pbf'
    for l in keep: # only fonts for European scripts are bundled, so labels use the Latin name
        t = l.get('layout', {}).get('text-field')
        if t and 'nonlatin' in json.dumps(t): l['layout']['text-field'] = ['coalesce', ['get', 'name:latin'], ['get', 'name']]
    json.dump(s, open(f"{out}/{'night' if night else 'day'}.json", 'w'), separators=(',', ':'))
build(DAY, False); build(NIGHT, True)

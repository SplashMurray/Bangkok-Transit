#!/usr/bin/env python3
"""Build app/src/main/assets/places.bin (offline place search + the river line)
from a Protomaps/OpenStreetMap basemap covering Bangkok.

    pip install pmtiles mapbox-vector-tile
    python3 tools/build_places.py bangkok.pmtiles app/src/main/assets/places.bin

Contains information from OpenStreetMap, made available under the ODbL.
"""
import collections, gzip, math, struct, sys
import mapbox_vector_tile as mvt
from pmtiles.reader import MmapSource, Reader

BBOX = (13.45, 14.15, 100.25, 100.95)
SKIP = {'tree', 'bench', 'crossing', 'bus_stop', 'atm', 'toilets', 'parking', 'drinking_water', 'waste_basket',
        'administrative', 'fountain', 'motorcycle_parking', 'bicycle_parking', 'post_box', 'telephone', 'gate',
        'waste_disposal', 'recycling', 'shelter', 'platform', 'subway_entrance', 'viewpoint', 'swimming_pool',
        'pitch', 'garden', 'vending_machine', 'picnic_site', 'charging_station', 'playground', 'taxi', 'street_lamp', 'stop', 'halt', 'tram_stop', 'footway',
        'motorway_junction', 'surveillance', 'artwork', 'steps', 'elevator'}
MAJOR = {'mall', 'hospital', 'university', 'aerodrome', 'station', 'museum', 'attraction', 'zoo', 'stadium', 'college',
         'park', 'marketplace', 'theme_park', 'townhall', 'ferry_terminal', 'bus_station', 'school', 'embassy', 'department_store'}
KIND = {'macrohood': 'district', 'locality': 'area', 'aerodrome': 'airport', 'site': 'place', 'recreation_ground': 'park'}
RIVER = 'แม่น้ำเจ้าพระยา'


def main(src, dst):
    f = open(src, 'rb')
    r = Reader(MmapSource(f))
    z = r.header()['max_zoom']
    n = 2 ** z
    X = lambda lon: (lon + 180) / 360 * n
    Y = lambda lat: (1 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2 * n
    places, streets, river = {}, collections.defaultdict(list), []

    for x in range(int(X(BBOX[2])), int(X(BBOX[3])) + 1):
        for y in range(int(Y(BBOX[1])), int(Y(BBOX[0])) + 1):
            raw = r.get(z, x, y)
            if not raw:
                continue
            t = mvt.decode(gzip.decompress(raw) if raw[:2] == b'\x1f\x8b' else raw)

            def ll(p, ext):
                fx, fy = x + p[0] / ext, y + 1 - p[1] / ext      # decoder puts y upwards
                return math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * fy / n)))), fx / n * 360 - 180

            for layer in ('pois', 'places'):
                e = t.get(layer, {}).get('extent', 4096)
                for q in t.get(layer, {}).get('features', []):
                    p = q['properties']
                    k, th = p.get('kind', ''), p.get('name', '').strip()
                    if not th or q['geometry']['type'] != 'Point' or (layer == 'pois' and k in SKIP):
                        continue
                    la, lo = ll(q['geometry']['coordinates'], e)
                    en = (p.get('name:en') or '').strip()
                    rank = 0 if layer == 'places' else 1 if k in MAJOR else 2
                    places[(th, round(la, 3), round(lo, 3))] = (rank, la, lo, th, en, KIND.get(k, k.replace('_', ' ')))
            e = t.get('roads', {}).get('extent', 4096)
            for q in t.get('roads', {}).get('features', []):
                p = q['properties']
                th = p.get('name', '').strip()
                if not th or p.get('kind') not in ('minor_road', 'major_road', 'highway'):
                    continue
                g = q['geometry']
                c = g['coordinates'] if g['type'] == 'LineString' else max(g['coordinates'], key=len)
                streets[th].append((*ll(c[len(c) // 2], e), (p.get('name:en') or '').strip()))
            e = t.get('water', {}).get('extent', 4096)
            for q in t.get('water', {}).get('features', []):
                g = q['geometry']
                if q['properties'].get('name') == RIVER and 'LineString' in g['type']:
                    for c in [g['coordinates']] if g['type'] == 'LineString' else g['coordinates']:
                        river.append([ll(p, e) for p in c])

    # one entry per street per neighbourhood (1.5 km clusters)
    for th, pts in streets.items():
        groups = []
        for la, lo, en in sorted(pts):
            for g in groups:
                if abs(g[0][0] - la) < .014 and abs(g[0][1] - lo) < .014:
                    g.append((la, lo, en)); break
            else:
                groups.append([(la, lo, en)])
        for g in sorted(groups, key=len, reverse=True)[:6]:
            m = g[len(g) // 2]
            en = next((v[2] for v in g if v[2]), '')
            places.setdefault((th, round(m[0], 3), round(m[1], 3)), (3, m[0], m[1], th, en, 'street'))

    out = sorted(places.values(), key=lambda v: (v[0], v[3]))
    b = bytearray(struct.pack('>IH', 0x424B4B50, 1))
    def s(v):
        e = v.encode()[:60000]
        b.extend(struct.pack('>H', len(e)) + e)
    kinds = sorted({v[5] for v in out})
    b.extend(struct.pack('>H', len(kinds)))
    for k in kinds:
        s(k)
    b.extend(struct.pack('>i', len(out)))
    for rank, la, lo, th, en, k in out:
        b.extend(struct.pack('>BHii', rank, kinds.index(k), round(la * 1e6), round(lo * 1e6)))
        s(th); s('' if en == th else en)
    b.extend(struct.pack('>i', len(river)))
    for l in river:
        b.extend(struct.pack('>H', len(l)))
        for la, lo in l:
            b.extend(struct.pack('>ii', round(la * 1e6), round(lo * 1e6)))
    open(dst, 'wb').write(b)
    print(len(out), 'places', len(b) / 1e6, 'MB; river segments', len(river))
    print(collections.Counter(v[0] for v in out), collections.Counter(v[5] for v in out).most_common(40))
    la = [p[0] for l in river for p in l]
    print('river from', min(la), 'to', max(la))


main(*sys.argv[1:3])

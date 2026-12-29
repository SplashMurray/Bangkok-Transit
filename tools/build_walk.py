#!/usr/bin/env python3
"""Build app/src/main/assets/walk.bin: every street and path in Bangkok that can be walked.

    osmium extract -b 100.25,13.45,100.95,14.15 thailand-latest.osm.pbf -o bkk.osm.pbf
    python3 tools/build_walk.py bkk.osm.pbf app/src/main/assets/network.bin app/src/main/assets/walk.bin

Needs `pip install osmium`. Contains information from OpenStreetMap, made available under the ODbL.
The layout is columns of big-endian numbers, read by core/WalkGraph.kt.
"""
import array, collections, math, struct, sys
import osmium

MAJOR, STREET, SERVICE, PATH, STEPS, BRIDGE, CROSSING, UNDERPASS = range(8)
PRIVATE = 8
KIND = {**dict.fromkeys(['trunk', 'trunk_link', 'primary', 'primary_link', 'secondary', 'secondary_link'], MAJOR),
        **dict.fromkeys(['tertiary', 'tertiary_link', 'residential', 'unclassified', 'living_street', 'road'], STREET),
        'service': SERVICE, 'steps': STEPS,
        **dict.fromkeys(['footway', 'path', 'pedestrian', 'cycleway', 'track', 'corridor', 'bridleway'], PATH)}
YES = {'yes', 'designated', 'permissive', 'official', 'customers', 'destination'}
KX = 111195 * math.cos(math.radians(13.78))


def metres(a, b):
    return math.hypot((a[0] - b[0]) * 111195, (a[1] - b[1]) * KX)


def classify(t):
    """Kind of a way, or None if nobody should be sent along it."""
    h = t.get('highway')
    k = KIND.get(h)
    foot = t.get('foot')
    if k is None or foot in ('no', 'use_sidepath') and h != 'steps' or t.get('motorroad') == 'yes' or t.get('area') == 'yes':
        return None
    if h == 'cycleway' and foot not in YES and t.get('segregated') is None:
        return None
    if k in (PATH, STEPS):
        lvl = t.get('layer', '0')
        if t.get('bridge') not in (None, 'no') or (lvl.isdigit() and int(lvl) > 0):
            k = BRIDGE
        elif t.get('tunnel') not in (None, 'no', 'building_passage') or lvl.startswith('-'):
            k = UNDERPASS
        elif t.get('footway') == 'crossing' or t.get('path') == 'crossing':
            k = CROSSING
    if foot not in YES and t.get('access') in ('no', 'private'):
        k |= PRIVATE
    return k


class Reader(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
        self.ways, self.doors = [], []

    def node(self, n):
        t = n.tags
        if t.get('railway') in ('subway_entrance', 'train_station_entrance') and t.get('access') not in ('no', 'private'):
            self.doors.append((n.location.lat, n.location.lon, t.get('ref') or '', t.get('name:en') or t.get('name') or ''))

    def way(self, w):
        t = w.tags
        if 'highway' not in t:
            return
        k = classify(t)
        if k is None:
            return
        pts = [(n.ref, n.location.lat, n.location.lon) for n in w.nodes if n.location.valid()]
        if len(pts) > 1:
            self.ways.append((k, t.get('name') or '', t.get('name:en') or '', t.get('footway') == 'sidewalk', pts))


def simplify(p, tol=2.0):
    if len(p) < 3:
        return p
    keep, stack = {0, len(p) - 1}, [(0, len(p) - 1)]
    while stack:
        a, b = stack.pop()
        ax, ay = p[a][1] * KX, p[a][0] * 111195
        dx, dy = p[b][1] * KX - ax, p[b][0] * 111195 - ay
        L, best, bi = dx * dx + dy * dy, tol * tol, -1
        for i in range(a + 1, b):
            x, y = p[i][1] * KX - ax, p[i][0] * 111195 - ay
            u = max(0., min(1., (x * dx + y * dy) / L)) if L else 0.
            d = (x - u * dx) ** 2 + (y - u * dy) ** 2
            if d > best:
                best, bi = d, i
        if bi >= 0:
            keep.add(bi)
            stack += [(a, bi), (bi, b)]
    return [p[i] for i in sorted(keep)]


def stops(path):
    """Stop positions from network.bin."""
    b = open(path, 'rb').read()
    p = 6
    def text():
        nonlocal p
        p += 2 + struct.unpack_from('>H', b, p)[0]
    text(); text()
    n, = struct.unpack_from('>H', b, p); p += 2
    for _ in range(n):
        p += 9
        p += 2 + 5 * struct.unpack_from('>H', b, p)[0]
    n, = struct.unpack_from('>i', b, p); p += 4
    for _ in range(n):
        yield tuple(v / 1e6 for v in struct.unpack_from('>ii', b, p))
        p += 9
        text(); text()


def main(src, net, dst):
    r = Reader()
    r.apply_file(src, locations=True)
    print(len(r.ways), 'walkable ways,', len(r.doors), 'station entrances')

    # only keep what is within about 2 km of a stop
    cell = lambda a, b: (int(a / .02), int(b / .02))
    near = {(i + x, j + y) for i, j in {cell(*s) for s in stops(net)} for x in (-1, 0, 1) for y in (-1, 0, 1)}
    ways = [w for w in r.ways if any(cell(p[1], p[2]) in near for p in w[4])]

    # pavements rarely carry a name: borrow that of the road they run beside
    grid = collections.defaultdict(list)
    for k, th, en, side, pts in ways:
        if th and k in (MAJOR, STREET):
            for a, b in zip(pts, pts[1:]):
                n = max(1, int(metres(a[1:], b[1:]) / 20))
                for i in range(n + 1):
                    la, lo = a[1] + (b[1] - a[1]) * i / n, a[2] + (b[2] - a[2]) * i / n
                    grid[(int(la / .0004), int(lo / .0004))].append((la, lo, th, en))
    named = 0
    for i, (k, th, en, side, pts) in enumerate(ways):
        if side and not th:
            m = pts[len(pts) // 2][1:]
            c = (int(m[0] / .0004), int(m[1] / .0004))
            best = min(((metres(m, q), q[2], q[3]) for x in (-1, 0, 1) for y in (-1, 0, 1) for q in grid[(c[0] + x, c[1] + y)]), default=None)
            if best and best[0] < 30:
                ways[i] = (k, best[1], best[2], side, pts); named += 1

    # split ways into edges at junctions
    uses = collections.Counter()
    for w in ways:
        for p in w[4]:
            uses[p[0]] += 1
        uses[w[4][0][0]] += 1
        uses[w[4][-1][0]] += 1
    edges, pos = [], {}
    for k, th, en, side, pts in ways:
        a = 0
        for i in range(1, len(pts)):
            if uses[pts[i][0]] > 1 or i == len(pts) - 1:
                seg = pts[a:i + 1]
                a = i
                g = [p[1:] for p in seg]
                length = sum(metres(x, y) for x, y in zip(g, g[1:]))
                if seg[0][0] == seg[-1][0] or length < .05:
                    if length >= .05:      # a loop: harmless to leave out
                        pass
                    continue
                pos[seg[0][0]], pos[seg[-1][0]] = g[0], g[-1]
                edges.append((seg[0][0], seg[-1][0], k, th, en, length, simplify(g)))

    # drop fragments cut off from the rest of the city, which would trap a journey
    parent = {n: n for n in pos}
    def find(x):
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x
    for e in edges:
        a, b = find(e[0]), find(e[1])
        if a != b:
            parent[a] = b
    size = collections.Counter(find(n) for n in pos)
    before = len(edges)
    edges = [e for e in edges if size[find(e[0])] >= 400]
    print('components kept:', [v for v in size.values() if v >= 400], 'edges dropped:', before - len(edges))

    # order nodes by place, so neighbours sit close together (smaller file, faster search)
    ids = sorted({n for e in edges for n in e[:2]}, key=lambda n: (int(pos[n][0] / .005), pos[n][1]))
    ix = {n: i for i, n in enumerate(ids)}
    edges.sort(key=lambda e: (ix[e[0]], ix[e[1]]))
    names = {('', ''): 0}
    col = {c: array.array('i') for c in ('lat', 'lon', 'a', 'b', 'name', 'len', 'g')}
    kinds, geom = bytearray(), array.array('h')
    for n in ids:
        col['lat'].append(round(pos[n][0] * 1e6)); col['lon'].append(round(pos[n][1] * 1e6))
    for a, b, k, th, en, length, g in edges:
        col['a'].append(ix[a]); col['b'].append(ix[b])
        col['name'].append(names.setdefault((th, en or th), len(names)))
        col['len'].append(round(length * 10)); col['g'].append(len(geom))
        kinds.append(k)
        # the bends between the two ends, as steps of a millionth of a degree
        la, lo = round(g[0][0] * 1e6), round(g[0][1] * 1e6)
        for p in g[1:-1]:
            y, x = round(p[0] * 1e6), round(p[1] * 1e6)
            while (la, lo) != (y, x):
                dy, dx = max(-32000, min(32000, y - la)), max(-32000, min(32000, x - lo))
                geom.extend((dy, dx)); la += dy; lo += dx
    col['g'].append(len(geom))

    b = bytearray(struct.pack('>IHiiii', 0x424B4B57, 1, len(ids), len(edges), len(geom), len(names)))
    if len(b) % 4: b += bytes(4 - len(b) % 4)
    for c in ('lat', 'lon', 'a', 'b', 'name', 'len', 'g'):
        if sys.byteorder == 'little': col[c].byteswap()
        b += col[c].tobytes()
    if sys.byteorder == 'little': geom.byteswap()
    b += geom.tobytes() + kinds
    def s(v):
        e = v.encode()
        b.extend(struct.pack('>H', len(e)) + e)
    for th, en in names:
        s(th); s('' if en == th else en)
    b.extend(struct.pack('>i', len(r.doors)))
    for la, lo, ref, name in r.doors:
        b.extend(struct.pack('>ii', round(la * 1e6), round(lo * 1e6))); s(ref); s(name)
    open(dst, 'wb').write(b)
    c = collections.Counter()
    for e in edges: c[e[2]] += e[5] / 1000
    print(f'{len(ids)} junctions, {len(edges)} edges, {len(geom) // 2} bends, {len(names)} names, {len(b) / 1e6:.1f} MB; {named} pavements named')
    print('km by kind:', {k: round(v) for k, v in sorted(c.items())})
    print('entrances with a number:', sum(bool(d[2]) for d in r.doors), r.doors[:6])
    if len(edges) < 100_000:
        sys.exit('Too few streets: refusing it')


if __name__ == '__main__':
    main(*sys.argv[1:4])

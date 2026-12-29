#!/usr/bin/env python3
"""Turn the Namtang GTFS feed into app/src/main/assets/network.bin.

    python3 tools/build_network.py namtang-gtfs.zip app/src/main/assets/network.bin

Standard library only. The feed is published by Thailand's Office of Transport
and Traffic Policy and Planning (OTP). The binary layout is documented in
core/Network.kt, which reads it.
"""
import collections, csv, datetime, io, math, os, re, struct, sys, zipfile

BBOX = (13.40, 14.20, 100.20, 100.95)          # lat min/max, lon min/max
MODES = ['metro', 'train', 'bus', 'van', 'minibus', 'suburban', 'boat']
MAGIC, VERSION = 0x424B4B54, 1                 # "BKKT"
COLORS = {'metro': '2E7D32', 'train': '8D6E63', 'bus': '1565C0', 'van': 'AD1457',
          'minibus': '00897B', 'suburban': '6A1B9A', 'boat': '0277BD'}

STATIONS = {'วัดพระศรีมหาธาตุ': 'Wat Phra Sri Mahathat'}


def opener(src):
    if os.path.isdir(src):
        return lambda n: open(os.path.join(src, n), encoding='utf-8-sig', newline='')
    z = zipfile.ZipFile(src)
    names = {os.path.basename(n): n for n in z.namelist()}
    return lambda n: io.TextIOWrapper(z.open(names[n]), encoding='utf-8-sig', newline='')


def secs(t):
    h, m, s = (int(x) for x in t.split(':'))
    return h * 3600 + m * 60 + s


def split(s):
    """Feed names look like 'Thai;English'."""
    th, _, en = (s or '').partition(';')
    # some names start with a stray Thai tone or vowel mark
    f = lambda v: re.sub('^[\u0e31\u0e34-\u0e3a\u0e47-\u0e4e]+', '', ' '.join(v.split()))
    th, en = f(th), f(en)
    return th, '' if en == '-' else en


def metres(a, b):
    k = math.cos(math.radians((a[0] + b[0]) / 2))
    return math.hypot((a[0] - b[0]) * 111195, (a[1] - b[1]) * 111195 * k)


def classify(r):
    t = r['route_type']
    if t == '4':
        return 'boat'
    if t in ('0', '1', '5', '12'):
        return 'metro'
    if t == '2':
        return 'train' if r['agency_id'].upper() == 'SRT' else 'metro'
    d = r['route_desc'] + ' ' + r['route_long_name']
    if 'รถตู้' in r['route_desc'] or 'Van' in r['route_desc']:
        return 'van'
    if re.search(r'ในซอย|City Mini ?Bus|สองแถว|songt', d, re.I):
        return 'minibus'
    if 'ปริมณฑล' in r['route_desc'] or 'Provincial' in r['route_desc']:
        return 'suburban'
    return 'bus'


def simplify(p, tol=8.0):
    """Douglas-Peucker on [(lat, lon)], tolerance in metres. Returns kept indexes."""
    if len(p) < 3:
        return list(range(len(p)))
    k = math.cos(math.radians(p[0][0])) * 111195
    xy = [(b * k, a * 111195) for a, b in p]
    keep, stack = {0, len(p) - 1}, [(0, len(p) - 1)]
    while stack:
        a, b = stack.pop()
        if b - a < 2:
            continue
        (ax, ay), (bx, by) = xy[a], xy[b]
        dx, dy = bx - ax, by - ay
        L = dx * dx + dy * dy
        best, bi = tol * tol, -1
        for i in range(a + 1, b):
            x, y = xy[i][0] - ax, xy[i][1] - ay
            u = max(0.0, min(1.0, (x * dx + y * dy) / L)) if L else 0.0
            d = (x - u * dx) ** 2 + (y - u * dy) ** 2
            if d > best:
                best, bi = d, i
        if bi >= 0:
            keep.add(bi)
            stack += [(a, bi), (bi, b)]
    return sorted(keep)


class Out:
    def __init__(self):
        self.b = bytearray()

    def u8(self, v): self.b += struct.pack('>B', v)
    def u16(self, v): self.b += struct.pack('>H', v)
    def i32(self, v): self.b += struct.pack('>i', v)

    def s(self, v):
        e = v.encode()
        self.u16(len(e))
        self.b += e


def main(src, dst):
    o = opener(src)

    def rows(n):
        with o(n) as f:
            yield from csv.DictReader(f)

    info = next(rows('feed_info.txt'), {})
    agencies = {a['agency_id']: split(a['agency_name']) for a in rows('agency.txt')}
    routes = {r['route_id']: r for r in rows('routes.txt')}
    stops = {}
    for s in rows('stops.txt'):
        try:
            stops[s['stop_id']] = (float(s['stop_lat']), float(s['stop_lon']), *split(s['stop_name']))
        except ValueError:
            pass
    trips = {t['trip_id']: t for t in rows('trips.txt')}

    # --- calendars. The feed is re-issued yearly, so a range that touches the edge
    # of the whole feed is treated as open-ended and old copies keep working.
    cal = list(rows('calendar.txt'))
    lo, hi = min(c['start_date'] for c in cal), max(c['end_date'] for c in cal)
    days = ('monday', 'tuesday', 'wednesday', 'thursday', 'friday', 'saturday', 'sunday')
    services = {c['service_id']: dict(
        mask=sum((c[d] == '1') << i for i, d in enumerate(days)),
        start=0 if c['start_date'] == lo else int(c['start_date']),
        end=99999999 if c['end_date'] == hi else int(c['end_date']), exc=[]) for c in cal}
    for e in rows('calendar_dates.txt'):
        sv = services.setdefault(e['service_id'], dict(mask=0, start=0, end=0, exc=[]))
        sv['exc'].append((int(e['date']), 1 if e['exception_type'] == '1' else 0))
    svc_ix = {k: i for i, k in enumerate(services)}

    freq = collections.defaultdict(list)
    for f in rows('frequencies.txt'):
        freq[f['trip_id']].append((secs(f['start_time']), secs(f['end_time']), int(f['headway_secs'])))
    seq = collections.defaultdict(list)
    for st in rows('stop_times.txt'):
        if st['trip_id'] in trips and st['stop_id'] in stops and st['arrival_time']:
            seq[st['trip_id']].append((int(st['stop_sequence']), st['stop_id'],
                                       secs(st['arrival_time']), secs(st['departure_time'] or st['arrival_time'])))

    def inside(sid):
        a, b = stops[sid][:2]
        return BBOX[0] <= a <= BBOX[1] and BBOX[2] <= b <= BBOX[3]

    # --- group trips into patterns (same route, same stops)
    patterns, log = {}, collections.Counter()
    for tid, q in seq.items():
        t = trips[tid]
        r = routes.get(t['route_id'])
        if not r:
            continue
        q.sort()
        mode = classify(r)
        q = [x for x in q if inside(x[1])] if mode == 'train' else q
        share = sum(inside(x[1]) for x in q) / len(q) if q else 0
        if len(q) < 2 or share < 0.7:
            log['trips outside the Bangkok area'] += 1
            continue
        # drop repeats of the same stop, and force times to run forwards
        c, prev = [], -1
        for _, sid, a, d in q:
            if c and c[-1][0] == sid:
                continue
            a = max(a, prev)
            d = max(a, d)
            prev = d
            c.append((sid, a, d))
        if len(c) < 2:
            continue
        # physically impossible running times: hold road vehicles to 40 km/h
        # in a straight line (about 50 on the road), others to 130
        cap = (130 if mode in ('metro', 'train', 'boat') else 40) / 3.6
        fixed, shift = [c[0]], 0
        for p, n in zip(c, c[1:]):
            need = metres(stops[p[0]], stops[n[0]]) / cap
            ride = n[1] - p[2]
            if ride < need:
                shift += math.ceil(need - ride)
            fixed.append((n[0], n[1] + shift, n[2] + shift))
        log['trips with impossible speeds slowed'] += shift > 60
        base = fixed[0][2]
        win = freq.get(tid)
        if win:
            win = [(s, e, h) if h > 0 else (s, s, 0) for s, e, h in sorted(set(win))]
        else:
            win = [(base, base, 0)]
        off = [(max(0, a - base), max(0, d - base)) for _, a, d in fixed]
        key = (t['route_id'], tuple(x[0] for x in fixed))
        p = patterns.setdefault(key, dict(route=t['route_id'], stops=key[1], mode=mode, trips=[],
                                          shape=t.get('shape_id', ''), head=split(t['trip_headsign'])))
        p['trips'].append((svc_ix[t['service_id']], off, win))

    used_shapes = {p['shape'] for p in patterns.values()}
    shapes = collections.defaultdict(list)
    for s in rows('shapes.txt'):
        if s['shape_id'] in used_shapes:
            shapes[s['shape_id']].append((int(s['shape_pt_sequence']), float(s['shape_pt_lat']), float(s['shape_pt_lon'])))

    # --- names for unmarked stops: "near <closest named stop>"
    blank = lambda s: s[2] in ('', 'จุดขึ้นลง') or s[3].lower() == 'visual stop'
    used = sorted({s for p in patterns.values() for s in p['stops']})
    grid = collections.defaultdict(list)
    cell = lambda s: (int(s[0] / .004), int(s[1] / .004))
    for sid in used:
        if not blank(stops[sid]):
            grid[cell(stops[sid])].append(sid)
    names, unmarked, bare = {}, set(), []
    for sid in used:
        s = stops[sid]
        if not blank(s):
            th, en = s[2], s[3] or s[2]
            if en.upper() in ('MRT', 'BTS', 'ARL', 'SRT'):      # English name left unfinished in the feed
                bare.append(th)
                en = STATIONS.get(th.split(' ', 1)[-1].split('(')[0].strip(), th)
                en = en if en == th else s[3].upper() + ' ' + en
            names[sid] = (th, en)
            continue
        unmarked.add(sid)
        cx, cy = cell(s)
        near = [(metres(s, stops[n]), n) for i in (-1, 0, 1) for j in (-1, 0, 1) for n in grid[(cx + i, cy + j)]]
        d, n = min(near, default=(9e9, None))
        names[sid] = ('ใกล้ ' + stops[n][2], 'Near ' + (stops[n][3] or stops[n][2])) if d < 450 else ('จุดขึ้นลง', 'Unmarked stop')

    # --- write
    six = {s: i for i, s in enumerate(used)}
    rids = sorted({p['route'] for p in patterns.values()}, key=lambda x: (len(x), x))
    rix = {r: i for i, r in enumerate(rids)}
    w = Out()
    w.i32(MAGIC); w.u16(VERSION)
    w.s(info.get('feed_version', '')); w.s(datetime.date.today().isoformat())
    w.u16(len(services))
    for sv in services.values():
        w.u8(sv['mask']); w.i32(sv['start']); w.i32(sv['end']); w.u16(len(sv['exc']))
        for d, add in sv['exc']:
            w.i32(d); w.u8(add)
    w.i32(len(used))
    for sid in used:
        a, b = stops[sid][:2]
        w.i32(round(a * 1e6)); w.i32(round(b * 1e6)); w.u8(sid in unmarked)
        w.s(names[sid][0]); w.s(names[sid][1])
    w.i32(len(rids))
    for rid in rids:
        r = routes[rid]
        m = classify(r)
        c = (r.get('route_color') or '').strip().lstrip('#')
        c = c if re.fullmatch('[0-9A-Fa-f]{6}', c) else COLORS[m]
        th, en = split(r['route_long_name'])
        ag = agencies.get(r['agency_id'], ('', ''))
        sth, sen = split(r['route_short_name'])
        w.u8(MODES.index(m)); w.i32(int(c, 16)); w.s(sen or sth); w.s(th); w.s(en or th); w.s(ag[1] or ag[0])
    w.i32(len(patterns))
    npts = 0
    for (rid, sids), p in sorted(patterns.items(), key=lambda kv: (rix[kv[0][0]], kv[0][1])):
        w.i32(rix[rid]); w.s(p['head'][0]); w.s(p['head'][1] or p['head'][0])
        w.u16(len(sids))
        for s in sids:
            w.u16(six[s])
        # merge identical trips (same running times) so services share one block
        w.u16(len(p['trips']))
        for sv, off, win in p['trips']:
            w.u8(sv); w.u16(len(win))
            for s, e, h in win:
                w.i32(s); w.i32(e); w.u16(min(h, 65535))
            for a, d in off:
                w.i32(a); w.u8(min(255, d - a))
        # shape, with the index of the shape point nearest each stop
        pts = [(a, b) for _, a, b in sorted(shapes.get(p['shape'], []))]
        pts = [x for i, x in enumerate(pts) if i == 0 or x != pts[i - 1]]
        if len(pts) >= 2:
            keep = simplify(pts)
            pts = [pts[i] for i in keep]
        # reject shapes that do not pass near the stops
        if len(pts) < 2 or max(min(metres(stops[s], q) for q in (pts[0], pts[-1])) for s in (sids[0], sids[-1])) > 600:
            log['patterns drawn stop to stop'] += 1
            pts = [stops[s][:2] for s in sids]
        npts += len(pts)
        w.u16(len(pts))
        for a, b in pts:
            w.i32(round(a * 1e6)); w.i32(round(b * 1e6))
    with open(dst, 'wb') as f:
        f.write(w.b)

    print(f"feed {info.get('feed_version')}: {len(used)} stops, {len(rids)} routes, {len(patterns)} patterns, "
          f"{npts} shape points, {len(w.b) / 1e6:.1f} MB")
    print('routes by mode:', dict(collections.Counter(classify(routes[r]) for r in rids)))
    print('station names completed:', bare)
    print('route types/agencies/descriptions:')
    for k, v in collections.Counter((routes[r]['route_type'], agencies.get(routes[r]['agency_id'], ('', '?'))[1][:44],
                                     split(routes[r]['route_desc'])[1][:44] if routes[r]['route_type'] == '3' else routes[r]['route_short_name'][:30])
                                    for r in rids).most_common(60):
        print('  ', v, k)
    for k, v in log.items():
        print(' ', k + ':', v)
    if len(used) >= 65536 or len(rids) < 500 or len(patterns) < 1000:
        sys.exit('Feed looks wrong: refusing it')


if __name__ == '__main__':
    main(*sys.argv[1:3])

"""Israeli supermarket prices from the official price-transparency files every chain must publish by law."""
import concurrent.futures as cf, gzip, html, io, re, time, urllib.request
import xml.etree.ElementTree as ET

UA = {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"}
CACHE, TTL, DOWN = {}, 6 * 3600, {}


def _get(url, data=None, opener=None, timeout=20, tries=2):
    for k in range(tries):
        try:
            req = urllib.request.Request(url, data=data, headers=UA)
            with (opener.open if opener else urllib.request.urlopen)(req, timeout=timeout) as r:
                return r.read()
        except Exception:
            if k == tries - 1:
                raise


def _parse(blob):
    """-> [(code, name, price, unit price, unit)], streaming so memory stays small"""
    raw = gzip.GzipFile(fileobj=io.BytesIO(blob)) if blob[:2] == b"\x1f\x8b" else io.BytesIO(blob)
    out, root = [], None
    for ev, el in ET.iterparse(raw, events=("start", "end")):
        if root is None:
            root = el
        if ev == "end" and el.tag.lower() in ("item", "product"):
            d = {c.tag.lower(): (c.text or "").strip() for c in el}
            name = d.get("itemname") or d.get("itemnm") or d.get("manufactureitemdescription") or d.get("manufactureritemdescription") or ""
            try:
                price = float(d.get("itemprice") or 0)
            except ValueError:
                price = 0
            if name and price > 0:
                out.append((d.get("itemcode", "").lstrip("0"), re.sub(r"\s+", " ", name), price, d.get("unitofmeasureprice", ""), d.get("unitofmeasure") or d.get("unitqty", "")))
            el.clear()
            if len(root) and root[-1].tag.lower() in ("items", "products"):
                root[-1].clear()
    return out


def _branch(options, city):
    """options: [(id, name)] -> the city's branch, else an online branch, else the first"""
    for w in ([city] if city else []) + ["אונליין", "אינטרנט", "ONLINE"]:
        for i, n in options:
            if w and w.lower() in n.lower():
                return i, n
    return options[0]


def shufersal(city):
    base = "https://prices.shufersal.co.il"
    h = _get(base + "/").decode("utf-8", "ignore")
    opts = [(i, html.unescape(n).strip()) for i, n in re.findall(r'<option[^>]*value="(\d+)"[^>]*>\s*(\d+ - [^<]+)<', h)]
    sid, name = _branch(opts, city)
    t = _get("%s/FileObject/UpdateCategory?catID=2&storeId=%s" % (base, sid)).decode("utf-8", "ignore")
    return name, _get(html.unescape(re.search(r'href="(https:[^"]+PriceFull[^"]+)"', t, re.I).group(1)))


def carrefour(city):
    base = "https://prices.carrefour.co.il"
    h = _get(base + "/", timeout=9, tries=2).decode("utf-8", "ignore")
    opts = [(m[0], html.unescape(m[1]).strip()) for m in re.findall(r'<option[^>]*value="(\d{1,4})"[^>]*>([^<]+)<', h)]
    day = re.search(r"const path = '(\d+)'", h).group(1)
    files = {f.split("-")[2]: f for f in re.findall(r"PriceFull\d+-\d+-\d+-\d+-\d+\.gz", h)}
    opts = [(i.zfill(3), n) for i, n in opts if i.zfill(3) in files] or [(i, i) for i in files]
    sid, name = _branch(opts, city)
    return name, _get("%s/%s/%s" % (base, day, files[sid]), timeout=25)


CHAINS = {"שופרסל": shufersal, "קרפור": carrefour}


def load(chain, city):
    k = (chain, city)
    c = CACHE.get(k)
    if c and time.time() - c[0] < TTL:
        return c[1], c[2]
    if time.time() - DOWN.get(chain, 0) < 1800:                 # just failed: do not make the user wait for it again
        raise RuntimeError('unreachable')
    try:
        name, blob = CHAINS[chain](city)
    except Exception:
        DOWN[chain] = time.time()
        raise
    items = _parse(blob)
    if len(CACHE) > 8:
        CACHE.pop(next(iter(CACHE)))
    CACHE[k] = (time.time(), name, items)
    return name, items


UNITS = {"גרם", "גר", "ג", "ליטר", "ל", "מל", "יח", "יחידות", "יחידה", "קג", "קילו", "של", "עם"}


def _n(s):
    s = re.sub(r"[\"'״׳`]", "", s.lower())
    s = re.sub(r"(?<=\d)(?=[א-ת])|(?<=[א-ת])(?=\d)", " ", s)          # "500גרם" -> "500 גרם"
    return re.sub(r"[^\w%.]+", " ", s).split()


def _hit(words, name):
    toks = _n(name)
    if not words or not all(any(t == w or (len(w) > 2 and not w[0].isdigit() and t.startswith(w)) for t in toks) for w in words):
        return 0
    return 3 if toks and toks[0].startswith(words[0]) else 1


def _words(q):
    w = [x for x in _n(q) if x not in UNITS]
    return [x for x in w if x != "1"] or w


def compare(items, city=""):
    out, errors, stores = [], {}, {}
    with cf.ThreadPoolExecutor(3) as ex:
        fut = {c: ex.submit(load, c, city) for c in CHAINS}
        for c, f in fut.items():
            try:
                stores[c] = f.result(timeout=70)
            except Exception as e:
                errors[c] = str(e)[:100] or type(e).__name__
    for q in items[:25]:
        w, found = _words(str(q)), {}
        while len(w) > 1 and not any(_hit(w, x[1]) for _, lst in stores.values() for x in lst):
            w = w[:-1]                                             # nothing fits: loosen from the end ("... 500" goes first)
        for c, (_, lst) in stores.items():
            for code, name, price, up, unit in lst:
                s = (4 if str(q).strip().lstrip("0") == code else 0) or (_hit(w, name) if w else 0)
                if s:
                    e = found.setdefault(code if len(code) > 6 else c + code, {"barcode": code, "name": name, "score": 0, "prices": {}, "unit": (up + " / " + unit) if up else ""})
                    e["prices"][c] = price
                    e["score"] = max(e["score"], s)
        for e in found.values():                                   # same barcode in the other chains, even under another name
            if len(e["barcode"]) > 6:
                for c, (_, lst) in stores.items():
                    if c not in e["prices"]:
                        p = next((x[2] for x in lst if x[0] == e["barcode"]), None)
                        if p:
                            e["prices"][c] = p
        best = sorted(found.values(), key=lambda e: (-len(e["prices"]), -e["score"], min(e["prices"].values())))[:8]
        out.append({"query": q, "matches": best})
    return {"items": out, "branches": {c: v[0] for c, v in stores.items()}, "errors": errors}


if __name__ == "__main__":
    t = time.time()
    r = compare(["חלב 3% 1 ליטר", "ביצים L", "במבה 80 גרם", "פסטה ברילה 500 גרם", "קוטג' 5% 250 גרם", "אורז בסמטי 1 ק״ג", "שמן זית"])
    print("%.1fs" % (time.time() - t), r["branches"], r["errors"], {c: len(v[2]) for c, v in CACHE.items()})
    for i in r["items"]:
        print("\n#", i["query"])
        for m in i["matches"][:4]:
            print("  ", m["barcode"], m["name"], m["prices"])

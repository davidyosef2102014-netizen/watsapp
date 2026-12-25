"""
BIRGSOL Cloud Browser — a real Chromium in the cloud (Hugging Face Space),
driven by the BIRGSOL agent as a FALLBACK when the Chrome extension isn't available.

It mirrors the extension's model: every call returns a `fields` list where each
interactive element has a numeric [ref], so the existing agent BRAIN works unchanged.

Endpoints (all JSON):
  GET  /           -> health
  POST /session    -> {}                         -> {id}
  POST /goto       -> {id,url}                    -> look()
  POST /look       -> {id}                        -> look()
  POST /act        -> {id,action,ref,text,dir,key}-> look()   (action: click|type|select|scroll|key|hover|drag|back)
  POST /read       -> {id}                        -> {text,url,title}
  POST /prices     -> {items:[...],city}          -> official supermarket prices, matched by barcode
  POST /close      -> {id}                        -> {ok}

look() = {ok, fields:[{ref,kind,label,value?,checked?}], screenshot, url, title, text}
`screenshot` is a JPEG data-URL of the current 1280x800 viewport.
"""
import re
import base64
import time
import uuid
from typing import Optional

from fastapi import FastAPI, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel
from starlette.concurrency import run_in_threadpool
from playwright.async_api import async_playwright

app = FastAPI(title="BIRGSOL Cloud Browser")
app.add_middleware(
    CORSMiddleware, allow_origins=["*"], allow_methods=["*"], allow_headers=["*"]
)

_UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
       "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")

_pw = None
_browser = None
SESSIONS = {}            # id -> {"page","context","ts"}
SESSION_TTL = 600
MAX_SESSIONS = 6
VIEWPORT = {"width": 1280, "height": 800}

# Injected in the page: tag every visible interactive element with data-bref="N"
# and return the fields list the agent brain understands.
_LOOK_JS = r"""
() => {
  document.querySelectorAll('[data-bref]').forEach(e => e.removeAttribute('data-bref'));
  const sel = 'a[href],button,input,textarea,select,[role=button],[role=link],' +
              '[role=checkbox],[role=tab],[role=menuitem],[onclick],' +
              '[contenteditable=""],[contenteditable=true]';
  const els = Array.from(document.querySelectorAll(sel));
  // also plain elements the site made clickable (cursor:pointer): sizes, colours, menus. Time-boxed so heavy pages stay fast.
  const T0 = performance.now(), extra = [], own = new Set(els);
  const w = document.createTreeWalker(document.body || document.documentElement, NodeFilter.SHOW_ELEMENT);
  for (let e = w.nextNode(), k = 0; e; e = w.nextNode()) {
    if (++k % 50 === 0 && performance.now() - T0 > 400) break;
    if (own.has(e) || !e.offsetParent && e.tagName !== 'BODY') continue;
    const r = e.getBoundingClientRect();
    if (r.bottom < 0 || r.top > innerHeight || r.width < 4 || r.height < 4) continue;
    if (getComputedStyle(e).cursor !== 'pointer' || !e.parentElement || getComputedStyle(e.parentElement).cursor === 'pointer') continue;
    if (e.closest('a[href],button,[role=button],label')) continue;
    extra.push(e);
  }
  if (extra.length) { els.push(...extra.slice(0, 40)); els.sort((a, b) => a.compareDocumentPosition(b) & 4 ? -1 : 1); }
  const vh = innerHeight, vw = innerWidth, fields = [];
  let n = 0;
  for (const el of els) {
    const r = el.getBoundingClientRect();
    if (r.width < 4 || r.height < 4) continue;
    if (r.bottom < 0 || r.top > vh || r.right < 0 || r.left > vw) continue;
    const st = getComputedStyle(el);
    if (st.visibility === 'hidden' || st.display === 'none' || +st.opacity === 0) continue;
    // covered by a pop-up or another layer -> a person could not click it now, so do not offer it
    const cx = Math.min(Math.max((Math.max(r.left, 0) + Math.min(r.right, vw)) / 2, 1), vw - 2), cy = Math.min(Math.max((Math.max(r.top, 0) + Math.min(r.bottom, vh)) / 2, 1), vh - 2);
    const top = document.elementFromPoint(cx, cy);
    if (top && top !== el && !el.contains(top) && !top.contains(el) && !(el.labels && [...el.labels].some(l => l.contains(top)))) continue;
    n++;
    el.setAttribute('data-bref', String(n));
    const tag = el.tagName.toLowerCase();
    let kind = tag;
    if (tag === 'a') kind = 'link';
    else if (tag === 'button' || el.getAttribute('role') === 'button') kind = 'button';
    else if (tag === 'input') kind = (el.type || 'text');
    else if (tag === 'textarea') kind = 'textbox';
    else if (tag === 'select') kind = 'select';
    const vis = (el.innerText || '').trim(), aria = el.getAttribute('aria-label') || '';
    const label = ((vis.length < 4 && aria.length > vis.length ? aria : vis) || el.value || el.getAttribute('aria-label') ||
                   el.getAttribute('placeholder') || el.getAttribute('title') ||
                   el.name || '').trim().replace(/\s+/g, ' ').slice(0, 80);
    const f = { ref: n, kind: kind, label: label };
    if (kind === 'button' && label.length < 14 && /^(\+|-|הוספה|הוסף|הפחתת|add)/i.test(label)) {
      for (let p = el.parentElement, k = 0; p && k < 6; p = p.parentElement, k++) {
        const t = (p.innerText || '').trim().replace(/\s+/g, ' ');
        if (t.length > label.length + 12) { if (t.length < 220) f.label = label + ' [' + t.slice(0, 90) + ']'; break; }
      }
    }
    if (tag === 'input' || tag === 'textarea' || tag === 'select') f.value = (el.value || '').slice(0, 80);
    if (el.type === 'checkbox' || el.type === 'radio') f.checked = !!el.checked;
    fields.push(f);
    if (n >= 90) break;
  }
  return { fields: fields, title: document.title, url: location.href,
           text: (document.body ? document.body.innerText.slice(0, 3000) : '') };
}
"""


# The free server has a tenth of a CPU: skip what a shopper never needs (video, fonts, ad/analytics scripts) and stop endless animations.
_SKIP = ("google-analytics", "googletagmanager", "doubleclick", "googlesyndication", "facebook.net", "connect.facebook", "hotjar", "clarity.ms",
         "tiktok", "criteo", "taboola", "outbrain", "segment.io", "mixpanel", "sentry.io", "newrelic", "nr-data", "bing.com/bat", "bat.bing")
_NOPICS = ("victoryonline.co.il",)          # very heavy shop; names, sizes and prices are all in the text
_CALM = """(() => { const s = document.createElement('style'); s.textContent = '*,*::before,*::after{animation:none!important;transition:none!important;scroll-behavior:auto!important}';
  const add = () => (document.head || document.documentElement) && (document.head || document.documentElement).appendChild(s);
  if (document.head) add(); else document.addEventListener('DOMContentLoaded', add); })()"""


async def _light(route):
    q = route.request
    try:
        heavy = q.resource_type == "image" and any(h in (q.frame.url or "") for h in _NOPICS)
        if heavy or q.resource_type in ("media", "font") or any(h in q.url for h in _SKIP):
            await route.abort()
        else:
            await route.continue_()
    except Exception:
        pass


async def _ensure_browser():
    global _pw, _browser
    if _browser is None:
        _pw = await async_playwright().start()
        _browser = await _pw.chromium.launch(
            args=["--no-sandbox", "--disable-dev-shm-usage", "--disable-gpu", "--disable-extensions", "--disable-background-networking", "--mute-audio"]
        )
    return _browser


async def _reap():
    now = time.time()
    for sid in [s for s, v in SESSIONS.items() if now - v["ts"] > SESSION_TTL]:
        try:
            await SESSIONS[sid]["context"].close()
        except Exception:
            pass
        SESSIONS.pop(sid, None)


def _touch(sid):
    if sid in SESSIONS:
        SESSIONS[sid]["ts"] = time.time()


async def _shot(page) -> str:
    try:
        b = await page.screenshot(type="jpeg", quality=50, full_page=False, animations="disabled", caret="hide", timeout=12000)
        return "data:image/jpeg;base64," + base64.b64encode(b).decode()
    except Exception:
        return ""


async def _look(page, ok=True, error=None) -> dict:
    """Return the shape the agent brain + _agLook expect."""
    data = {"fields": [], "title": "", "url": "", "text": ""}
    try:
        data = await page.evaluate(_LOOK_JS)
    except Exception:
        try:
            data["url"] = page.url
            data["title"] = await page.title()
        except Exception:
            pass
    out = {
        "ok": ok,
        "acted": ok,
        "fields": data.get("fields", []),
        "title": data.get("title", ""),
        "url": data.get("url", "") or page.url,
        "text": data.get("text", ""),
        "screenshot": await _shot(page),
    }
    if error:
        out["error"] = str(error)[:200]
    return out


async def _settle(page, limit=9.0):
    """Wait until the page stops redrawing itself (shops keep rendering long after it 'loaded')."""
    t0, last, same = time.time(), None, 0
    while time.time() - t0 < limit:
        try:
            cur = await page.evaluate("() => document.readyState + document.getElementsByTagName('*').length + '|' + (document.body ? document.body.textContent.length : 0)")
        except Exception:
            cur = None
        same = same + 1 if cur is not None and cur == last else 0
        if same >= 2:
            return
        last = cur
        await page.wait_for_timeout(350)


async def _el(s, ref):
    """The element the agent chose. If the site redrew it meanwhile, find the same one again by kind + name."""
    page, ref = s["page"], int(ref)
    loc = page.locator('[data-bref="%s"]' % ref)
    want = next((f for f in s.get("fields", []) if f["ref"] == ref), None)
    try:
        if await loc.count() == 1:
            return loc
    except Exception:
        pass
    if want:
        await _settle(page, 6)
        now = (await page.evaluate(_LOOK_JS))["fields"]
        hit = [f for f in now if f["kind"] == want["kind"] and f["label"] == want["label"]]
        if len(hit) == 1 or (hit and want["label"]):
            return page.locator('[data-bref="%s"]' % hit[0]["ref"])
    raise RuntimeError("that element is no longer on the page, look again and choose from the new list")


async def _seen(s, ok=True, error=None):
    out = await _look(s["page"], ok=ok, error=error)
    s["fields"] = out["fields"]
    return out


class GotoReq(BaseModel):
    id: str
    url: str


class ActReq(BaseModel):
    id: str
    action: str
    ref: Optional[int] = None
    text: Optional[str] = None
    dir: Optional[str] = None
    key: Optional[str] = None
    x: Optional[float] = None
    y: Optional[float] = None
    dx: Optional[float] = None
    dy: Optional[float] = None
    submit: Optional[bool] = False


class IdReq(BaseModel):
    id: str


@app.get("/")
async def health():
    return {"ok": True, "service": "birgsol-cloud-browser", "v": 9, "sessions": len(SESSIONS)}


@app.post("/session")
async def session():
    await _reap()
    if len(SESSIONS) >= MAX_SESSIONS:
        raise HTTPException(429, "Too many live sessions, try again shortly")
    br = await _ensure_browser()
    ctx = await br.new_context(viewport=VIEWPORT, locale="he-IL", user_agent=_UA, reduced_motion="reduce", service_workers="block")
    await ctx.route("**/*", _light)
    await ctx.add_init_script(_CALM)
    page = await ctx.new_page()
    sid = uuid.uuid4().hex[:12]
    SESSIONS[sid] = {"page": page, "context": ctx, "ts": time.time()}

    def _new_tab(p):                      # a link opened a new tab: follow it, like a person would
        if sid in SESSIONS:
            SESSIONS[sid]["page"] = p
    ctx.on("page", _new_tab)
    return {"id": sid}


@app.post("/goto")
async def goto(r: GotoReq):
    s = SESSIONS.get(r.id)
    if not s:
        raise HTTPException(404, "no session")
    _touch(r.id)
    page = s["page"]
    url = r.url.strip()
    if not url.startswith(("http://", "https://")):
        url = "https://" + url
    try:
        await page.goto(url, wait_until="domcontentloaded", timeout=25000)
        await _settle(page, 14)
        return await _seen(s)
    except Exception as e:
        return await _seen(s, error=e)


@app.post("/look")
async def look(r: IdReq):
    s = SESSIONS.get(r.id)
    if not s:
        raise HTTPException(404, "no session")
    _touch(r.id)
    return await _seen(s)


@app.post("/act")
async def act(r: ActReq):
    s = SESSIONS.get(r.id)
    if not s:
        raise HTTPException(404, "no session")
    _touch(r.id)
    page = s["page"]
    a = (r.action or "").lower()
    try:
        if a == "click":
            loc = await _el(s, r.ref)
            try:
                await loc.click(timeout=9000)
            except Exception:
                await loc.evaluate("el => el.click()")
        elif a == "type":
            loc = await _el(s, r.ref)
            try:
                await loc.fill(r.text or "", timeout=9000)
            except Exception:
                await loc.click(timeout=4000)
                await page.keyboard.type(r.text or "", delay=20)
            if r.submit:
                await loc.press("Enter", timeout=9000)
                await page.wait_for_timeout(900)
        elif a == "select":
            loc = await _el(s, r.ref)
            try:
                await loc.select_option(label=r.text or "")
            except Exception:
                await loc.select_option(value=r.text or "")
        elif a == "scroll":
            dy = -600 if (r.dir or "down") == "up" else 600
            await page.mouse.wheel(0, dy)
        elif a == "hover":
            await (await _el(s, r.ref)).hover(timeout=6000)
        elif a == "back":
            res = await page.go_back(wait_until="domcontentloaded", timeout=15000)
            tabs = s["context"].pages
            if res is None and len(tabs) > 1:
                await page.close()
                s["page"] = s["context"].pages[-1]
        elif a == "drag":
            if r.ref:
                loc = await _el(s, r.ref)
                await loc.scroll_into_view_if_needed(timeout=4000)
                b = await loc.bounding_box()
                if not b:
                    return await _look(page, ok=False, error="element is not visible")
                x0, y0 = b["x"] + b["width"] / 2, b["y"] + b["height"] / 2
                await page.mouse.move(x0, y0)          # moving the mouse can close a menu and shift the page: measure again
                await page.wait_for_timeout(150)
                b = await loc.bounding_box() or b
                x0, y0 = b["x"] + b["width"] / 2, b["y"] + b["height"] / 2
            else:
                x0, y0 = r.x or VIEWPORT["width"] / 2, r.y or VIEWPORT["height"] / 2
            await page.mouse.move(x0, y0)
            await page.mouse.down()
            await page.mouse.move(x0 + (r.dx or 0), y0 + (r.dy or 0), steps=12)
            await page.mouse.up()
        elif a == "key":
            await page.keyboard.press(r.key or r.text or "Enter")
        else:
            return await _look(page, error="unknown action: " + str(r.action))
        await s["page"].wait_for_timeout(400)
        if s["page"] is not page:
            try:
                await s["page"].wait_for_load_state("domcontentloaded", timeout=10000)
            except Exception:
                pass
        await _settle(s["page"])
        return await _seen(s)
    except Exception as e:
        return await _seen(s, ok=False, error=e)


@app.post("/read")
async def read(r: IdReq):
    s = SESSIONS.get(r.id)
    if not s:
        raise HTTPException(404, "no session")
    _touch(r.id)
    page = s["page"]
    try:
        txt = await page.evaluate("() => document.body ? document.body.innerText.slice(0,4000) : ''")
    except Exception:
        txt = ""
    title = ""
    try:
        title = await page.title()
    except Exception:
        pass
    return {"text": txt, "url": page.url, "title": title}


class StaysReq(BaseModel):
    q: str
    checkin: str
    checkout: str
    currency: str = "ILS"


def _stay_q(q):
    """Google finds no cabins under 'bungalow' or 'cabin'; it lists them as camping villages."""
    q = re.sub(r"\s+", " ", q).strip()
    if re.search(r"\b(bungalows?|cabins?|huts?|chalets?|glamping|camp(ing|site)?s?)\b", q, re.I):
        m = re.search(r"\b(?:in|near|around)\s+(.+)$", q, re.I)
        place = m.group(1) if m else re.sub(r"\b(bungalows?|cabins?|huts?|chalets?|glamping|camp(ing|site)?s?|villages?|cheap(est)?|resorts?|lodges?)\b", " ", q, flags=re.I)
        q = "camping village in " + re.sub(r"\s+", " ", place).strip(" ,")
    return q[:120]


def _stay_ts(a, b, cur):
    """The part of a Google travel link that holds the dates and the currency (a small protobuf)."""
    vi = lambda n: (bytes([n & 127 | 128]) + vi(n >> 7)) if n > 127 else bytes([n])
    sub = lambda f, x: vi(f << 3 | 2) + vi(len(x)) + x
    num = lambda f, n: vi(f << 3) + vi(n)
    day = lambda d: num(1, d.year) + num(2, d.month) + num(3, d.day)
    when = sub(2, sub(1, day(a)) + sub(2, day(b)) + num(3, (b - a).days)) + sub(6, num(1, 1))
    return base64.urlsafe_b64encode(num(1, 1) + sub(3, sub(2, when)) + sub(5, sub(1, sub(7, cur.encode())) + sub(3, b""))).decode().rstrip("=")


@app.post("/stays")
async def stays(r: StaysReq):
    """Places to stay with real prices for exact dates, from Google's public travel search. Ads are left out."""
    from datetime import date
    from urllib.parse import quote
    a, b = date.fromisoformat(r.checkin), date.fromisoformat(r.checkout)
    cur = r.currency.upper() if re.fullmatch(r"[A-Za-z]{3}", r.currency) else "ILS"
    if not 0 < (b - a).days <= 30:
        return {"ok": False, "error": "checkout must be 1 to 30 days after checkin"}
    want = ["%s %d" % (d.strftime("%a, %b"), d.day) for d in (a, b)]
    sid = (await session())["id"]
    page = SESSIONS[sid]["page"]
    try:
        await page.route("**/*", lambda x: x.abort() if x.request.resource_type in ("image", "media", "font") else x.continue_())
        await page.goto("https://www.google.com/travel/search?hl=en&curr=%s&q=%s&ts=%s" % (cur, quote(_stay_q(r.q)), _stay_ts(a, b, cur)), wait_until="commit", timeout=40000)
        t0, text, shown, last = time.time(), "", [], None
        while time.time() - t0 < 75:
            await page.wait_for_timeout(700)
            try:
                text = await page.evaluate("() => document.body ? document.body.innerText : ''")
            except Exception:
                continue
            if "No results" in text and "Loading results" not in text and time.time() - t0 > 30:
                break
            if "Loading results" in text or not re.search(r"\n(View prices|View deal)", text):
                continue
            if text == last:                                         # finished loading, and stable
                break
            last = text
        else:
            return {"ok": False, "error": "the prices for these dates did not finish loading"}
        if "No results" in text:
            return {"ok": False, "error": "nothing found, use a simpler query such as 'cheap hotels in <city>, <country>'"}
        for n in ("Check-in", "Check-out"):
            shown.append(await page.locator('input[placeholder="%s"]:visible' % n).first.input_value())
        if shown != want:                                            # a price for other dates is worse than no price
            return {"ok": False, "error": "the site kept other dates: %s instead of %s" % (shown, want)}
        m = re.search(r"[^\n]*\b[\d,]+ results?\n", text)          # the ads come before this line, in another currency
        k = m.start() if m else max(text.find("Sort by"), 0)
        end = text.find("Update list when map moves", k)             # after this come only the price bubbles of the map
        text = "\n".join(l for l in text[k:end if end > 0 else None].split("\n") if l.strip() and not l.startswith("Amenities for"))
        return {"ok": True, "dates": shown, "nights": (b - a).days, "currency": cur, "url": page.url, "text": text[:7000]}
    except Exception as e:
        return {"ok": False, "error": str(e)[:200]}
    finally:
        await close(IdReq(id=sid))


class PricesReq(BaseModel):
    items: list
    city: Optional[str] = ""


@app.post("/prices")
async def prices(r: PricesReq):
    import grocery
    return await run_in_threadpool(grocery.compare, [str(x)[:80] for x in r.items], (r.city or "")[:40])


@app.post("/close")
async def close(r: IdReq):
    s = SESSIONS.pop(r.id, None)
    if s:
        try:
            await s["context"].close()
        except Exception:
            pass
    return {"ok": True}

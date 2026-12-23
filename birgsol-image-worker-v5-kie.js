// BIRGSOL Image Worker v4 — FLUX.1-schnell ליצירה + Qwen-Image-Edit (עורך נאמן!) + FLUX.2 [klein] 4B לעריכה.
// ⚠️ FLUX.2 חייב REST + multipart (ה-AI binding מחזיר "required properties are 'multipart'").
//    לכן העריכה עוברת ב-fetch ל-REST של Cloudflare עם טוקן (env.CF_AI_TOKEN), שדה התמונה = input_image.
//    היצירה הרגילה (flux-schnell) נשארת על ה-AI binding (זול, בלי טוקן).
//
// 🎨 עורך נאמן אמיתי: Qwen-Image-Edit דרך HuggingFace ZeroGPU Spaces (פרוטוקול gradio).
//    שומר את התמונה המקורית *בדיוק* ומשנה רק את מה שביקשו — בניגוד ל-FLUX.2 ש"מדמיין מחדש".
//    חינם לגמרי. סבב-חשבונות (env.HF_KEYS = טוקנים מופרדים בפסיק) כדי להכפיל את המכסה החופשית.
//    גרסת Fast (8 צעדים ≈ 8ש׳ GPU) ראשית → הרבה יותר עריכות לכל חשבון; הבסיס גיבוי.
//
// 🆕 עריכה נאמנה ראשית: kie.ai google/nano-banana-edit. Secret בשם KIE_API_KEYS = מפתחות kie.ai מופרדים בפסיק (כל חשבון=80 קרדיטים=20 עריכות).
//    קלט: { kie:true, prompt, image_url:"<URL ציבורי>" } -> { image:"<base64>", type:"png", via:"kie" }.
// דרוש: Secret בשם CF_AI_TOKEN (טוקן Cloudflare עם הרשאת Workers AI).
//       Secret בשם HF_KEYS (טוקני HuggingFace של דוד, מופרדים בפסיק) — לעורך הנאמן.
// קלט (JSON POST): { prompt } → יצירה · { prompt, hq:true } → יצירה איכותית (FLUX.2)
//                · { prompt, image_b64, qwen:true } → עריכה נאמנה (Qwen) · { prompt, image_b64 } → עריכה (FLUX.2).
// פלט: { image:"<base64>", type:"jpeg", edited?:true, via?:"qwen" } או { error }.

const CF_ACCOUNT = '947aae8d258f49ab18a0b969f1592f46';

export default {
  async fetch(request, env) {
    const ALLOWED = 'https://davidyosef2102014-netizen.github.io';
    const origin  = request.headers.get('Origin') || '';
    const cors = {
      'Access-Control-Allow-Origin': ALLOWED,
      'Access-Control-Allow-Methods': 'POST, OPTIONS',
      'Access-Control-Allow-Headers': 'Content-Type',
      'Vary': 'Origin',
    };
    if (request.method === 'OPTIONS') return new Response(null, { headers: cors });
    if (request.method !== 'POST')    return new Response('POST only', { status: 405, headers: cors });
    const jsonHead = { ...cors, 'Content-Type': 'application/json' };
    if (origin && origin !== ALLOWED) return new Response(JSON.stringify({ error: 'forbidden origin' }), { status: 403, headers: jsonHead });
    const json = (obj, status) => new Response(JSON.stringify(obj), { status: status || 200, headers: jsonHead });

    const toB64 = (buf) => {
      const bytes = new Uint8Array(buf); let bin = '';
      for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
      return btoa(bin);
    };
    const b64ToBytes = (b64) => {
      const clean = (b64 || '').replace(/^data:[^;]+;base64,/, '');
      const bin = atob(clean); const u = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) u[i] = bin.charCodeAt(i);
      return u;
    };

    // ⭐⭐ kie.ai nano-banana-edit — עורך נאמן ראשי. רב-מפתחות (כל חשבון=עוד קרדיטים). מחזיר base64 (הדפדפן לא יכול למשוך את tempfile של kie).
    const kieEdit = async (prompt, imageUrl) => {
      // אוסף מפתחות: גם KIE_API_KEYS (רשימה מופרדת-פסיק) וגם KIE_API_KEY_1 / KIE_API_KEY_2 / ... (כל אחד secret נפרד)
      const keys = [];
      String(env.KIE_API_KEYS || '').split(',').forEach(k => { k = (k || '').trim(); if (k) keys.push(k); });
      for (let i = 1; i <= 9; i++) { const k = ((env['KIE_API_KEY_' + i]) || '').trim(); if (k) keys.push(k); }
      const _kOne = (env.KIE_API_KEY || '').trim(); if (_kOne) keys.push(_kOne);
      const _uniqKeys = [...new Set(keys)];
      if (!_uniqKeys.length) return { error: 'no KIE keys' };
      keys.length = 0; _uniqKeys.forEach(k => keys.push(k));
      const once = async (KIE) => {
        const cr = await fetch('https://api.kie.ai/api/v1/jobs/createTask', {
          method: 'POST', headers: { 'Authorization': 'Bearer ' + KIE, 'Content-Type': 'application/json' },
          body: JSON.stringify({ model: 'google/nano-banana-edit', input: { prompt, image_urls: [imageUrl] } })
        });
        const cj = await cr.json().catch(() => null);
        const taskId = cj && cj.data && (cj.data.taskId || cj.data.recordId);
        if (!taskId) return { retry: true, error: (cj && (cj.msg || cj.message)) || ('createTask http ' + cr.status) };
        // kie.ai החזיר את התוצאה ב-data.resultJson (מחרוזת JSON לפרסור) → resultUrls[0].
        // תמיכה רחבה בכמה סכמות + זיהוי state עמיד (success/completed/...).
        const grabUrls = (data) => {
          let urls = [];
          try { if (data.resultJson) { const rj = (typeof data.resultJson === 'string') ? JSON.parse(data.resultJson) : data.resultJson; if (rj && Array.isArray(rj.resultUrls)) urls = rj.resultUrls; if (!urls.length && rj && rj.resultUrl) urls = [rj.resultUrl]; } } catch (e) {}
          if (!urls.length && data.response && Array.isArray(data.response.resultUrls)) urls = data.response.resultUrls;
          if (!urls.length && Array.isArray(data.resultUrls)) urls = data.resultUrls;
          return urls;
        };
        for (let i = 0; i < 26; i++) {
          await new Promise(r => setTimeout(r, 2500));
          const pr = await fetch('https://api.kie.ai/api/v1/jobs/recordInfo?taskId=' + taskId, { headers: { 'Authorization': 'Bearer ' + KIE } });
          const pj = await pr.json().catch(() => null);
          const data = pj && pj.data;
          if (!data) continue;
          const st = String(data.state == null ? '' : data.state).toLowerCase();
          if (st === 'success' || st === 'succeeded' || st === 'completed' || st === 'complete' || st === 'done') {
            const u = grabUrls(data);
            if (u && u[0]) return { url: u[0] };
            return { retry: true, error: 'success but no resultUrls' };
          }
          if (st === 'fail' || st === 'failed' || st === 'error') return { retry: true, error: (data.failMsg || data.failCode || 'kie fail') };
          // יש ו-state ריק אבל כבר יש תוצאה — תפוס אותה.
          if (st === '') { const u = grabUrls(data); if (u && u[0]) return { url: u[0] }; }
        }
        return { timeout: true };
      };
      let last = null;
      for (const KIE of keys) {
        try {
          const r = await once(KIE);
          if (r.url) {
            const ir = await fetch(r.url);
            if (ir.ok) { const buf = await ir.arrayBuffer(); return { image: toB64(buf), type: 'png' }; }
            return { error: 'result fetch failed' };
          }
          last = r; if (r.timeout) break;
        } catch (e) { last = { error: String((e && e.message) || e) }; }
      }
      return { error: (last && last.error) || 'all kie keys failed' };
    };

    // ── FLUX.2 דרך REST (multipart). מנסה קודם **klein-9b** (חזק יותר) ואז **klein-4b** כגיבוי. imageBytes אופציונלי (עריכה).
    //    opts: { width, height, guidance, seed } — לפי התיעוד: width/height 256-1920 (ברירת-מחדל 1024x768),
    //    guidance float, seed int. steps נעול על 4 במודל המזוקק — לא שולחים. ריאליזם: יחס לא-ריבועי נראה טבעי יותר.
    // 💰 חיסכון-neurons: FLUX.2 המהיר (klein-4b) בלבד. ה-9B אוכל פי כמה neurons ושרף את מכסת ה-10K היומית בכמה תמונות.
    const FLUX2_MODELS = ['@cf/black-forest-labs/flux-2-klein-4b'];
    const flux2Rest = async (prompt, imageBytes, opts) => {
      if (!env.CF_AI_TOKEN) return { error: 'missing CF_AI_TOKEN secret' };
      const o = opts || {};
      const clampDim = (v) => { const n = Math.round(Number(v)); return (n >= 256 && n <= 1920) ? n : null; };
      const w = clampDim(o.width), h = clampDim(o.height);
      const buildForm = () => { // FormData נצרך פעם אחת — בונים מחדש לכל ניסיון
        const form = new FormData();
        form.append('prompt', prompt);
        if (w) form.append('width', String(w));
        if (h) form.append('height', String(h));
        if (o.guidance != null && !isNaN(Number(o.guidance))) form.append('guidance', String(Number(o.guidance)));
        if (o.seed != null && !isNaN(Number(o.seed))) form.append('seed', String(Math.round(Number(o.seed))));
        if (imageBytes) form.append('input_image', new Blob([imageBytes], { type: 'image/png' }), 'in.png'); // ← השדה הנכון לעריכה
        return form;
      };
      let lastErr = 'flux2 failed';
      for (const model of FLUX2_MODELS) {
        try {
          const r = await fetch('https://api.cloudflare.com/client/v4/accounts/' + CF_ACCOUNT + '/ai/run/' + model, {
            method: 'POST', headers: { 'Authorization': 'Bearer ' + env.CF_AI_TOKEN }, body: buildForm()
          });
          const ct = r.headers.get('content-type') || '';
          if (ct.includes('application/json')) {
            const j = await r.json();
            const img = j && j.result && j.result.image;
            if (img) return { image: img, type: 'jpeg' };
            lastErr = (j && j.errors && JSON.stringify(j.errors)) || ('flux2 http ' + r.status);
          } else {
            const buf = await r.arrayBuffer();
            if (buf && buf.byteLength > 1000) return { image: toB64(buf), type: 'png' };
            lastErr = 'flux2 empty (http ' + r.status + ')';
          }
        } catch (e) { lastErr = String((e && e.message) || e); }
      }
      return { error: lastErr }; // שני המודלים נכשלו → הקורא ייפול ל-schnell
    };

    // ══ עורך נאמן — Qwen-Image-Edit דרך HuggingFace ZeroGPU Spaces (פרוטוקול gradio) ══
    //    שלבים: (1) העלאת התמונה ל-/gradio_api/upload → path  (2) POST /gradio_api/call/infer → event_id
    //           (3) GET /gradio_api/call/infer/<event_id> → SSE, קוראים עד event:complete.
    //    סבב-טוקנים: אם חשבון מיצה את מכסת ה-ZeroGPU ("exceeded free ZeroGPU quota") → עובר לטוקן הבא.
    //    Fast ראשון (8 צעדים, זול ב-GPU → הרבה עריכות/חשבון), הבסיס גיבוי.
    const HF_KEYS = (env.HF_KEYS || '').split(/[\s,]+/).map(s => s.trim()).filter(Boolean);
    // ⚠️ guidance קריטי: ה-Fast (lightning-distilled) עובד ב-true_guidance_scale=1.0 בלבד —
    //    ערך גבוה (4.0) מחזיר RuntimeError. הבסיס הרגיל דווקא צריך ~4.0 כדי לבצע את השינוי.
    // שני עורכים נאמנים: Qwen-Image-Edit (rewrite:true, 7 פרמטרים) ו-FLUX.1 Kontext dev (בלי rewrite, 6 פרמטרים).
    //    שניהם נאמנים (עריכה מקומית). אם אחד למטה/תקוע/מכסה נגמרה → עובר לבא. סדר ה-data הוא לפי מיקום, לא שם.
    const QWEN_SPACES = [
      { host: 'https://multimodalart-qwen-image-edit-fast.hf.space', steps: 8,  guid: 1.0, rewrite: true },  // Qwen Fast — ~8ש׳ GPU
      { host: 'https://qwen-qwen-image-edit.hf.space',               steps: 25, guid: 4.0, rewrite: true },  // Qwen Base
      { host: 'https://black-forest-labs-flux-1-kontext-dev.hf.space', steps: 28, guid: 2.5 },               // FLUX.1 Kontext — עורך נאמן נוסף (בלי rewrite)
    ];
    const parseGradioSSE = (txt, host) => {
      let url = null, err = null;
      for (const block of txt.split(/\n\n+/)) {
        const ev = (block.match(/event:\s*(\w+)/) || [])[1];
        const dm = block.match(/data:\s*([\s\S]*)/);
        if (!dm) continue;
        const raw = dm[1].trim();
        if (ev === 'complete') {
          try { const d = JSON.parse(raw); if (Array.isArray(d) && d.length) { const f = d[0]; if (f && f.url) url = f.url; else if (f && f.path) url = host + '/gradio_api/file=' + f.path; } } catch (e) {}
        } else if (ev === 'error') { err = raw || 'error'; }
      }
      return { url, err };
    };
    const qwenEdit = async (prompt, imageBytes) => {
      if (!HF_KEYS.length) return { error: 'missing HF_KEYS secret' };
      let lastErr = 'qwen edit failed';
      for (const sp of QWEN_SPACES) {
        // (1) העלאה — פעם אחת לכל Space (לא צורך GPU). מנסה טוקנים עד שאחד מצליח.
        let path = null;
        for (const tok of HF_KEYS) {
          try {
            const fd = new FormData();
            fd.append('files', new Blob([imageBytes], { type: 'image/png' }), 'in.png');
            const up = await fetch(sp.host + '/gradio_api/upload', { method: 'POST', headers: { 'Authorization': 'Bearer ' + tok }, body: fd });
            if (up.ok) { const upj = await up.json().catch(() => null); if (Array.isArray(upj) && upj[0]) { path = upj[0]; break; } }
            lastErr = 'upload http ' + up.status;
          } catch (e) { lastErr = 'upload: ' + String((e && e.message) || e); }
        }
        if (!path) continue; // ה-Space כולו לא נגיש → לנסות את הבא
        // (2)+(3) אינפרנס — לכל טוקן בתורו; מכסה-מוצתה → הטוקן הבא.
        for (const tok of HF_KEYS) {
          try {
            const _data = [ { path, meta: { _type: 'gradio.FileData' } }, prompt, 0, true, sp.guid, sp.steps ];
            if (sp.rewrite) _data.push(true); // Qwen לוקח פרמטר rewrite_prompt נוסף; Kontext לא
            const payload = { data: _data };
            const call = await fetch(sp.host + '/gradio_api/call/infer', { method: 'POST', headers: { 'Authorization': 'Bearer ' + tok, 'Content-Type': 'application/json' }, body: JSON.stringify(payload) });
            if (!call.ok) { lastErr = 'call http ' + call.status; continue; }
            const cj = await call.json().catch(() => null);
            const eid = cj && cj.event_id;
            if (!eid) { lastErr = 'no event_id'; continue; }
            const res = await fetch(sp.host + '/gradio_api/call/infer/' + eid, { headers: { 'Authorization': 'Bearer ' + tok } });
            const txt = await res.text();
            const { url, err } = parseGradioSSE(txt, sp.host);
            if (url) {
              const ir = await fetch(url, { headers: { 'Authorization': 'Bearer ' + tok } });
              if (ir.ok) { const buf = await ir.arrayBuffer(); if (buf && buf.byteLength > 1500) return { image: toB64(buf), type: /\.png/i.test(url) ? 'png' : 'jpeg' }; }
              lastErr = 'result fetch http ' + ir.status; continue;
            }
            // כשל אינפרנס — מכסת ZeroGPU? → טוקן הבא. אחרת נרשם וממשיך.
            lastErr = (err || 'no result').slice(0, 160);
            if (/ZeroGPU|GPU quota|GPU task aborted|exceeded|try again in/i.test(lastErr)) continue; // מכסה מוצתה — טוקן אחר
          } catch (e) { lastErr = String((e && e.message) || e); }
        }
      }
      return { error: lastErr };
    };

    try {
      const body     = await request.json();
      const prompt   = (body.prompt || '').toString().slice(0, 1500);
      const imageB64 = (body.image_b64 || '').toString();
      const hq       = !!body.hq;
      const wantQwen = !!body.qwen;
      if (!prompt) return json({ error: 'no prompt' }, 400);

      // ══ עריכה נאמנה ראשית — kie.ai nano-banana-edit (כשמבקשים kie + image_url) ══
      if (body.kie && body.image_url) {
        const out = await kieEdit(prompt, String(body.image_url));
        if (out.image) return json({ image: out.image, type: out.type, edited: true, via: 'kie' });
        return json({ error: 'kie edit failed: ' + (out.error || '?') }, 502); // נכשל → הלקוח ינסה את העורכים הבאים
      }

      // ══ עריכה נאמנה — Qwen-Image-Edit (עדיפות ראשונה כשמבקשים qwen) ══
      if (imageB64 && wantQwen) {
        const out = await qwenEdit(prompt, b64ToBytes(imageB64));
        if (out.image) return json({ image: out.image, type: out.type, edited: true, via: 'qwen' });
        return json({ error: 'qwen edit failed: ' + (out.error || '?') }, 502);
      }

      // ══ עריכה — FLUX.2 klein (גיבוי) ══
      if (imageB64) {
        const out = await flux2Rest(prompt, b64ToBytes(imageB64));
        if (out.image) return json({ image: out.image, type: out.type, edited: true });
        return json({ error: 'edit failed: ' + (out.error || '?') }, 502);
      }

      // ══ יצירה איכותית (אופציונלי) — FLUX.2 klein ══ (width/height/guidance/seed אופציונליים מה-body)
      if (hq) {
        const out = await flux2Rest(prompt, null, { width: body.width, height: body.height, guidance: body.guidance, seed: body.seed });
        if (out.image) return json({ image: out.image, type: out.type });
        // נופל ל-schnell אם נכשל
      }

      // ══ יצירה רגילה — FLUX.1-schnell (AI binding, זול). סינון NSFW אקראי → עד 5 ניסיונות ══
      for (let attempt = 0; attempt < 5; attempt++) {
        try {
          const out = await env.AI.run('@cf/black-forest-labs/flux-1-schnell', { prompt });
          if (out && out.image) return json({ image: out.image, type: 'jpeg' });
        } catch (e) {}
      }
      // גיבוי אחרון: SDXL-Lightning (בינארי)
      try {
        const resp = await env.AI.run('@cf/bytedance/stable-diffusion-xl-lightning', { prompt });
        const buf = await new Response(resp.body ? resp.body : resp).arrayBuffer();
        if (buf && buf.byteLength > 1000) return json({ image: toB64(buf), type: 'png' });
      } catch (e) {}

      return json({ error: 'no image returned' }, 502);
    } catch (e) {
      return json({ error: String((e && e.message) || e) }, 500);
    }
  }
};

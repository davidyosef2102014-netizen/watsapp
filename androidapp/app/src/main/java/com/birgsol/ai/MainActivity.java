package com.birgsol.ai;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.KeyEvent;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

public class MainActivity extends Activity {
    private WebView web;
    private androidx.swiperefreshlayout.widget.SwipeRefreshLayout _swipe; // משיכה-לרענון (תכונה נייטיב)
    private static long _lastGone = 0;
    private boolean _showingWeb = true; // האם חלון-האתר מוצג (לעומת מסך-האופליין)
    private ValueCallback<Uri[]> filePathCallback;
    private static final String URL = "https://davidyosef2102014-netizen.github.io/watsapp/birgsolai.html";
    private static final String VERSION_URL = "https://davidyosef2102014-netizen.github.io/watsapp/apk-version.json"; // בדיקת-עדכון נייטיב
    private static final int FILE_REQ = 1001;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // בקשת הרשאות מצלמה/מיקרופון/מיקום (לפיצ'רים: לייב-מצלמה, קול, מפות) + התראות
        try {
            java.util.List<String> perms = new java.util.ArrayList<>(java.util.Arrays.asList(
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.SEND_SMS,
                Manifest.permission.READ_CALENDAR,
                Manifest.permission.WRITE_CALENDAR
            ));
            if (android.os.Build.VERSION.SDK_INT >= 33) perms.add("android.permission.POST_NOTIFICATIONS");
            requestPermissions(perms.toArray(new String[0]), 2001);
        } catch (Exception ignored) {}

        // 🔔 התראות נייטיב — יכולת-מכשיר אמיתית (NotificationManager). נחשף גם ל-JS כ-window.BIRGSOL_NOTIFY.
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (android.os.Build.VERSION.SDK_INT >= 26 && nm != null) {
                android.app.NotificationChannel ch = new android.app.NotificationChannel("birgsol", "BIRGSOL AI", android.app.NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("BIRGSOL AI notifications");
                nm.createNotificationChannel(ch);
            }
        } catch (Exception ignored) {}

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setGeolocationEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setUserAgentString(s.getUserAgentString() + " BirgsolApp");
        s.setCacheMode(WebSettings.LOAD_NO_CACHE); // תמיד גרסה טרייה מהאתר — לא מטמון ישן

        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, android.webkit.WebResourceRequest r) {
                return handleExternal(r.getUrl().toString());
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { // תאימות לגרסאות ישנות
                return handleExternal(url);
            }
            // כתובות של אפליקציות חיצוניות (וואטסאפ, חייגן, SMS, מייל, מפות, חנות) — פותחים את האפליקציה
            // דרך Intent במקום לנסות לטעון בתוך ה-WebView (מה שגרם ל"האתר לא נמצא").
            private boolean handleExternal(String url) {
                try {
                    String low = url.toLowerCase();
                    boolean ext = low.startsWith("whatsapp:") || low.startsWith("tel:") || low.startsWith("sms:")
                        || low.startsWith("smsto:") || low.startsWith("mailto:") || low.startsWith("geo:")
                        || low.startsWith("market:") || low.startsWith("intent:")
                        || low.contains("wa.me/") || low.contains("api.whatsapp.com") || low.contains("web.whatsapp.com");
                    if (!ext) return false; // כתובת רגילה של האפליקציה — נטען בתוך ה-WebView
                    Intent i = low.startsWith("intent:")
                        ? Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                        : new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { startActivity(i); }
                    catch (android.content.ActivityNotFoundException nf) {
                        // אין אפליקציה מתאימה — ננסה את wa.me בדפדפן כגיבוי
                        if (low.startsWith("whatsapp:")) {
                            String q = url.contains("?") ? url.substring(url.indexOf('?')) : "";
                            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + q))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        }
                    }
                    return true; // טופל חיצונית
                } catch (Exception e) { return false; }
            }
            // 📴 תכונה נייטיב: מסך-אופליין עם כפתור "נסה שוב" כשאין אינטרנט בטעינת הדף הראשי
            @Override public void onReceivedError(WebView v, android.webkit.WebResourceRequest req, android.webkit.WebResourceError err) {
                if (req != null && req.isForMainFrame()) runOnUiThread(() -> showOfflineScreen());
            }
            // מנוע התצוגה קרס או נסגר מחוסר זיכרון → בונים חלון חדש. קרס שוב מיד → מסך עם "נסה שוב", בלי לולאה
            @Override public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail d) {
                long now = System.currentTimeMillis(); boolean again = now - _lastGone < 20000; _lastGone = now;
                if (_swipe != null) _swipe.removeView(v);
                try { v.destroy(); } catch (Exception ignored) {}
                web = null;
                if (again) showOfflineScreen(); else recreate();
                return true;
            }
            // כשהדף נטען בהצלחה — מוודאים שחלון-האתר מוצג (ולא מסך-האופליין)
            @Override public void onPageFinished(WebView v, String url) {
                runOnUiThread(() -> { if (_swipe != null) _swipe.setRefreshing(false); if (!_showingWeb) { _showingWeb = true; setContentView(_swipe); } });
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            // מצלמה/מיקרופון
            @Override public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> request.grant(request.getResources()));
            }
            // מיקום
            @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                callback.invoke(origin, true, false);
            }
            // בחירת קובץ (העלאת תמונה/וידאו/אודיו)
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                filePathCallback = cb;
                try {
                    Intent i = params.createIntent();
                    startActivityForResult(i, FILE_REQ);
                } catch (Exception e) { filePathCallback = null; return false; }
                return true;
            }
        });

        // גשר אנשי-קשר: נותן ל-BIRGSOL גישה לאנשי הקשר של הטלפון (אחרי אישור ההרשאה). נחשף כ-window.BIRGSOL_CONTACTS.
        web.addJavascriptInterface(new ContactsBridge(), "BIRGSOL_CONTACTS");
        web.addJavascriptInterface(new SmsBridge(), "BIRGSOL_SMS");
        web.addJavascriptInterface(new NotifyBridge(), "BIRGSOL_NOTIFY"); // התראות נייטיב מה-JS
        web.addJavascriptInterface(new CalendarBridge(), "BIRGSOL_CALENDAR"); // 📅 הוספת אירוע ישירות ליומן המכשיר (מסתנכרן ל-Google) — בלי OAuth

        // 🔄 משיכה-לרענון (pull-to-refresh) — עוטף את ה-WebView; תכונה נייטיב אמיתית
        _swipe = new androidx.swiperefreshlayout.widget.SwipeRefreshLayout(this);
        _swipe.setColorSchemeColors(0xFF38BDF8, 0xFF4285F4);
        // חובה למלא את המסך: בלי זה הגובה הוא wrap_content, ה-WebView מחשב את הדף בגובה 0 והמסך נשאר ריק
        _swipe.addView(web, new android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT));
        _swipe.setOnRefreshListener(() -> { if (web != null) web.reload(); });

        setContentView(_swipe);
        // תמיד טוענים את האתר. WebView חדש הוא ריק, גם כשאנדרואיד משחזר אפליקציה שנסגרה ברקע (אחרת: מסך לבן)
        web.setBackgroundColor(0xFF0B0F14);
        {
            web.loadUrl(URL + "?t=" + System.currentTimeMillis() + (getIntent() != null && getIntent().getBooleanExtra("opes", false) ? "#opes" : "")); // cache-bust — גרסה אחרונה בכל פתיחה
            if (savedInstanceState == null) _notify("BIRGSOL AI", "מוכן לעזור לך — סוכן, קוד ותמונות"); // התראת-פתיחה (יכולת נייטיב גלויה)
        }
        _checkForUpdate(); // 🔄 מעדכן-פנימי — בודק אם יש APK חדש ומציע להתקין (בלי Play Store)
    }

    // ── 🔄 מעדכן-פנימי אוטומטי: בודק apk-version.json, ואם versionCode חדש → מציע להוריד ולהתקין ──
    private void _checkForUpdate() {
        new Thread(() -> {
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(VERSION_URL + "?t=" + System.currentTimeMillis()).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(8000);
                if (c.getResponseCode() != 200) return;
                java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder(); String ln;
                while ((ln = br.readLine()) != null) sb.append(ln);
                br.close();
                org.json.JSONObject j = new org.json.JSONObject(sb.toString());
                int latest = j.optInt("versionCode", 0);
                final String dl = j.optString("url", "");
                final String notes = j.optString("notes", "");
                int cur = BuildConfig.VERSION_CODE;
                if (latest > cur && dl.length() > 0) runOnUiThread(() -> _promptUpdate(dl, notes));
            } catch (Exception ignored) {}
        }).start();
    }
    private void _promptUpdate(final String url, String notes) {
        try {
            new android.app.AlertDialog.Builder(this)
                .setTitle("עדכון זמין 🎉")
                .setMessage("יש גרסה חדשה של BIRGSOL AI." + (notes.length() > 0 ? ("\n\n" + notes) : "") + "\n\nלהוריד ולהתקין עכשיו?")
                .setPositiveButton("עדכן", (d, w) -> _downloadAndInstall(url))
                .setNegativeButton("אחר כך", null)
                .show();
        } catch (Exception ignored) {}
    }
    private void _downloadAndInstall(String url) {
        try {
            final android.app.DownloadManager dm = (android.app.DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            android.app.DownloadManager.Request req = new android.app.DownloadManager.Request(android.net.Uri.parse(url));
            req.setTitle("BIRGSOL AI — עדכון");
            req.setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setMimeType("application/vnd.android.package-archive");
            req.setDestinationInExternalFilesDir(this, android.os.Environment.DIRECTORY_DOWNLOADS, "BIRGSOL-AI-update.apk");
            final long id = dm.enqueue(req);
            android.content.BroadcastReceiver rec = new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context ctx, Intent i) {
                    if (i.getLongExtra(android.app.DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return;
                    try {
                        java.io.File f = new java.io.File(getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS), "BIRGSOL-AI-update.apk");
                        android.net.Uri apkUri = androidx.core.content.FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", f);
                        Intent it = new Intent(Intent.ACTION_VIEW);
                        it.setDataAndType(apkUri, "application/vnd.android.package-archive");
                        it.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(it);
                    } catch (Exception e) {}
                    try { unregisterReceiver(this); } catch (Exception e) {}
                }
            };
            android.content.IntentFilter fil = new android.content.IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE);
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(rec, fil, android.content.Context.RECEIVER_EXPORTED);
            else registerReceiver(rec, fil);
        } catch (Exception e) {
            // גיבוי: פשוט פותח את קישור ההורדה בדפדפן
            try { startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))); } catch (Exception e2) {}
        }
    }

    // 🔔 מציג התראה נייטיב (NotificationManager) — יכולת-מכשיר אמיתית, לא webview
    private void _notify(String title, String body) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            android.app.Notification n = new android.app.Notification.Builder(this, "birgsol")
                .setContentTitle(title == null ? "BIRGSOL AI" : title)
                .setContentText(body == null ? "" : body)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setAutoCancel(true)
                .build();
            nm.notify((int) (System.currentTimeMillis() % 100000), n);
        } catch (Exception ignored) {}
    }

    // גשר התראות ל-JS: window.BIRGSOL_NOTIFY.show(title, body) + schedule(...) להתראה מתוזמנת (גם כשהאפליקציה סגורה)
    public class NotifyBridge {
        @JavascriptInterface
        public void show(final String title, final String body) {
            runOnUiThread(() -> _notify(title, body));
        }
        // ⏰ קובע התראה עתידית דרך AlarmManager → ReminderReceiver מתריע בזמן, גם אם האפליקציה סגורה לגמרי.
        @JavascriptInterface
        public void schedule(final String title, final String body, final String atMillis, final String id) {
            try {
                long at = Long.parseLong(atMillis);
                // ⏰ קובע את האזעקה + שומר אותה מתמשך → שורדת גם reboot (re-arm ב-BOOT_COMPLETED)
                ReminderReceiver.arm(MainActivity.this, id, title, body, at);
                ReminderReceiver.savePref(MainActivity.this, id, title, body, at);
            } catch (Exception ignored) {}
        }
        @JavascriptInterface
        public boolean canSchedule() { return true; }
        // 🐶 Opes: הודעה עם הפנים שלו, והפעלת/כיבוי הבדיקה ברקע (מקבל אסימון, אף פעם לא סיסמה)
        @JavascriptInterface
        public void opesShow(String title, String body) { OpesSync.notify(MainActivity.this, OpesSync.CH_MSG, title, body, (int) (System.currentTimeMillis() % 1000000)); }
        @JavascriptInterface
        public void opesStart(String token) { OpesSync.start(getApplicationContext(), token); }
        @JavascriptInterface
        public void opesStop() { OpesSync.stop(getApplicationContext()); }
    }

    @Override protected void onResume() { super.onResume(); OpesSync.visible = true; }
    @Override protected void onPause() { OpesSync.visible = false; super.onPause(); }
    // לחיצה על התראה של Opes כשהאפליקציה כבר פתוחה
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); if (i != null && i.getBooleanExtra("opes", false) && web != null) web.evaluateJavascript("window.OPES&&OPES.open()", null); }

    // 📴 מסך-אופליין נייטיב עם כפתור "נסה שוב" — תכונה נייטיב אמיתית (לא webview-מעטפת)
    private void showOfflineScreen() {
        _showingWeb = false;
        android.widget.LinearLayout ly = new android.widget.LinearLayout(this);
        ly.setOrientation(android.widget.LinearLayout.VERTICAL);
        ly.setGravity(android.view.Gravity.CENTER);
        ly.setBackgroundColor(0xFF0B0F14);
        ly.setPadding(70, 70, 70, 70);
        android.widget.TextView t = new android.widget.TextView(this);
        t.setText("אין חיבור לאינטרנט");
        t.setTextColor(0xFFFFFFFF); t.setTextSize(21); t.setGravity(android.view.Gravity.CENTER);
        android.widget.TextView t2 = new android.widget.TextView(this);
        t2.setText("בדוק את החיבור שלך ונסה שוב");
        t2.setTextColor(0xFF9AA6B2); t2.setTextSize(14); t2.setGravity(android.view.Gravity.CENTER);
        t2.setPadding(0, 18, 0, 34);
        android.widget.Button b = new android.widget.Button(this);
        b.setText("נסה שוב");
        b.setOnClickListener(view -> { if (web == null) { recreate(); return; } _showingWeb = true; setContentView(_swipe); web.reload(); });
        ly.addView(t); ly.addView(t2); ly.addView(b);
        setContentView(ly);
    }

    // ── גשר אנשי-קשר נייטיב: getAll() מחזיר JSON [{name, number}] מכל אנשי הקשר בטלפון ──
    public class ContactsBridge {
        @JavascriptInterface
        public String getAll() {
            try {
                if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return "[]";
                org.json.JSONArray arr = new org.json.JSONArray();
                android.database.Cursor c = getContentResolver().query(
                        android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        new String[]{
                                android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                                android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER
                        }, null, null, null);
                if (c != null) {
                    int ni = c.getColumnIndex(android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME);
                    int pi = c.getColumnIndex(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER);
                    while (c.moveToNext()) {
                        String nm = ni >= 0 ? c.getString(ni) : null;
                        String ph = pi >= 0 ? c.getString(pi) : null;
                        if (nm != null && ph != null) {
                            org.json.JSONObject o = new org.json.JSONObject();
                            o.put("name", nm); o.put("number", ph);
                            arr.put(o);
                        }
                    }
                    c.close();
                }
                return arr.toString();
            } catch (Exception e) { return "[]"; }
        }
        @JavascriptInterface
        public boolean available() { return true; }
    }

    // ── גשר SMS נייטיב: send(number,text) שולח SMS בשקט, בתוך האפליקציה, בלי לצאת ──
    public class SmsBridge {
        @JavascriptInterface
        public String send(String number, String text) {
            try {
                if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
                    try { requestPermissions(new String[]{ Manifest.permission.SEND_SMS }, 2002); } catch (Exception ignored) {}
                    return "no-perm";
                }
                if (number == null || number.trim().isEmpty() || text == null) return "err:bad-args";
                android.telephony.SmsManager sm;
                if (android.os.Build.VERSION.SDK_INT >= 31) sm = getSystemService(android.telephony.SmsManager.class);
                else sm = android.telephony.SmsManager.getDefault();
                java.util.ArrayList<String> parts = sm.divideMessage(text);
                sm.sendMultipartTextMessage(number.trim(), null, parts, null, null);
                return "sent";
            } catch (Exception e) { return "err:" + e.getMessage(); }
        }
        @JavascriptInterface
        public boolean available() { return true; }
    }

    // ── 📅 גשר יומן נייטיב: addEvent(...) מכניס אירוע ישירות ליומן המכשיר (CalendarContract) ──
    //    זה היומן של חשבון Google במכשיר → מסתנכרן אוטומטית ל-Google Calendar, בלי OAuth ובלי popup.
    private long _pickCalendarId() {
        long chosen = -1, fallback = -1;
        try {
            android.database.Cursor c = getContentResolver().query(
                android.provider.CalendarContract.Calendars.CONTENT_URI,
                new String[]{
                    android.provider.CalendarContract.Calendars._ID,
                    android.provider.CalendarContract.Calendars.ACCOUNT_TYPE,
                    android.provider.CalendarContract.Calendars.IS_PRIMARY,
                    android.provider.CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL
                }, null, null, null);
            if (c != null) {
                int iId = c.getColumnIndex(android.provider.CalendarContract.Calendars._ID);
                int iType = c.getColumnIndex(android.provider.CalendarContract.Calendars.ACCOUNT_TYPE);
                int iPrim = c.getColumnIndex(android.provider.CalendarContract.Calendars.IS_PRIMARY);
                int iAcc = c.getColumnIndex(android.provider.CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL);
                while (c.moveToNext()) {
                    long id = c.getLong(iId);
                    String type = iType >= 0 ? c.getString(iType) : "";
                    int prim = iPrim >= 0 ? c.getInt(iPrim) : 0;
                    int acc = iAcc >= 0 ? c.getInt(iAcc) : 0;
                    if (fallback < 0 && acc >= 500) fallback = id;          // כל יומן שאפשר לכתוב אליו
                    if ("com.google".equals(type) && acc >= 500) {
                        if (prim == 1) { chosen = id; break; }              // היומן הראשי של Google = הכי טוב
                        if (chosen < 0) chosen = id;                        // יומן Google ראשון שאפשר לכתוב אליו
                    }
                }
                c.close();
            }
        } catch (Exception ignored) {}
        return chosen >= 0 ? chosen : fallback;
    }
    public class CalendarBridge {
        @JavascriptInterface
        public String addEvent(String title, String startMillis, String endMillis, String location, String notes) {
            try {
                if (checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                    try { requestPermissions(new String[]{ Manifest.permission.WRITE_CALENDAR, Manifest.permission.READ_CALENDAR }, 2003); } catch (Exception ignored) {}
                    return "no-perm";
                }
                long start = Long.parseLong(startMillis);
                long end = (endMillis != null && endMillis.length() > 0) ? Long.parseLong(endMillis) : (start + 3600000L);
                long calId = _pickCalendarId();
                if (calId < 0) return "err:no-calendar";
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.CalendarContract.Events.CALENDAR_ID, calId);
                v.put(android.provider.CalendarContract.Events.TITLE, title == null ? "" : title);
                v.put(android.provider.CalendarContract.Events.DTSTART, start);
                v.put(android.provider.CalendarContract.Events.DTEND, end);
                if (location != null && location.length() > 0) v.put(android.provider.CalendarContract.Events.EVENT_LOCATION, location);
                if (notes != null && notes.length() > 0) v.put(android.provider.CalendarContract.Events.DESCRIPTION, notes);
                v.put(android.provider.CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().getID());
                android.net.Uri uri = getContentResolver().insert(android.provider.CalendarContract.Events.CONTENT_URI, v);
                return (uri != null) ? "ok" : "err:insert-null";
            } catch (SecurityException se) {
                return "no-perm";
            } catch (Exception e) {
                return "err:" + e.getMessage();
            }
        }
        @JavascriptInterface
        public boolean available() { return true; }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_REQ) {
            if (filePathCallback != null) {
                Uri[] result = null;
                if (resultCode == Activity.RESULT_OK && data != null) {
                    if (data.getClipData() != null) { // כמה תמונות נבחרו (גלריה) — התוצאה ב-ClipData
                        int n = data.getClipData().getItemCount();
                        result = new Uri[n];
                        for (int i = 0; i < n; i++) result[i] = data.getClipData().getItemAt(i).getUri();
                    } else if (data.getData() != null) { // תמונה בודדת
                        result = new Uri[]{ data.getData() };
                    }
                }
                filePathCallback.onReceiveValue(result); // חובה להחזיר (גם null) אחרת הבורר נתקע לנצח
                filePathCallback = null;
            }
        } else {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && web != null && web.canGoBack()) {
            web.goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}

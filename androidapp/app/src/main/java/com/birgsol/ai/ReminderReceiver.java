package com.birgsol.ai;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONObject;

import java.util.Iterator;

// ⏰ מקבל אזעקה שנקבעה ע"י NotifyBridge.schedule ומציג התראת-מערכת — רץ גם כשהאפליקציה סגורה לגמרי.
// בנוסף: מקבל BOOT_COMPLETED ומזיין מחדש את כל התזכורות העתידיות אחרי כיבוי/הדלקה של הטלפון.
public class ReminderReceiver extends BroadcastReceiver {

    private static final String PREFS = "birgsol_go";
    private static final String KEY   = "reminders";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        try {
            String action = intent != null ? intent.getAction() : null;
            // 🔁 אחרי reboot — מזיינים מחדש את כל התזכורות שעוד לא עברו
            if (action != null && (Intent.ACTION_BOOT_COMPLETED.equals(action)
                    || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                    || "com.htc.intent.action.QUICKBOOT_POWERON".equals(action))) {
                rearmAll(ctx);
                return;
            }
            // 🔔 אזעקת תזכורת ירתה — מציגים התראה
            String title = intent.getStringExtra("title");
            String body  = intent.getStringExtra("body");
            String id    = intent.getStringExtra("id");
            if (title == null) title = "BIRGSOL GO";
            if (body == null) body = "";
            // 🐶 תזכורת של Opes → הפנים שלו + מוזיקת BIRGSOL
            if (id != null && id.startsWith("op")) { OpesSync.notify(ctx, OpesSync.CH_REM, title, body, id.hashCode()); removePref(ctx, id); return; }
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                // יוצרים את הערוץ שוב ליתר ביטחון (התהליך עלול להיות מת כשהאזעקה יורה)
                if (Build.VERSION.SDK_INT >= 26) {
                    NotificationChannel ch = new NotificationChannel("birgsol", "BIRGSOL AI", NotificationManager.IMPORTANCE_HIGH);
                    ch.setDescription("BIRGSOL AI reminders");
                    nm.createNotificationChannel(ch);
                }
                // לחיצה על ההתראה → פותחת את האפליקציה
                PendingIntent contentPi = null;
                try {
                    Intent open = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
                    if (open != null) {
                        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        contentPi = PendingIntent.getActivity(ctx, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                    }
                } catch (Exception ignored) {}
                Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                        ? new Notification.Builder(ctx, "birgsol")
                        : new Notification.Builder(ctx);
                b.setContentTitle(title)
                 .setContentText(body)
                 .setSmallIcon(android.R.drawable.ic_popup_reminder)
                 .setAutoCancel(true);
                if (contentPi != null) b.setContentIntent(contentPi);
                nm.notify((int) (System.currentTimeMillis() % 100000), b.build());
            }
            // התזכורת מומשה — מוחקים אותה מהאחסון כדי שלא תזויין שוב אחרי reboot
            if (id != null) removePref(ctx, id);
        } catch (Exception ignored) {}
    }

    // ── אחסון מתמשך של תזכורות ממתינות (SharedPreferences כ-JSON) ──
    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
    private static JSONObject load(Context ctx) {
        try { return new JSONObject(prefs(ctx).getString(KEY, "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }
    private static void store(Context ctx, JSONObject obj) {
        try { prefs(ctx).edit().putString(KEY, obj.toString()).apply(); } catch (Exception ignored) {}
    }

    // שומר תזכורת עתידית אחת (ומנקה כאלה שכבר עברו)
    public static void savePref(Context ctx, String id, String title, String body, long at) {
        try {
            if (id == null) id = String.valueOf(at);
            JSONObject all = load(ctx);
            prune(all);
            JSONObject e = new JSONObject();
            e.put("t", title == null ? "BIRGSOL GO" : title);
            e.put("b", body == null ? "" : body);
            e.put("at", at);
            all.put(id, e);
            store(ctx, all);
        } catch (Exception ignored) {}
    }
    public static void removePref(Context ctx, String id) {
        try {
            JSONObject all = load(ctx);
            all.remove(id);
            prune(all);
            store(ctx, all);
        } catch (Exception ignored) {}
    }
    // מסיר רשומות שזמנן כבר עבר
    private static void prune(JSONObject all) {
        long now = System.currentTimeMillis();
        for (Iterator<String> it = all.keys(); it.hasNext(); ) {
            String k = it.next();
            long at = all.optJSONObject(k) != null ? all.optJSONObject(k).optLong("at", 0) : 0;
            if (at <= now) it.remove();
        }
    }

    // 🔁 מזיין מחדש את כל התזכורות העתידיות (נקרא אחרי boot)
    public static void rearmAll(Context ctx) {
        try {
            JSONObject all = load(ctx);
            long now = System.currentTimeMillis();
            boolean changed = false;
            for (Iterator<String> it = all.keys(); it.hasNext(); ) {
                String id = it.next();
                JSONObject e = all.optJSONObject(id);
                if (e == null) { it.remove(); changed = true; continue; }
                long at = e.optLong("at", 0);
                if (at <= now) { it.remove(); changed = true; continue; }
                arm(ctx, id, e.optString("t", "BIRGSOL GO"), e.optString("b", ""), at);
            }
            if (changed) store(ctx, all);
        } catch (Exception ignored) {}
    }

    // ⏰ קובע אזעקה דרך AlarmManager (משותף ל-NotifyBridge ול-re-arm אחרי boot)
    public static void arm(Context ctx, String id, String title, String body, long at) {
        try {
            Intent i = new Intent(ctx, ReminderReceiver.class);
            i.putExtra("title", title == null ? "BIRGSOL GO" : title);
            i.putExtra("body", body == null ? "" : body);
            i.putExtra("id", id == null ? String.valueOf(at) : id);
            int rc = (id != null ? id.hashCode() : (int) (at & 0x7fffffff));
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(ctx, rc, i, flags);
            android.app.AlarmManager am = (android.app.AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi); // ללא הרשאת-אזעקה-מדויקת → קירוב (בלי צורך בהרשאה)
            } else {
                am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Exception ignored) {}
    }
}

package com.birgsol.ai;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/* 🐶 OPES — הודעות ותזכורות במסך ההתראות גם כשהאפליקציה סגורה.
   הטלפון שואל את ה-Worker (אסימון אישי, לא סיסמה) כל ~15 דקות, וגם מיד אחרי שמשימה מתוזמנת אמורה להסתיים. */
public class OpesSync extends BroadcastReceiver {
    static final String CH_MSG = "opes_msg", CH_REM = "opes_rem";
    private static final String API = "https://birgsol-gh.davidyosef2102014.workers.dev";
    private static final String ORIGIN = "https://davidyosef2102014-netizen.github.io";
    static volatile boolean visible = false;                 // האפליקציה על המסך → אין צורך בהתראה

    private static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences("birgsol_opes", Context.MODE_PRIVATE); }

    @Override public void onReceive(final Context ctx, Intent i) {
        String a = i == null ? null : i.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a)) { if (prefs(ctx).contains("token")) scheduleJob(ctx); return; }
        final PendingResult pr = goAsync();
        new Thread(() -> { try { peek(ctx); } finally { pr.finish(); } }).start();
    }

    static void start(final Context ctx, String token) {
        if (token == null || !token.matches("[0-9a-f]{64}")) return;
        SharedPreferences p = prefs(ctx);
        if (!token.equals(p.getString("token", ""))) p.edit().putString("token", token).putLong("last", System.currentTimeMillis()).apply();
        channels(ctx); scheduleJob(ctx);
        new Thread(() -> peek(ctx)).start();
    }
    static void stop(Context ctx) {
        prefs(ctx).edit().clear().apply();
        JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE); if (js != null) js.cancel(4201);
        for (int n = 0; n < 6; n++) { AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE); if (am != null) am.cancel(alarm(ctx, n)); }
    }
    private static void scheduleJob(Context ctx) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE); if (js == null) return;
            for (JobInfo j : js.getAllPendingJobs()) if (j.getId() == 4201) return;
            js.schedule(new JobInfo.Builder(4201, new ComponentName(ctx, OpesJob.class)).setPeriodic(15 * 60 * 1000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build());
        } catch (Exception ignored) {}
    }
    private static PendingIntent alarm(Context ctx, int n) {
        return PendingIntent.getBroadcast(ctx, 4300 + n, new Intent(ctx, OpesSync.class).setAction("com.birgsol.ai.OPES_PEEK"), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static synchronized void peek(Context ctx) {
        HttpURLConnection c = null;
        try {
            SharedPreferences p = prefs(ctx); String token = p.getString("token", ""); if (token.isEmpty()) return;
            long last = p.getLong("last", System.currentTimeMillis());
            c = (HttpURLConnection) new URL(API).openConnection();
            c.setRequestMethod("POST"); c.setDoOutput(true); c.setConnectTimeout(8000); c.setReadTimeout(12000);
            c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("Origin", ORIGIN); c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) BirgsolApp");
            c.getOutputStream().write(new JSONObject().put("op", "opes-peek").put("token", token).put("since", last).toString().getBytes("UTF-8"));
            int code = c.getResponseCode();
            if (code == 401) { stop(ctx); return; }          // הסיסמה הוחלפה / התנתקות
            if (code != 200) return;
            StringBuilder sb = new StringBuilder(); BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8")); String l; while ((l = br.readLine()) != null) sb.append(l); br.close();
            JSONObject j = new JSONObject(sb.toString()); if (!j.optBoolean("ok")) return;
            String name = j.optString("name", "Opis");
            JSONArray ms = j.optJSONArray("msgs"); long max = last;
            if (ms != null) for (int n = 0; n < ms.length(); n++) {
                JSONObject m = ms.getJSONObject(n); long ts = m.optLong("ts"); if (ts <= last) continue; max = Math.max(max, ts);
                if (!visible) notify(ctx, CH_MSG, name, m.optString("t"), m.optString("id").hashCode());
            }
            if (max > last) p.edit().putLong("last", max).apply();
            // תזכורות שנקבעו במכשיר אחר מצלצלות גם כאן. אותו מזהה = אותה אזעקה, אז אין כפילות.
            JSONArray rs = j.optJSONArray("rems");
            if (rs != null) for (int n = 0; n < rs.length(); n++) { JSONObject r = rs.getJSONObject(n); long at = r.optLong("at"); if (at > System.currentTimeMillis()) { ReminderReceiver.arm(ctx, r.optString("id"), "⏰ " + r.optString("text"), name, at); ReminderReceiver.savePref(ctx, r.optString("id"), "⏰ " + r.optString("text"), name, at); } }
            // בדיקה מיד אחרי שמשימה מתוזמנת אמורה להסתיים (ושוב כעבור 2 דקות, אם התעכבה)
            JSONArray nx = j.optJSONArray("next"); AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE); int k = 0;
            if (nx != null && am != null) for (int n = 0; n < nx.length() && k < 6; n++) for (long d : new long[]{100000L, 220000L}) { long at = nx.getLong(n) + d; if (at > System.currentTimeMillis() && k < 6) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm(ctx, k++)); }
        } catch (Exception ignored) {} finally { if (c != null) c.disconnect(); }
    }

    static void channels(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE); if (nm == null) return;
        NotificationChannel m = new NotificationChannel(CH_MSG, "Opis", NotificationManager.IMPORTANCE_HIGH); m.setDescription("הודעות מ-Opis"); nm.createNotificationChannel(m);
        NotificationChannel r = new NotificationChannel(CH_REM, "Opis · תזכורות", NotificationManager.IMPORTANCE_HIGH); r.setDescription("תזכורות עם מוזיקת BIRGSOL");
        r.setSound(chime(ctx), new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()); r.enableVibration(true); nm.createNotificationChannel(r);
    }
    static Uri chime(Context ctx) { return Uri.parse("android.resource://" + ctx.getPackageName() + "/" + R.raw.opes_chime); }

    static void notify(Context ctx, String channel, String title, String body, int id) {
        try {
            channels(ctx); NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE); if (nm == null) return;
            Intent open = new Intent(ctx, MainActivity.class).putExtra("opes", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx, 4400, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(ctx, channel) : new Notification.Builder(ctx);
            b.setContentTitle(title).setContentText(body).setStyle(new Notification.BigTextStyle().bigText(body)).setSmallIcon(R.drawable.ic_opes).setColor(0xFF4285F4)
             .setLargeIcon(BitmapFactory.decodeResource(ctx.getResources(), R.drawable.opes_face)).setAutoCancel(true).setContentIntent(pi);
            if (Build.VERSION.SDK_INT < 26) { b.setPriority(Notification.PRIORITY_HIGH); if (CH_REM.equals(channel)) b.setSound(chime(ctx)); else b.setDefaults(Notification.DEFAULT_ALL); }
            nm.notify(id, b.build());
        } catch (Exception ignored) {}
    }
}

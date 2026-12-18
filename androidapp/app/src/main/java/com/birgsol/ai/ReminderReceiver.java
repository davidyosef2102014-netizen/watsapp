package com.birgsol.ai;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

// ⏰ מקבל אזעקה שנקבעה ע"י NotifyBridge.schedule ומציג התראת-מערכת — רץ גם כשהאפליקציה סגורה לגמרי.
public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        try {
            String title = intent.getStringExtra("title");
            String body = intent.getStringExtra("body");
            if (title == null) title = "BIRGSOL GO";
            if (body == null) body = "";
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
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
        } catch (Exception ignored) {}
    }
}

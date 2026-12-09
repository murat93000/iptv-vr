package fr.murat.iptvvr;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Garde le serveur local (127.0.0.1) actif en arrière-plan pour la VR dans le navigateur du casque. */
public class ProxyService extends Service {
    @Override public int onStartCommand(Intent i, int f, int id) {
        String ch = "iptvvr";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(ch, "Serveur local IPTV VR", NotificationManager.IMPORTANCE_LOW));
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, ch) : new Notification.Builder(this);
        Notification n = b.setContentTitle("IPTV VR").setContentText("Serveur local actif (VR dans le navigateur)")
                .setSmallIcon(android.R.drawable.ic_media_play).setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(1, n);
        LocalServer.ensureStarted();
        return START_STICKY;
    }
    @Override public IBinder onBind(Intent i) { return null; }
}

/*
 * This is the source code of Telegram for Android v. 1.3.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.messenger;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import org.unigram.android.settings.UnigramGeneralSettings;

public class NotificationsService extends Service {

    @Override
    public void onCreate() {
        super.onCreate();
        if (!org.unigram.android.security.UnigramDeviceProfile.isReady()) { stopSelf(); return; }
        ApplicationLoader.postInitApplication();
        if (UnigramGeneralSettings.bool("PushServiceTypeInAppDialog")) {
            String CHANNEL_ID = "push_service_channel";
            NotificationManager notificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, (UnigramGeneralSettings.russian() ? "Служба уведомлений Unigram" : "Unigram notification service"), NotificationManager.IMPORTANCE_DEFAULT);
            notificationManager.createNotificationChannel(channel);
            }
            Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setShowWhen(false)
                    .setOngoing(true)
                    .setSmallIcon(R.drawable.neko_notification)
                    .setContentText((UnigramGeneralSettings.russian() ? "Служба уведомлений Unigram" : "Unigram notification service"))
                    .build();
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(9999, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
                } else {
                    startForeground(9999, notification);
                }
            } catch (Throwable e) {
                Log.e("TFOSS", "Failed to start push service");
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!org.unigram.android.security.UnigramDeviceProfile.isReady()) return START_NOT_STICKY;
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    public void onDestroy() {
        super.onDestroy();
        if (!org.unigram.android.security.UnigramDeviceProfile.isReady()) return;
        try {
            stopForeground(true);
        } catch (Throwable ignore) {
        }
        SharedPreferences preferences = MessagesController.getGlobalNotificationsSettings();
        if (UnigramGeneralSettings.integer("PushServiceType") == 0 && preferences.getBoolean("pushService", true)) {
            Intent intent = new Intent("org.telegram.start");
            intent.setPackage(getPackageName());
            try {
                sendBroadcast(intent);
            } catch (Exception ex) {
            }
        }
    }
}

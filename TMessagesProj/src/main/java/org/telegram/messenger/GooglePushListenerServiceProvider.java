package org.telegram.messenger;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.text.TextUtils;

import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.FirebaseMessaging;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.unigram.android.settings.UnigramGeneralSettings;
import org.unigram.android.settings.UnigramPushPreferences;

public class GooglePushListenerServiceProvider implements PushListenerController.IPushListenerServiceProvider {

    public static final GooglePushListenerServiceProvider INSTANCE = new GooglePushListenerServiceProvider();

    private static final String FIREBASE_MESSAGING_PREFERENCES = "com.google.firebase.messaging";
    private static final String FIREBASE_AUTO_INIT_PREFERENCE = "auto_init";

    private static final Object pushStateLock = new Object();
    private static final AtomicBoolean tokenDeletionInProgress = new AtomicBoolean(false);
    private static final AtomicBoolean disabledCleanupCompleted = new AtomicBoolean(false);
    private static final AtomicInteger selectedGooglePushState = new AtomicInteger(-1);
    private static final AtomicInteger pushStateGeneration = new AtomicInteger(0);

    private Boolean hasServices;

    public GooglePushListenerServiceProvider() {}

    @Override
    public String getLogTitle() {
        return "Google Play Services";
    }

    @Override
    public int getPushType() {
        return PushListenerController.PUSH_TYPE_FIREBASE;
    }

    @Override
    public void onRequestPushToken() {
        String currentPushString = SharedConfig.pushString;
        if (!TextUtils.isEmpty(currentPushString)) {
            if (BuildVars.DEBUG_PRIVATE_VERSION) {
            }
        } else {
            FileLog.d("FCM Registration not found.");
        }
        requestPushToken();
    }

    public static void syncPushState() {
        Context context = ApplicationLoader.applicationContext;
        if (context == null) {
            return;
        }

        synchronized (pushStateLock) {
            boolean enabled = isGooglePushSelected();
            updateSelectedPushState(enabled);
            setMessagingComponentsEnabled(context, enabled);

            if (enabled) {
                disabledCleanupCompleted.set(false);
                if (tokenDeletionInProgress.get()) {
                    return;
                }
                FirebaseMessaging firebaseMessaging = getFirebaseMessaging(context);
                if (firebaseMessaging != null) {
                    disableNotificationDelegation(firebaseMessaging);
                    firebaseMessaging.setAutoInitEnabled(true);
                }
                return;
            }

            forceFirebaseAutoInitPreferenceDisabled(context);
            FirebaseMessaging firebaseMessaging = getFirebaseMessaging(context);
            if (firebaseMessaging == null) {
                return;
            }
            firebaseMessaging.setAutoInitEnabled(false);
            disableNotificationDelegation(firebaseMessaging);

            if (disabledCleanupCompleted.get()
                    || !tokenDeletionInProgress.compareAndSet(false, true)) {
                return;
            }

            firebaseMessaging.deleteToken().addOnCompleteListener(task -> {
                tokenDeletionInProgress.set(false);
                boolean googlePushSelected = isGooglePushSelected();
                if (task.isSuccessful()) {
                    disabledCleanupCompleted.set(!googlePushSelected);
                    if (!googlePushSelected && BuildVars.LOGS_ENABLED) {
                        FileLog.d("FCM token removed while Google push is disabled");
                    }
                } else {
                    disabledCleanupCompleted.set(false);
                    if (task.getException() != null) {
                        FileLog.e("Failed to remove FCM token while Google push is disabled", task.getException());
                    } else {
                        FileLog.e("Failed to remove FCM token while Google push is disabled");
                    }
                }

                if (googlePushSelected) {
                    syncPushState();
                    requestPushToken();
                }
            });
        }
    }

    private static boolean isGooglePushSelected() {
        int pushServiceType = UnigramGeneralSettings.integer("PushServiceType");
        return pushServiceType == 1 || pushServiceType == 3;
    }

    private static void updateSelectedPushState(boolean enabled) {
        int newState = enabled ? 1 : 0;
        int previousState = selectedGooglePushState.getAndSet(newState);
        if (previousState != newState) {
            pushStateGeneration.incrementAndGet();
        }
    }

    private static void setMessagingComponentsEnabled(Context context, boolean enabled) {
        ComponentName receiver = new ComponentName(context, "com.google.firebase.iid.FirebaseInstanceIdReceiver");
        ComponentName appService = new ComponentName(context, GcmPushListenerService.class);
        ComponentName firebaseService = new ComponentName(context, "com.google.firebase.messaging.FirebaseMessagingService");

        if (enabled) {
            setComponentState(context, appService, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT);
            setComponentState(context, firebaseService, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT);
            setComponentState(context, receiver, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT);
        } else {
            setComponentState(context, receiver, PackageManager.COMPONENT_ENABLED_STATE_DISABLED);
            setComponentState(context, appService, PackageManager.COMPONENT_ENABLED_STATE_DISABLED);
            setComponentState(context, firebaseService, PackageManager.COMPONENT_ENABLED_STATE_DISABLED);
        }
    }

    private static void setComponentState(Context context, ComponentName component, int desiredState) {
        try {
            PackageManager packageManager = context.getPackageManager();
            if (packageManager.getComponentEnabledSetting(component) != desiredState) {
                packageManager.setComponentEnabledSetting(
                        component,
                        desiredState,
                        PackageManager.DONT_KILL_APP
                );
            }
        } catch (Throwable e) {
            FileLog.e("Failed to change FCM component state for " + component.getClassName(), e);
        }
    }

    private static void forceFirebaseAutoInitPreferenceDisabled(Context context) {
        // Firebase reads its saved value before manifest metadata, so update it before manual initialization.
        boolean saved = context.getSharedPreferences(FIREBASE_MESSAGING_PREFERENCES, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(FIREBASE_AUTO_INIT_PREFERENCE, false)
                .commit();
        if (!saved) {
            FileLog.e("Failed to persist disabled Firebase Messaging auto-init state");
        }
    }

    private static FirebaseMessaging getFirebaseMessaging(Context context) {
        try {
            if (FirebaseApp.initializeApp(context) == null) {
                FileLog.e("Unable to initialize Firebase while synchronizing Google push state");
                return null;
            }
            return FirebaseMessaging.getInstance();
        } catch (Throwable e) {
            FileLog.e("Failed to initialize Firebase Messaging", e);
            return null;
        }
    }

    private static void disableNotificationDelegation(FirebaseMessaging firebaseMessaging) {
        try {
            FirebaseMessaging.class.getMethod("setNotificationDelegationEnabled", boolean.class)
                    .invoke(firebaseMessaging, false);
        } catch (NoSuchMethodException ignored) {
            // Firebase 22 does not implement notification delegation.
        } catch (Throwable e) {
            FileLog.e("Failed to disable Firebase notification delegation", e);
        }
    }

    private static void requestPushToken() {
        if (!isGooglePushSelected() || tokenDeletionInProgress.get()) {
            return;
        }
        int requestGeneration = pushStateGeneration.get();

        Utilities.globalQueue.postRunnable(() -> {
            FirebaseMessaging firebaseMessaging;
            synchronized (pushStateLock) {
                if (!isGooglePushSelected() || requestGeneration != pushStateGeneration.get()) {
                    return;
                }

                firebaseMessaging = getFirebaseMessaging(ApplicationLoader.applicationContext);
                if (firebaseMessaging == null
                        || !isGooglePushSelected()
                        || requestGeneration != pushStateGeneration.get()) {
                    return;
                }

                disableNotificationDelegation(firebaseMessaging);
                firebaseMessaging.setAutoInitEnabled(true);
            }
            try {
                firebaseMessaging.getToken()
                        .addOnCompleteListener(task -> {
                            if (!isGooglePushSelected()) {
                                disabledCleanupCompleted.set(false);
                                syncPushState();
                                return;
                            }
                            if (!task.isSuccessful()) {
                                FileLog.d("Failed to get regid");
                                SharedConfig.pushStringStatus = "__FIREBASE_FAILED__";
                                PushListenerController.sendRegistrationToServer(PushListenerController.PUSH_TYPE_FIREBASE, null);
                                return;
                            }
                            String token = task.getResult();
                            if (!TextUtils.isEmpty(token)) {
                                PushListenerController.sendRegistrationToServer(PushListenerController.PUSH_TYPE_FIREBASE, token);
                            }
                        });
            } catch (Throwable e) {
                FileLog.e(e);
            }
        });
    }

    @Override
    public boolean hasServices() {
        if (hasServices == null) {
            try {
                int resultCode = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(ApplicationLoader.applicationContext);
                hasServices = resultCode == ConnectionResult.SUCCESS;
            } catch (Exception e) {
                FileLog.e(e);
                hasServices = false;
            }
        }
        return hasServices;
    }
}

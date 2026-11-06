package org.unigram.android.security;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** Shown before account startup while old data is migrated or a device key is unavailable. */
public final class UnigramProfileActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView text;
    private ProgressBar progress;
    private Button retry;
    private Button enable;
    private Button skip;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (isFinishing()) return;
            if (UnigramDeviceProfile.isReady()) {
                org.telegram.messenger.ApplicationLoader.applicationLoaderInstance.completeProfileStartup();
                final Intent resume = getIntent().getParcelableExtra("unigram_resume");
                final String target = resume != null && resume.getComponent() != null
                        ? resume.getComponent().getClassName() : "";
                final Intent next = target.equals("org.telegram.ui.LaunchActivity")
                        || target.equals("org.telegram.ui.ExternalActionActivity")
                        || target.equals("org.telegram.ui.PopupNotificationActivity") ? resume
                        : new Intent(UnigramProfileActivity.this, org.telegram.ui.LaunchActivity.class);
                startActivity(next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                finish();
                return;
            }
            final boolean running = UnigramDeviceProfile.isPreparing();
            final boolean choosing = UnigramEncryptionMode.needsChoice();
            progress.setVisibility(running ? View.VISIBLE : View.GONE);
            retry.setVisibility(running || choosing ? View.GONE : View.VISIBLE);
            enable.setVisibility(choosing ? View.VISIBLE : View.GONE);
            skip.setVisibility(choosing ? View.VISIBLE : View.GONE);
            text.setText(choosing ? UnigramEncryptionMode.label(
                    "Включить шифрование данных на этом устройстве? Оно защитит переписку, ключи входа, настройки, темы и фон. Выбор можно изменить в Настройки Unigram → Безопасность.",
                    "Enable data encryption on this device? It protects messages, login keys, settings, themes and wallpapers. You can change this later in Unigram settings → Security.")
                    : running ? UnigramDeviceProfile.progress() : UnigramDeviceProfile.ERROR_TEXT);
            if (running) handler.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        final LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        final int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        text = new TextView(this);
        text.setTextSize(18);
        text.setGravity(Gravity.CENTER);
        progress = new ProgressBar(this);
        retry = new Button(this);
        retry.setText("Закрыть Unigram");
        retry.setOnClickListener(v -> {
            // Opening Unigram again reinitializes providers and Application.onCreate.
            // No profile reset, and no unreliable background activity launch.
            finishAndRemoveTask();
            android.os.Process.killProcess(android.os.Process.myPid());
        });
        enable = new Button(this);
        enable.setText(UnigramEncryptionMode.label("Включить шифрование", "Enable encryption"));
        enable.setOnClickListener(v -> choose(true));
        skip = new Button(this);
        skip.setText(UnigramEncryptionMode.label("Без шифрования", "Without encryption"));
        skip.setOnClickListener(v -> choose(false));
        layout.addView(progress);
        layout.addView(text);
        layout.addView(enable);
        layout.addView(skip);
        layout.addView(retry);
        setContentView(layout);
        if (!UnigramDeviceProfile.isLocked() && !UnigramEncryptionMode.needsChoice()) {
            UnigramDeviceProfile.prepareAsync(getApplicationContext());
        }
    }

    @Override protected void onResume() {
        super.onResume();
        handler.removeCallbacks(refresh);
        handler.post(refresh);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    private void choose(boolean useEncryption) {
        try {
            UnigramEncryptionMode.choose(getApplicationContext(), useEncryption);
            if (UnigramDeviceProfile.initialize(getApplicationContext()) && !UnigramDeviceProfile.isReady()) {
                UnigramDeviceProfile.prepareAsync(getApplicationContext());
            }
            handler.removeCallbacks(refresh);
            refresh.run();
        } catch (Exception e) {
            text.setText(UnigramEncryptionMode.label("Не удалось сохранить выбор. Повторите попытку.",
                    "Could not save your choice. Please try again."));
        }
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(refresh);
        super.onDestroy();
    }
}

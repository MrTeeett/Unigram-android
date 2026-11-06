package org.unigram.android.proxy;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import org.telegram.ui.CameraScanActivity;
import java.lang.ref.WeakReference;

/** Native camera/gallery QR reader; scanned data is reviewed before import. */
public final class UnigramXrayQrActivity extends CameraScanActivity {
    private static final int CAMERA_REQUEST = 7412;
    private boolean requestedCamera, delivered, destroyed;

    public UnigramXrayQrActivity(UnigramXrayActivity parent) {
        super(TYPE_QR, true);
        WeakReference<UnigramXrayActivity> owner = new WeakReference<>(parent);
        setDelegate(new CameraScanActivityDelegate() {
            @Override public void didFindQr(String text) {
                UnigramXrayActivity target = owner.get();
                if (!destroyed && !delivered && target != null && text != null && !text.trim().isEmpty()) {
                    delivered = true;
                    target.acceptQr(text);
                }
            }
            @Override public String getSubtitleText() {
                return UnigramXrayUi.label("Сканируйте QR подписки или конфигурации. Можно выбрать изображение из галереи.",
                        "Scan a subscription or configuration QR. You can also choose an image from the gallery.");
            }
        });
    }

    @Override public void onResume() {
        super.onResume();
        if (getParentActivity() == null || destroyed || delivered) return;
        if (deliverImportResult()) return;
        if (!getParentActivity().getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) return;
        if (Build.VERSION.SDK_INT >= 23 && getParentActivity().getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
                && getParentActivity().checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (!requestedCamera) {
                requestedCamera = true;
                getParentActivity().requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_REQUEST);
            }
            return;
        }
        resumeImportScanner();
    }

    @Override public void onRequestPermissionsResultFragment(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResultFragment(requestCode, permissions, results);
        if (requestCode == CAMERA_REQUEST && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED
                && !isPaused() && !destroyed && !delivered) resumeImportScanner();
    }

    @Override public void onPause() { pauseImportScanner(); super.onPause(); }
    @Override public void onFragmentDestroy() { destroyed = true; super.onFragmentDestroy(); }
}

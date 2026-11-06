package org.unigram.android.settings;

import android.content.SharedPreferences;
import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Build;
import android.text.InputType;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.TextView;
import org.json.JSONObject;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.unigram.shared.contracts.UnigramSettingsSync;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionIntroActivity;
import org.telegram.ui.CameraScanActivity;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class UnigramServerSyncActivity extends UnigramSettingsFragment {
    private static final int CONNECT = 1, QR_REQUEST = 2, PING = 4, CLOUD = 5, LOCAL = 6, AUTO = 7, FIELDS = 8, APPLY = 9, CANCEL = 10, SSH = 11, FORGET = 12, UPDATE_SERVER = 13, REMOVE_SERVER = 14, QR = 15, SCAN = 16, HISTORY = 17, ACCOUNTS = 18, INVITE_ACCOUNT = 19, INFO = 20, VPS = 22;
    private JSONObject serverInfo = new JSONObject();
    private boolean infoLoading, legacyServer;
    private UnigramServerManagement.Operation infoOperation, managementOperation;
    private boolean busy, pinging, changing;
    private String ping = "";
    private boolean destroyed;
    private UnigramSyncPairing pairing;
    private AlertDialog pairingDialog;
    private BottomSheet scanSheet;
    private Runnable scanResult;
    private int scanGeneration;
    private String status = "";
    private UnigramSettingsFile.Preview preview;
    private final Map<Integer, UnigramSettingsFile.Change> changes = new HashMap<>();
    private final Set<String> approved = new HashSet<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener enabledListener =
            (preferences, key) -> AndroidUtilities.runOnUIThread(this::refreshEnabled);
    private static String label(String ru, String en) { return UnigramGeneralSettings.russian() ? ru : en; }
    static UnigramServerSyncActivity forPreview(int account, UnigramSettingsFile.Preview preview) {
        UnigramServerSyncActivity result = new UnigramServerSyncActivity();
        result.currentAccount = account;
        result.preview = preview;
        for (UnigramSettingsFile.Change change : preview.changes) {
            if (change.group == UnigramSettingsFile.Group.PREFERENCES) result.approved.add(change.id);
        }
        return result;
    }
    @Override public boolean onFragmentCreate() {
        if (!super.onFragmentCreate()) return false;
        UnigramServerSync.addEnabledListener(enabledListener);
        serverInfo = UnigramServerManagement.cached(currentAccount);
        return true;
    }
    @Override public void onResume() {
        super.onResume();
        if (infoOperation != null && infoOperation.cancelled) { infoOperation = null; infoLoading = false; }
        if (managementOperation != null && managementOperation.cancelled) { managementOperation = null; busy = false; }
        refreshEnabled();
        if (!busy && preview == null) loadInfo();
        if (pairing != null) AndroidUtilities.runOnUIThread(() -> { if (pairing != null) pairing.resume(); }, 200);
    }
    @Override public void onPause() {
        if (infoOperation != null) { infoOperation.cancel(); infoOperation = null; infoLoading = false; }
        if (managementOperation != null) { managementOperation.cancel(); managementOperation = null; busy = false; }
        boolean waiting = pairing != null;
        stopPairing(); stopScanner();
        if (waiting) { busy = false; refresh(); }
        super.onPause();
    }
    @Override protected CharSequence getTitle() { return label("Сервер синхронизации", "Sync server"); }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (isSearchIndexing()) serverInfo = UnigramServerManagement.cached(currentAccount);
        changes.clear();
        if (busy) {
            items.add(UItem.asShadow(label("Подключение…", "Connecting…")));
            items.add(UnigramGeneralSettingsCell.Factory.button(CANCEL, label("Остановить запрос", "Stop request"))); return;
        }
        if (preview != null) {
            items.add(UItem.asHeader(label("Изменения с сервера", "Changes from the server")));
            int id = 100;
            for (UnigramSettingsFile.Change change : preview.changes) {
                UnigramSettingsSync.Field field = UnigramSettingsSync.find(change.id);
                if (change.group == UnigramSettingsFile.Group.NETWORK || change.group == UnigramSettingsFile.Group.RESOURCES) {
                    items.add(UItem.asShadow(UnigramSettingsTransfer.title(field) + ": " + label("требует отдельного применения", "requires separate approval"))); continue;
                }
                changes.put(id, change);
                String detail = field.secret ? label("Изменить выбранный API-ключ", "Update selected API key")
                        : abbreviate(UnigramSettingsTransfer.display(field, change.before)) + " → " + abbreviate(UnigramSettingsTransfer.display(field, change.after));
                items.add(UnigramGeneralSettingsCell.Factory.check(id++, UnigramSettingsTransfer.title(field) + "\n" + detail).setChecked(approved.contains(change.id)));
            }
            if (preview.changes.isEmpty()) items.add(UItem.asShadow(label("Настройки совпадают", "Settings already match")));
            items.add(UnigramGeneralSettingsCell.Factory.button(APPLY, label("Применить выбранные", "Apply selected changes")));
            items.add(UnigramGeneralSettingsCell.Factory.button(CANCEL, label("Закрыть предпросмотр", "Close preview")));
            items.add(UItem.asShadow(label("Неотмеченные изменения останутся локальными: их синхронизация будет выключена. Общие настройки меняются для всех аккаунтов на устройстве.",
                    "Unchecked fields will stay local with sync disabled. Common settings affect every account on this device."))); return;
        }
        items.add(UItem.asHeader(label("Подключение", "Connection")));
        boolean revoked = serverInfo.optBoolean("access_revoked");
        items.add(UItem.asShadow((revoked ? label("Доступ отозван владельцем", "Access revoked by the owner") : serverInfo.optBoolean("connected") ? label("Подключён", "Connected") : label("Не подключён", "Not connected")) + "\n" + serverInfo.optString("endpoint")));
        JSONObject access = serverInfo.optJSONObject("access");
        boolean owner = access != null && (access.optBoolean("owner") || access.optBoolean("administrator")) && !revoked;
        if (access != null) items.add(UItem.asShadow(owner ? label("Ваш аккаунт — администратор. Управление доступно на всех его подключённых устройствах.", "Your account administers the server. Manage it from all its connected devices.")
                : access.optBoolean("migration_required") ? label("Владелец старой установки ещё не закреплён. Требуется однократное подтверждение через SSH.", "The existing installation needs a one-time owner assignment through SSH.") : label("Ваш аккаунт — пользователь", "Your account is a user")));
        if (serverInfo.has("version")) {
            items.add(UItem.asHeader(label("Сервер", "Server")));
            items.add(UItem.asShadow(label("Версия сервера: ", "Server version: ") + serverInfo.optString("version")));
            JSONObject updates = serverInfo.optJSONObject("updates");
            String automatic = updates == null || !updates.optBoolean("known") ? label("Неизвестно", "Unknown")
                    : "error".equals(updates.optString("status")) ? label("Ошибка настройки расписания", "Schedule configuration error")
                    : updates.optBoolean("enabled") ? label("Включены", "Enabled") : label("Выключены", "Disabled");
            String detail = updates != null && updates.optBoolean("known") ? "\n" + updates.optString("channel") + " · " + label("каждые ", "every ") + updates.optLong("interval_seconds")/3600 + label(" ч", " h") : "";
            items.add(UItem.asShadow(label("Автообновления: ", "Automatic updates: ") + automatic + detail));
        }
        if (connected()) items.add(UnigramGeneralSettingsCell.Factory.button(INFO, infoLoading ? label("Обновление сведений…", "Refreshing information…") : label("Обновить сведения о сервере", "Refresh server information")));
        if (!status.isEmpty()) items.add(UItem.asShadow(status));
        items.add(UItem.asHeader(label("Подключение устройств", "Connect devices")));
        items.add(UItem.asShadow(label("Покажите QR на одном устройстве и отсканируйте на другом. Подключение нужно подтвердить там, где сервер уже настроен. На обоих устройствах нужен один Telegram-аккаунт.",
                "Show a QR on one device and scan it on the other. Approve the connection on the enrolled device. Both devices need the same Telegram account.")));
        if (connected()) {
            items.add(UnigramGeneralSettingsCell.Factory.button(QR, label("Показать QR для нового устройства", "Show QR for a new device")));
        } else {
            items.add(UnigramGeneralSettingsCell.Factory.button(QR_REQUEST, label("Показать QR этого устройства", "Show this device's QR")));
        }
        items.add(UnigramGeneralSettingsCell.Factory.button(SCAN, connected()
                ? label("Сканировать QR нового устройства", "Scan a new device's QR")
                : label("Сканировать QR другого устройства", "Scan another device's QR")));
        items.add(UnigramGeneralSettingsCell.Factory.button(CONNECT, label("Ввести код QR или приглашения", "Enter QR or invitation code")));
        items.add(UItem.asHeader(label("Настройки синхронизации", "Sync settings")));
        if (connected()) {
            items.add(UnigramGeneralSettingsCell.Factory.of(AUTO, label("Автоматическая синхронизация", "Automatic sync"),
                    null, null, UnigramServerSync.enabled(currentAccount), true, !changing));
            boolean server = UnigramServerSync.historyAvailable(currentAccount);
            boolean history = server && UnigramChatSettings.bool("EnableSaveDeletedMessages");
            items.add(UnigramGeneralSettingsCell.Factory.of(HISTORY, label("Синхронизация архива", "Sync message archive"),
                    !server ? label("Доступно только через сервер", "Available with server sync only")
                            : !history ? label("Включите сохранение удалённых сообщений", "Enable saving deleted messages")
                            : label("Зашифрованные сообщения; загрузка для открытого чата", "Encrypted messages; download for the open chat"),
                    null, UnigramServerSync.historyEnabled(currentAccount), true, history && !changing));
            items.add(UnigramGeneralSettingsCell.Factory.of(PING, label("Пинг", "Ping"), null, ping, false, false, !pinging));
            items.add(UnigramGeneralSettingsCell.Factory.button(CLOUD, label("Проверить изменения с сервера", "Review server changes")));
            items.add(UnigramGeneralSettingsCell.Factory.button(LOCAL, label("Отправить локальные настройки", "Publish local settings")));
        }
        items.add(UnigramGeneralSettingsCell.Factory.button(FIELDS, label("Выбор настроек", "Choose settings")));
        items.add(UItem.asHeader(label("Сервер и доступ", "Server and access")));
        if (owner) {
            items.add(UnigramGeneralSettingsCell.Factory.button(ACCOUNTS, label("Подключённые аккаунты", "Connected accounts")));
            items.add(UnigramGeneralSettingsCell.Factory.button(INVITE_ACCOUNT, label("Пригласить другой Telegram-аккаунт", "Invite another Telegram account")));
            items.add(UnigramGeneralSettingsCell.Factory.button(UPDATE_SERVER, label("Проверить обновления сервера", "Check server updates")));
            items.add(UnigramGeneralSettingsCell.Factory.button(SSH, label("Доступ и автообновления сервера", "Server access and automatic updates")));
        } else if (!serverInfo.optBoolean("connected")) items.add(UnigramGeneralSettingsCell.Factory.button(SSH, label("Настроить сервер по SSH", "Set up server over SSH")));
        else if (legacyServer) items.add(UnigramGeneralSettingsCell.Factory.button(UPDATE_SERVER, label("Обновить сервер для управления аккаунтами", "Update the server for account management")));
        else if (access != null && access.optBoolean("migration_required")) items.add(UnigramGeneralSettingsCell.Factory.button(SSH, label("Назначить владельца через SSH", "Assign owner over SSH")));
        items.add(UnigramGeneralSettingsCell.Factory.button(VPS, label("Восстановить подключение через VPS", "Recover a connection through VPS")));
        if (connected()) items.add(UnigramGeneralSettingsCell.Factory.button(FORGET, label("Забыть подключение на этом устройстве", "Forget this device's connection")));
        items.add(UItem.asShadow(label("Данные шифруются на устройстве. Пока приложение открыто, сервер сообщает об изменениях через HTTPS. В фоне Android выбирает время проверки. Сеть, ресурсы и API-ключи выключены по умолчанию.",
                "Data is encrypted on this device. While the app is open, the server sends change notifications over HTTPS. Android schedules background checks. Network, resources and API keys are off by default.")));
    }
    private static String abbreviate(String value) { return value.length() <= 80 ? value : value.substring(0, 80) + "…"; }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
    private void refresh() { if (!destroyed && listView != null && listView.adapter != null) listView.adapter.update(true); }
    private void refreshEnabled() {
        if (destroyed) return;
        serverInfo = UnigramServerManagement.cached(currentAccount);
        if (!connected()) {
            ping = "";
            legacyServer = false;
        }
        refresh();
    }
    private void toggleComplete(UnigramServerSync.Result result) {
        if (destroyed) return;
        changing = false;
        if ("enabled".equals(result.message) || "paused".equals(result.message)
                || "history_enabled".equals(result.message) || "history_paused".equals(result.message)) {
            status = "";
            refreshEnabled();
        } else complete(result);
    }
    private void pingServer() {
        if (pinging) return;
        pinging = true;
        ping = "…";
        refresh();
        UnigramServerSync.ping(currentAccount, result -> {
            if (destroyed) return;
            pinging = false;
            boolean success = result.message.startsWith("ping:");
            ping = success ? result.message.substring(5) + label(" мс", " ms") : "";
            status = success ? "" : message(result.message);
            refresh();
        });
    }
    private void begin() { busy = true; refresh(); }
    private void loadInfo() {
        if (infoLoading || destroyed) return;
        infoLoading = true; refresh();
        infoOperation = UnigramServerManagement.info(currentAccount, result -> {
            if (destroyed) return;
            infoLoading = false; infoOperation = null; serverInfo = UnigramServerManagement.cached(currentAccount);
            legacyServer = "server_upgrade_required".equals(result.message);
            if ("server_info".equals(result.message)) status = "";
            else if (!"busy".equals(result.message) && !"not_connected".equals(result.message)) status = message(result.message);
            refresh();
        });
    }
    private void complete(UnigramServerSync.Result result) {
        if (destroyed) return;
        busy = false;
        serverInfo = UnigramServerManagement.cached(currentAccount);
        status = message(result.message);
        if (result.preview != null) {
            preview = result.preview; approved.clear();
            for (UnigramSettingsFile.Change change : preview.changes) {
                if (change.group == UnigramSettingsFile.Group.PREFERENCES) approved.add(change.id);
            }
        }
        refresh();
        if ("connected".equals(result.message) && getParentActivity() != null) {
            showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(label("Устройство подключено", "Device connected"))
                    .setMessage(label("Загрузить сохранённые на сервере настройки? Вы сможете проверить изменения перед применением. После этого можно включить автоматическую синхронизацию.",
                            "Load the settings saved on the server? You can review changes before applying them. You can then enable automatic sync."))
                    .setPositiveButton(label("Проверить изменения", "Review changes"), (dialog, which) -> { begin(); UnigramServerSync.synchronize(currentAccount, true, false, this::complete); })
                    .setNegativeButton(label("Позже", "Later"), null).create());
            return;
        }
        if ("account_invitation".equals(result.message) && result.code != null && getParentActivity() != null) {
            UnigramServerAccountsActivity.showInvitation(this, result.code);
        }
    }
    static String message(String value) {
        if (value.equals("history_enabled")) return label("Синхронизация архива включена", "Message archive sync enabled");
        if (value.equals("history_paused")) return label("Синхронизация архива выключена", "Message archive sync disabled");
        if (value.equals("history_server_only")) return label("Архив доступен только через сервер", "Message archive sync requires the server");
        if (value.startsWith("ping:")) return label("Сервер доступен · ", "Server is reachable · ") + value.substring(5) + label(" мс", " ms");
        switch (value) {
            case "account_revoked": return label("Доступ отозван владельцем. Подключитесь по новому приглашению.", "Access was revoked by the owner. Connect with a new invitation.");
            case "account_revoked_done": return label("Доступ аккаунта отозван на всех устройствах", "Account access revoked on every device");
            case "account_invitation": return label("Приглашение действует 5 минут и подключает отдельный аккаунт", "This five-minute invitation connects a separate account");
            case "administration_saved": return label("Данные управления сохранены", "Management access saved");
            case "administration_sync_failed": return label("Сведения о сервере получены, но зашифрованные данные управления не переданы. Локальный доступ сохранён; повторите обновление сведений.", "Server information is available, but encrypted management access did not sync. Local access remains; refresh information again.");
            case "administration_forgotten": return label("Сохранённые данные управления удалены", "Saved management access removed");
            case "secure_store_failed": return label("Не удалось сохранить данные в защищённом хранилище", "Could not save data in secure storage");
            case "server_upgrade_required": return label("Для управления аккаунтами требуется обновить сервер. Текущая синхронизация сохранена.", "Update the server for account management. Existing sync is retained.");
            case "owner_migration_required": return label("Нужно однократно закрепить владельца существующей установки через SSH", "Assign the existing installation's owner once through SSH");
            case "cloud_cleared": return label("Облачные настройки и архивы очищены. Подключения и локальные данные сохранены; автоматический обмен выключен.",
                    "Cloud settings and archives cleared. Connections and local data are retained; automatic exchange is disabled.");
            case "clear_owner_required": return label("Подтвердите это устройство через уже подключённое устройство своего аккаунта.",
                    "Approve this device from an enrolled device of your account.");
            case "connected": return label("Подключено. При первом включении автосинхронизация сохранит выбранные локальные настройки. Серверную копию можно сначала восстановить.",
                    "Connected. First-time automatic sync saves the selected local settings. You can restore the server copy beforehand.");
            case "up_to_date": case "synced": return label("Синхронизировано", "Synced");
            case "applied": return label("Настройки применены", "Settings applied");
            case "enabled": return label("Автоматический обмен включён", "Automatic sync enabled");
            case "paused": return label("Автоматический обмен выключен", "Automatic sync disabled");
            case "disconnected": return label("Подключение забыто. Настройки приложения сохранены. Можно подключить сервер заново.", "Connection forgotten. App settings are retained. You can connect again.");
            case "invitation_expired": return label("Код больше не действует. Повторите добавление устройства, чтобы получить новый.", "The code is no longer valid. Repeat Add a device to get a new one.");
            case "pairing_expired": return label("QR истёк. Откройте новый код и повторите сканирование.", "The QR expired. Open a new code and scan again.");
            case "pairing_invalid": return label("Этот QR не подходит: проверьте срок действия и Telegram-аккаунт на обоих устройствах.", "This QR is not valid. Check its expiry and the Telegram account on both devices.");
            case "pairing_sent": return label("Запрос подтверждён. Новое устройство подключится автоматически.", "Request approved. The new device will connect automatically.");
            case "pairing_delivery_failed": return label("Не удалось передать запрос или ответ. Проверьте подключение Telegram на обоих устройствах и создайте новый QR или код.", "Could not deliver the request or reply. Check Telegram connectivity on both devices and create a new QR or code.");
            case "busy": return label("Дождитесь завершения текущего запроса", "Wait for the current request to finish");
            case "not_connected": return label("Сначала подключите сервер", "Connect a server first");
            case "already_connected": return label("Устройство уже подключено", "This device is already connected");
            case "owner_required": return label("Подтвердите управляющие полномочия через другое доверенное устройство этого аккаунта", "Confirm management access using another trusted device of this account");
            case "device_request_required": return label("Создайте запрос этого устройства и подтвердите его на подключённом устройстве своего аккаунта", "Create this device's request and approve it on an enrolled device of your account");
            case "review_required": return label("Проверьте изменения с сервера или явно отправьте локальные настройки", "Review server changes or explicitly publish local settings");
            case "server_reset": case "profile_deleted": case "unauthorized": case "forbidden": case "stale_epoch":
                return label("Доступ изменился. Автоматический обмен остановлен; проверьте профиль на подключённом устройстве своего аккаунта.", "Access changed. Automatic sync stopped; check the profile on an enrolled device of your account.");
            case "invitation": return label("Приглашение готово. Введите код на новом устройстве в течение 5 минут.", "Invitation ready. Enter the code on the new device within 5 minutes.");
            case "device_request": return label("Покажите QR этого устройства уже подключённому устройству и подтвердите подключение там.", "Show this device's QR to an enrolled device and approve the connection there.");
            case "preview": return "";
            default: return label("Сервер недоступен или проверка подлинности не прошла. Данные остаются на устройстве.", "The server is unavailable or authentication failed. Data stays on this device.");
        }
    }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        UnigramSettingsFile.Change change = changes.get(item.id);
        if (change != null) { if (!approved.remove(change.id)) approved.add(change.id); refresh(); return; }
        switch (item.id) {
            case CONNECT: enterConnectionCode(); break;
            case QR: showPairing(true); break;
            case SCAN: scan(); break;
            case QR_REQUEST: showPairing(false); break;
            case PING: pingServer(); break;
            case CLOUD: begin(); UnigramServerSync.synchronize(currentAccount, true, false, this::complete); break;
            case LOCAL:
                showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(label("Отправить выбранные настройки?", "Publish selected settings?"))
                        .setMessage(label("Локальные значения выбранных полей станут новыми изменениями на сервере, включая значения по умолчанию. Другие устройства получат их при синхронизации.",
                                "Selected local values become new server changes, including defaults. Other devices receive them when syncing."))
                        .setPositiveButton(label("Отправить", "Publish"), (dialog, which) -> { begin(); UnigramServerSync.synchronize(currentAccount, true, true, this::complete); })
                        .setNegativeButton(label("Отмена", "Cancel"), null).create()); break;
            case AUTO:
                if (changing) return;
                changing = true; status = ""; refresh();
                UnigramServerSync.setEnabled(currentAccount, !UnigramServerSync.enabled(currentAccount), this::toggleComplete); break;
            case HISTORY:
                if (changing || !UnigramServerSync.historyAvailable(currentAccount) || !UnigramChatSettings.bool("EnableSaveDeletedMessages")) return;
                changing = true; status = ""; refresh();
                UnigramServerSync.setHistoryEnabled(currentAccount, !UnigramServerSync.historyEnabled(currentAccount), this::toggleComplete); break;
            case FIELDS: presentFragment(new UnigramSettingsTransferActivity()); break;
            case APPLY: begin(); UnigramServerSync.apply(currentAccount, preview, approved, result -> { if (result.message.equals("applied")) preview = null; complete(result); }); break;
            case CANCEL: if (pairing != null) { stopPairing(); complete(UnigramServerSync.ok("paused")); } else if (busy) UnigramServerSync.setEnabled(currentAccount, false, this::complete); else { preview = null; refresh(); } break;
            case UPDATE_SERVER: presentFragment(new UnigramSyncSetupActivity(UnigramSyncSetupActivity.Mode.UPDATE)); break;
            case REMOVE_SERVER: presentFragment(new UnigramSyncSetupActivity(UnigramSyncSetupActivity.Mode.REMOVE)); break;
            case VPS: presentFragment(new UnigramSyncSetupActivity(UnigramSyncSetupActivity.Mode.SETUP)); break;
            case SSH: presentFragment(new UnigramSyncSetupActivity(serverInfo.optJSONObject("access") != null && (serverInfo.optJSONObject("access").optBoolean("owner") || serverInfo.optJSONObject("access").optBoolean("administrator") || serverInfo.optJSONObject("access").optBoolean("migration_required")) ? UnigramSyncSetupActivity.Mode.MANAGE : UnigramSyncSetupActivity.Mode.SETUP)); break;
            case INFO: loadInfo(); break;
            case ACCOUNTS: presentFragment(new UnigramServerAccountsActivity()); break;
            case INVITE_ACCOUNT: begin(); managementOperation = UnigramServerManagement.invite(currentAccount, this::complete); break;
            case FORGET:
                showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(label("Забыть подключение?", "Forget this connection?"))
                        .setMessage(label("Локальные ключи, SSH-доступ и кэш будут удалены с этого устройства. Настройки приложения и данные сервера сохранятся. Восстановите подключение через другое доверенное устройство своего аккаунта.",
                                "Local keys, SSH access and cache will be removed from this device. App settings and server data are retained. Restore the connection from another trusted device of your account."))
                        .setPositiveButton(label("Забыть", "Forget"), (dialog, which) -> {
                            if (infoOperation != null) { infoOperation.cancel(); infoOperation = null; infoLoading = false; }
                            begin();
                            UnigramServerSync.forget(currentAccount, result -> {
                                if (destroyed) return;
                                if (!"disconnected".equals(result.message)) { complete(result); return; }
                                busy = false; changing = false; pinging = false;
                                status = ""; ping = ""; preview = null; approved.clear();
                                refreshEnabled();
                            });
                        })
                        .setNegativeButton(label("Отмена", "Cancel"), null).create()); break;
        }
    }
    private interface Input { void accept(String value); }
    @Override public void onFragmentDestroy() {
        destroyed = true; UnigramServerSync.removeEnabledListener(enabledListener);
        if (infoOperation != null) infoOperation.cancel(); if (managementOperation != null) managementOperation.cancel();
        stopPairing(); stopScanner();
        preview = null; approved.clear(); super.onFragmentDestroy();
    }

    private void stopPairing() {
        if (pairing != null) { pairing.stop(); pairing = null; }
        if (pairingDialog != null) { AlertDialog dialog = pairingDialog; pairingDialog = null; dialog.dismiss(); }
    }

    private void showPairing(boolean offering) {
        stopScanner(); stopPairing(); begin();
        pairing = new UnigramSyncPairing(currentAccount, code -> {
            if (destroyed || getParentActivity() == null) { stopPairing(); return; }
            busy = false; refresh();
            try {
                Map<EncodeHintType, Object> hints = new java.util.EnumMap<>(EncodeHintType.class);
                hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M); hints.put(EncodeHintType.MARGIN, 4);
                BitMatrix matrix = new QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 512, 512, hints);
                int[] pixels = new int[matrix.getWidth() * matrix.getHeight()];
                for (int y = 0; y < matrix.getHeight(); y++) for (int x = 0; x < matrix.getWidth(); x++) pixels[y * matrix.getWidth() + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
                Bitmap bitmap = Bitmap.createBitmap(pixels, matrix.getWidth(), matrix.getHeight(), Bitmap.Config.ARGB_8888);
                LinearLayout layout = new LinearLayout(getParentActivity()); layout.setOrientation(LinearLayout.VERTICAL);
                ImageView image = new ImageView(getParentActivity()); image.setImageBitmap(bitmap); image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                image.setContentDescription(label("QR подключения устройства", "Device pairing QR"));
                layout.addView(image, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 256));
                TextView text = new TextView(getParentActivity()); text.setTextSize(14); text.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
                text.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(8), AndroidUtilities.dp(20), AndroidUtilities.dp(8));
                text.setText(offering ? label("На новом устройстве откройте «Сервер синхронизации» → «Сканировать QR другого устройства», затем подтвердите подключение здесь. На ПК можно считать QR из изображения или ввести код. Используйте один Telegram-аккаунт и оставьте это окно открытым. QR действует 5 минут.",
                        "On the new device, open Sync server → Scan another device's QR, then approve the connection here. On a PC, read the QR from an image or enter its code. Use the same Telegram account and keep this window open. This QR expires in 5 minutes.") : label("На уже подключённом телефоне откройте «Сервер синхронизации» → «Сканировать QR нового устройства» и подтвердите подключение. На ПК можно считать QR из изображения или ввести код. Используйте один Telegram-аккаунт и оставьте это окно открытым. QR действует 5 минут.",
                        "On an enrolled phone, open Sync server → Scan a new device's QR and approve the connection. On a PC, read the QR from an image or enter its code. Use the same Telegram account and keep this window open. This QR expires in 5 minutes."));
                layout.addView(text, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
                pairingDialog = new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(offering ? label("QR для нового устройства", "QR for a new device") : label("QR этого устройства", "This device's QR"))
                        .setView(layout).setPositiveButton(label("Копировать код", "Copy code"), null).setNegativeButton(label("Отмена", "Cancel"), null).create();
                if (showDialog(pairingDialog, dialog -> {
                            if (pairingDialog == dialog) { pairingDialog = null; if (pairing != null) { pairing.stop(); pairing = null; } }
                        }) == null) stopPairing();
                else pairingDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> AndroidUtilities.addToClipboard(code));
            } catch (Exception invalid) { stopPairing(); complete(UnigramServerSync.ok("unavailable")); }
        }, result -> {
            stopPairing(); busy = false;
            if ("pairing_request".equals(result.message)) { refresh(); confirmPairing(result.code); }
            else complete(result);
        });
        if (offering) pairing.offer(); else pairing.start();
    }

    private void confirmPairing(String code) {
        if (destroyed || getParentActivity() == null) return;
        try {
            org.json.JSONObject value = UnigramSyncPairing.parse(currentAccount, code);
            String device = value.getString("platform").equals("desktop") ? "Desktop" : "Android";
            showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(label("Подключить новое устройство?", "Connect a new device?"))
                    .setMessage(device + " · " + value.getString("device_id").substring(0, 8) + "\n" + serverInfo.optString("endpoint") + "\n\n" + label("Устройство получит доступ к выбранным настройкам этого Telegram-аккаунта. Зашифрованный ответ будет отправлен в «Избранное» и удалён автоматически.",
                            "The device will gain access to the selected settings for this Telegram account. An encrypted reply will be sent to Saved Messages and deleted automatically."))
                    .setPositiveButton(label("Подключить", "Connect"), (dialog, which) -> { begin(); UnigramSyncPairing.approve(currentAccount, code, this::complete); })
                    .setNegativeButton(label("Отмена", "Cancel"), null).create());
        } catch (Exception invalid) { complete(UnigramServerSync.ok("pairing_invalid")); }
    }

    private void scan() {
        if (getParentActivity() == null) return;
        stopScanner(); stopPairing();
        if (!getParentActivity().getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            enterConnectionCode(); return;
        }
        if (Build.VERSION.SDK_INT >= 23 && getParentActivity().checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            getParentActivity().requestPermissions(new String[]{Manifest.permission.CAMERA}, ActionIntroActivity.CAMERA_PERMISSION_REQUEST_CODE); return;
        }
        final int generation = scanGeneration;
        scanSheet = CameraScanActivity.showAsSheet(this, false, CameraScanActivity.TYPE_QR, new CameraScanActivity.CameraScanActivityDelegate() {
            @Override public void didFindQr(String code) { handleScanResult(generation, code); }
            @Override public String getSubtitleText() { return connected() ? label("Сканируйте QR нового устройства", "Scan the new device's QR") : label("Сканируйте QR другого подключённого устройства", "Scan the other enrolled device's QR"); }
            @Override public void onDismiss() { if (generation == scanGeneration) scanSheet = null; }
        });
    }

    private void handleScanResult(int generation, String code) {
        if (destroyed || generation != scanGeneration || scanResult != null) return;
        scanResult = () -> {
            if (generation != scanGeneration) return;
            scanResult = null;
            if (!destroyed && !isPaused() && !org.telegram.messenger.ApplicationLoader.mainInterfacePaused) {
                stopScanner();
                confirmOrAdd(code);
            }
        };
        AndroidUtilities.runOnUIThread(scanResult, 250);
    }

    private void stopScanner() {
        ++scanGeneration;
        if (scanResult != null) { AndroidUtilities.cancelRunOnUIThread(scanResult); scanResult = null; }
        if (scanSheet != null) { BottomSheet sheet = scanSheet; scanSheet = null; sheet.dismiss(); }
    }

    private void confirmOrAdd(String code) {
        switch (UnigramSyncPairingCode.action(code, connected())) {
            case JOIN_OFFER: joinOffer(code); break;
            case APPROVE_REQUEST: confirmPairing(code); break;
            case ACCEPT_INVITATION: begin(); UnigramServerSync.connect(currentAccount, code, this::complete); break;
            case INVALID: complete(UnigramServerSync.ok("pairing_invalid")); break;
        }
    }

    @Override public void onRequestPermissionsResultFragment(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResultFragment(requestCode, permissions, grantResults);
        if (requestCode == ActionIntroActivity.CAMERA_PERMISSION_REQUEST_CODE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) scan();
            else enterConnectionCode();
        }
    }
    private boolean connected() { return serverInfo.optBoolean("connected") && !serverInfo.optBoolean("access_revoked"); }

    private void enterConnectionCode() {
        input(label("Код подключения", "Connection code"), label(
                "Вставьте код из окна QR другого устройства. Подтвердите подключение там, где сервер уже настроен. На обоих устройствах нужен один Telegram-аккаунт. Здесь также можно принять приглашение другого аккаунта.",
                "Paste the code from the other device's QR dialog. Approve the connection on the enrolled device. Both devices need the same Telegram account. You can also accept another account's invitation here."), this::confirmOrAdd);
    }

    private void joinOffer(String code) {
        if (destroyed || getParentActivity() == null) return;
        stopPairing(); begin();
        pairing = new UnigramSyncPairing(currentAccount, ignored -> {
            if (destroyed || pairingDialog == null) return;
            pairingDialog.setMessage(label("Подтвердите это устройство там, где открыли QR или скопировали код. После подтверждения подключение завершится автоматически. Оставьте Unigram открытым на обоих устройствах.",
                    "Approve this device where you opened the QR or copied the code. The connection will then finish automatically. Keep Unigram open on both devices."));
        }, result -> { stopPairing(); complete(result); });
        pairingDialog = new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(label("Подключение этого устройства", "Connect this device"))
                .setMessage(label("Отправка запроса…", "Sending request…")).setNegativeButton(label("Отмена", "Cancel"), null).create();
        if (showDialog(pairingDialog, dialog -> {
            if (pairingDialog == dialog) { stopPairing(); busy = false; refresh(); }
        }) == null) { stopPairing(); busy = false; refresh(); return; }
        pairing.join(code);
    }

    private void input(String title, Input action) { input(title, "", action); }
    private void input(String title, String description, Input action) {
        LinearLayout layout = new LinearLayout(getParentActivity());
        layout.setOrientation(LinearLayout.VERTICAL);
        if (!description.isEmpty()) {
            TextView text = new TextView(getParentActivity()); text.setText(description); text.setTextSize(14);
            text.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
            layout.addView(text, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }
        layout.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(8), AndroidUtilities.dp(20), 0);
        EditTextBoldCursor field = new EditTextBoldCursor(getParentActivity());
        field.setTextSize(14); field.setHint(title); field.setSaveEnabled(false);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (Build.VERSION.SDK_INT >= 26) field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        layout.addView(field, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 120));
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(title).setView(layout)
                .setPositiveButton(label("Продолжить", "Continue"), (dialog, which) -> { String value = field.getText().toString().trim(); field.setText(""); action.accept(value); })
                .setNegativeButton(label("Отмена", "Cancel"), (dialog, which) -> field.setText("")).create());
    }
}

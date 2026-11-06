package org.unigram.android.settings;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.text.InputType;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.Consumer;

public final class UnigramSyncSetupActivity extends UniversalFragment {
    private static final int HOST = 1, SSH_PORT = 2, USER = 3, PASSWORD = 4, SUDO = 5, TLS = 6,
            PORT = 7, BLOCK = 8, DEV = 9, AUTO_UPDATE = 10, KEY = 11, KEY_PASSWORD = 12, PREPARE = 13, EXISTING = 14, INSTALL = 15, CANCEL = 16, INTERVAL = 17, CONFIGURE = 18, APPROVE = 19, EDIT = 20, DONE = 21, PURGE = 22, FORGET_ACCESS = 23, REMOVE_SERVICE = 24;
    public enum Mode { SETUP, UPDATE, REMOVE, MANAGE }
    private final boolean updateMode, removeMode, manageMode;
    private UnigramSyncSetup.Options options = new UnigramSyncSetup.Options();
    private boolean loadingAccess;
    private UnigramSyncSetup setup;
    private JSONObject preview;
    private boolean busy;
    private String status = "";
    private boolean destroyed;
    private boolean inProgressView, connecting, completed;
    private String currentStage = "validation", confirmationText = "", confirmationButton = "";
    private UnigramSyncSetup.Confirmation confirmation;
    private LinearLayout progressView;
    private TextView progressText;
    private ProgressBar progressBar;
    private static String label(String ru, String en) { return UnigramGeneralSettings.russian() ? ru : en; }
    private static String errorStage(String stage) {
        switch (stage) {
            case "validation": return label("проверка введённых параметров", "input validation");
            case "network_policy": return label("проверка сетевой политики", "network policy check");
            case "proxy_route": return label("выбор SSH-маршрута", "SSH route selection");
            case "ssh_key": return label("чтение приватного SSH-ключа", "private SSH key loading");
            case "ssh_connect": return label("подключение по SSH", "SSH connection");
            case "installer_confirmation": return label("подтверждение установщика", "installer confirmation");
            case "bootstrap_resource": return label("чтение скрипта загрузки", "download script loading");
            case "bootstrap_upload": return label("передача скрипта на VPS", "script upload to the VPS");
            case "download": return label("загрузка пакета на VPS", "package download on the VPS");
            case "preflight": return label("предварительная проверка установщика", "installer preflight");
            case "install": return label("установка службы", "service installation");
            case "update": return label("обновление службы", "service update");
            case "uninstall_preflight": return label("проверка установленной службы", "installed service check");
            case "uninstall": return label("удаление службы с VPS", "service removal from the VPS");
            case "update_settings": return label("настройка автообновления", "automatic update configuration");
            case "owner_authorization": return label("проверка владельца сервера", "server owner authorization");
            case "save_access": return label("сохранение данных управления", "saving management access");
            case "account_recovery": return label("поиск группы вашего аккаунта", "finding your account’s group");
            case "save_recovery": return label("сохранение резервной копии ключей", "saving the key backup");
            case "recover_device": return label("подключение к прежней группе", "joining the existing group");
            case "recovery_connect": return label("проверка защищённого подключения", "checking the secure connection");
            case "connection_code": return label("получение кода подключения", "connection code retrieval");
            case "cleanup": return label("удаление временного пакета", "temporary package removal");
            case "https_connect": return label("защищённое подключение приложения", "secure application connection");
            default: return label("настройка сервера", "server setup");
        }
    }
    private static String errorHint(String reason, String stage) {
        switch (reason) {
            case "recovery_not_configured": return label("На VPS ещё нет резервной копии ключей этого Telegram-аккаунта. Откройте «Подключиться через VPS» на уже подключённом устройстве, чтобы сохранить копию, затем повторите здесь. Новая группа не создана.", "The VPS has no key backup for this Telegram account yet. Open ‘Connect through VPS’ on an enrolled device to save the copy, then retry here. No new group was created.");
            case "recovery_invalid": return label("Не удалось проверить резервную копию ключей. Обновите её через VPS на подключённом устройстве и повторите подключение.", "The key backup could not be verified. Refresh it through VPS on an enrolled device and retry.");
            case "account_recovery": case "save_recovery": case "recover_device": return label("Восстановление через VPS не завершено. Обновите nx-sync-server до версии с поддержкой восстановления аккаунта и проверьте root-доступ.", "VPS recovery did not complete. Update nx-sync-server to a version supporting account recovery and check root access.");
            case "owner_required": return label("Для управления нужен аккаунт владельца или администратора. Подключите текущий аккаунт к серверу через VPS.", "Management requires an owner or administrator account. Connect your current account to the server through VPS.");
            case "secure_store_failed": return label("Не удалось сохранить доступ в защищённом хранилище.", "Could not save access in secure storage.");
            case "operation_pending": return label("Служба не установлена полностью или прежняя операция не завершена. Проверьте status и recover через SSH перед удалением.", "The service is not fully installed or a previous operation is pending. Check status and recover over SSH before removal.");
            case "ssh_auth": return label("Сервер отклонил вход. Проверьте SSH-пользователя, пароль или выбранный ключ.", "The server rejected authentication. Check the SSH username, password or selected key.");
            case "ssh_dns": return label("Не удалось определить адрес VPS или прокси. Проверьте адрес и сеть.", "Could not resolve the VPS or proxy address. Check the address and network.");
            case "ssh_unreachable": return label("Не удалось подключиться к серверу или прокси. Проверьте адрес, SSH-порт, сеть и firewall.", "Could not reach the server or proxy. Check the address, SSH port, network and firewall.");
            case "ssh_timeout": return label("Сервер или прокси не ответил вовремя. Проверьте сеть и SSH-порт.", "The server or proxy did not respond in time. Check the network and SSH port.");
            case "ssh_disconnected": return label("SSH-соединение оборвалось. Проверьте доступность VPS и состояние службы перед повторной попыткой.", "The SSH connection was interrupted. Check VPS availability and service status before retrying.");
            case "ssh_algorithms": return label("Клиент и сервер не согласовали алгоритмы SSH. Проверьте совместимость версий приложения и OpenSSH.", "The client and server could not agree on SSH algorithms. Check application and OpenSSH version compatibility.");
            case "proxy_route": return label("Для SSH поддерживается SOCKS5. Выбранный MTProto-прокси или отсутствующий прокси использовать нельзя.", "SSH supports SOCKS5. The selected MTProto proxy or a missing proxy configuration cannot be used.");
            case "proxy_connection": return label("Не удалось подключиться через SOCKS5. Проверьте адрес, порт и данные входа прокси.", "Could not connect through SOCKS5. Check the proxy address, port and credentials.");
            case "host_key_changed": return label("SSH-ключ VPS не совпал с сохранённым отпечатком. Соединение остановлено; проверьте ключ сервера.", "The VPS SSH key did not match the saved fingerprint. The connection was stopped; verify the server key.");
            case "host_key": return label("Не удалось проверить SSH-ключ VPS. Повторите проверку отпечатка.", "Could not verify the VPS SSH key. Retry fingerprint verification.");
            case "save_host_key": return label("Не удалось сохранить подтверждённый SSH-ключ на устройстве.", "Could not save the verified SSH key on this device.");
            case "confirmation_timeout": return label("Истекло время ожидания подтверждения. Повторите операцию и подтвердите запрос.", "Confirmation timed out. Retry the operation and respond to the confirmation prompt.");
            case "connection_port": return label("Для готового сервера укажите его фактический порт синхронизации; 0 подходит только для новой установки.", "Enter the installed server's actual sync port; 0 is only valid for a new installation.");
            case "network_policy": return label("Сетевая политика приложения запрещает эту операцию.", "The application's network policy blocked this operation.");
            case "policy_changed": return label("Настройки подключения изменились во время операции. Проверьте их и повторите попытку.", "Connection settings changed during the operation. Check them and retry.");
            case "sudo": return label("Не удалось получить права администратора. Проверьте права sudo и отдельный пароль sudo.", "Could not obtain administrator privileges. Check sudo permissions and the separate sudo password.");
            case "server_memory": return label("На VPS недостаточно свободной памяти для службы и существующих программ.", "The VPS has insufficient available memory for the daemon and existing services.");
            case "server_platform": return label("Для автоматической установки нужен Linux с systemd и cgroup v2. VPS не прошла эту проверку.", "Automatic installation requires Linux with systemd and cgroup v2. The VPS did not pass this check.");
            case "release_missing": return label("В GitHub не найден пакет выбранного канала для этой архитектуры. Для stable нужен стабильный релиз; dev выбирается только галочкой.", "GitHub has no package for the selected channel and architecture. Stable requires a stable release; dev must be selected explicitly.");
            case "release_expired": return label("Срок действия опубликованного пакета истёк или указан неверно. Нужен новый пакет выбранного канала.", "The published package's validity period expired or is invalid. A new package for the selected channel is required.");
            case "bundle_invalid": return label("Пакет не прошёл проверку целостности или совместимости. Повторите загрузку актуальной версии выбранного канала.", "The package failed integrity or compatibility checks. Download the current version of the selected channel again.");
            case "download_tls": return label("VPS не смогла проверить HTTPS-сертификат источника загрузки. Проверьте время сервера и доверенные CA-сертификаты.", "The VPS could not verify the download source's HTTPS certificate. Check the server clock and trusted CA certificates.");
            case "download_tools": return label("На VPS не хватает curl или wget, tar, gzip либо sha256sum. Установите необходимые утилиты.", "The VPS is missing curl or wget, tar, gzip or sha256sum. Install the required utilities.");
            case "port_busy": return label("Порт занят или свободный порт не найден. Выберите другой порт либо автоматический выбор.", "The port is occupied or no free port was found. Choose another port or automatic selection.");
            case "firewall": return label("Не удалось определить или настроить firewall VPS. Проверьте активный firewall и его зону через SSH.", "Could not determine or configure the VPS firewall. Check the active firewall and its zone over SSH.");
            case "installation_exists": return label("Пути установки или имя службы nx-syncd заняты либо недоступны. Проверьте прежнюю установку и права; для готового сервера используйте подключение или обновление.", "The installation paths or nx-syncd service name are occupied or inaccessible. Check the previous installation and permissions; use connection or update for an installed server.");
            case "command_timeout": return label("Команда на VPS не завершилась вовремя. Проверьте состояние службы через SSH перед повторной попыткой.", "The VPS command did not finish in time. Check service status over SSH before retrying.");
            case "response_invalid": return label("VPS вернула неожиданный ответ. Проверьте совместимость версии nx-sync-server с приложением.", "The VPS returned an unexpected response. Check nx-sync-server version compatibility with the application.");
            case "output_limit": return label("Размер ответа SSH превысил допустимый лимит.", "The SSH response exceeded its size limit.");
            default:
                switch (stage) {
                    case "validation": return label("Проверьте адрес VPS, SSH-пользователя, порты, пароль и интервал обновлений. Порты SSH и синхронизации должны различаться.", "Check the VPS address, SSH username, ports, password and update interval. SSH and sync ports must differ.");
                    case "ssh_key": return label("Не удалось прочитать приватный ключ. Выберите доступный файл и проверьте пароль ключа.", "Could not load the private key. Select an accessible file and check its passphrase.");
                    case "bootstrap_resource": return label("Не удалось прочитать скрипт загрузки из приложения. Обновите приложение.", "Could not load the application's download script. Update the application.");
                    case "download": return label("VPS не смогла скачать пакет. Проверьте доступ к GitHub, выбранный канал и свободное место на сервере.", "The VPS could not download the package. Check GitHub access, the selected channel and available server disk space.");
                    case "cleanup": return label("Не удалось удалить временный пакет. Служба уже могла быть установлена или обновлена; проверьте её состояние перед повторной установкой.", "Could not remove the temporary package. The service may already be installed or updated; check its status before reinstalling.");
                    case "uninstall": case "uninstall_preflight": return label("Служба уже могла быть остановлена или удалена. Проверьте состояние через SSH; при незавершённой операции используйте recover из доверенного пакета.", "The service may already be stopped or removed. Check status over SSH; use recover from a trusted bundle for a pending operation.");
                    default: return label("Повторите операцию. Если ошибка повторяется, укажите этот этап и код завершения при обращении за помощью.", "Retry the operation. If it fails again, include this stage and exit code when asking for help.");
                }
        }
    }
    private static String setupError(JSONObject failure) {
        String reason = failure == null ? "stage_error" : failure.optString("setup_error", "stage_error");
        if ("cancelled".equals(reason)) return label("Операция отменена.", "Operation cancelled.");
        String stage = failure == null ? "" : failure.optString("setup_stage", "");
        String message = label("Операция не завершена. Этап: ", "Operation did not complete. Stage: ") + errorStage(stage) + ".\n" + errorHint(reason, stage);
        int exitCode = failure == null ? -1 : failure.optInt("setup_exit_code", -1);
        if (exitCode >= 0) message += "\n" + label("Код завершения: ", "Exit code: ") + exitCode;
        return message;
    }
    public UnigramSyncSetupActivity() { this(Mode.SETUP); }
    public UnigramSyncSetupActivity(Mode mode) { updateMode = mode == Mode.UPDATE || mode == Mode.MANAGE; removeMode = mode == Mode.REMOVE; manageMode = mode == Mode.MANAGE; options.host = ""; options.tlsHost = ""; options.user = "root"; }
    @Override public boolean onFragmentCreate() {
        if (!super.onFragmentCreate()) return false;
        loadingAccess = true;
        UnigramServerManagement.loadOptions(currentAccount, loaded -> {
            if (destroyed) { if (loaded != null) UnigramSyncSetup.wipeOptions(loaded); return; }
            loadingAccess = false;
            if (loaded == null) status = label("Не удалось прочитать сохранённые данные управления", "Could not read saved management access");
            else { UnigramSyncSetup.wipeOptions(options); options = loaded; }
            refresh();
        });
        return true;
    }

    @Override protected CharSequence getTitle() { return manageMode ? label("Доступ и автообновления", "Access and automatic updates") : removeMode ? label("Удаление службы с VPS", "Remove service from VPS") : updateMode ? label("Обновление сервера по SSH", "Server updates over SSH") : label("Настройка сервера по SSH", "Server setup over SSH"); }
    private void refresh() { if (!destroyed && listView != null && listView.adapter != null) listView.adapter.update(true); }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (loadingAccess) { items.add(UItem.asShadow(label("Загрузка сохранённого доступа…", "Loading saved access…"))); return; }
        if (inProgressView) {
            items.add(UItem.asCustom(progressView()));
            if (confirmation != null) {
                items.add(UItem.asShadow(confirmationText));
                items.add(UnigramGeneralSettingsCell.Factory.button(APPROVE, confirmationButton));
                items.add(UnigramGeneralSettingsCell.Factory.button(CANCEL, label("Отмена", "Cancel")));
            } else if (preview != null) {
            if (preview.optBoolean("uninstall_operation")) {
                items.add(UItem.asShadow(options.host+":"+options.sshPort+"\n"+preview.optString("version")+"\n"+preview.optString("listen")));
                items.add(UItem.asShadow(preview.optBoolean("purge_data")
                        ? label("Удалить службу, все данные, TLS-ключи и резервные копии? Прежние подключения перестанут действовать.", "Remove the service, all data, TLS keys and backups? Existing connections will stop working.")
                        : label("Удалить службу синхронизации с этой VPS? Данные и TLS-ключи останутся для повторной установки.", "Remove the sync service from this VPS? Data and TLS keys will remain for reinstallation.")));
                items.add(UnigramGeneralSettingsCell.Factory.button(INSTALL, label("Удалить службу", "Remove service")));
            } else if (preview.optBoolean("update_operation")) {
                items.add(UItem.asShadow(preview.optString("current_version")+" → "+preview.optString("version")+"\n"+preview.optString("channel")));
                items.add(UnigramGeneralSettingsCell.Factory.button(INSTALL, label("Обновить сервер", "Update server")));
            } else {
                items.add(UItem.asShadow(label("Пакет скачан на VPS и проверен. Будет установлена отдельная служба.", "Package downloaded and checked on the VPS. A separate service will be installed.")));
                items.add(UItem.asShadow(label("Порт: ", "Port: ")+preview.optInt("sync_port")+"\nFirewall: "+preview.optString("firewall")+"\n"+preview.optString("channel")));
                if (preview.optBoolean("retained_data")) items.add(UItem.asShadow(label("Сохранённые данные и подключения будут восстановлены.", "Retained data and connections will be restored.")));
                items.add(UnigramGeneralSettingsCell.Factory.button(INSTALL, label("Установить и подключить", "Install and connect")));
            }
                items.add(UnigramGeneralSettingsCell.Factory.button(CANCEL, label("Отмена", "Cancel")));
            } else if (busy) {
                items.add(UnigramGeneralSettingsCell.Factory.button(CANCEL, label("Остановить", "Stop")));
            } else {
                items.add(UnigramGeneralSettingsCell.Factory.button(EDIT, label("Изменить параметры", "Edit parameters")));
                items.add(UnigramGeneralSettingsCell.Factory.button(DONE, label("Готово", "Done")));
            }
            return;
        }
        if (!status.isEmpty()) items.add(UItem.asShadow(status));
        items.add(UnigramGeneralSettingsCell.Factory.button(HOST, label("Адрес VPS: ", "VPS address: ")+options.host));
        items.add(UnigramGeneralSettingsCell.Factory.button(SSH_PORT, "SSH port: "+options.sshPort));
        items.add(UnigramGeneralSettingsCell.Factory.button(USER, label("Пользователь: ", "Username: ")+options.user));
        items.add(UnigramGeneralSettingsCell.Factory.button(PASSWORD, options.password != null && options.password.length != 0 ? label("Пароль SSH — сохранён", "SSH password — saved") : label("Пароль SSH", "SSH password")));
        items.add(UnigramGeneralSettingsCell.Factory.button(KEY, options.identityData != null ? label("SSH-ключ — сохранён", "SSH key — saved") : label("Выбрать приватный SSH-ключ", "Select a private SSH key")));
        items.add(UnigramGeneralSettingsCell.Factory.button(KEY_PASSWORD, label("Пароль SSH-ключа", "SSH key passphrase")));
        items.add(UnigramGeneralSettingsCell.Factory.button(SUDO, label("Отдельный пароль sudo, если нужен", "Separate sudo password, if needed")));
        if (!updateMode && !removeMode) {
            items.add(UnigramGeneralSettingsCell.Factory.button(TLS, label("Публичное имя или IP для HTTPS: ", "Public HTTPS hostname or IP: ")+options.tlsHost));
            items.add(UnigramGeneralSettingsCell.Factory.button(PORT, label("Порт синхронизации (0 — автоматически): ", "Sync port (0 = automatic): ")+options.syncPort));
            items.add(UnigramGeneralSettingsCell.Factory.check(BLOCK, label("Запретить порты 80 и 443", "Prohibit ports 80 and 443")).setChecked(options.blockWebPorts));
        }
        if (removeMode) {
            items.add(UnigramGeneralSettingsCell.Factory.check(PURGE, label("Также удалить данные, TLS-ключи и резервные копии", "Also delete data, TLS keys and backups")).setChecked(options.purgeData));
            items.add(UnigramGeneralSettingsCell.Factory.button(PREPARE, label("Проверить перед удалением", "Check before removal")));
            items.add(UItem.asShadow(label("Удаление остановит обмен на всех устройствах и уберёт службу, её автообновление и правило firewall с VPS. По умолчанию данные и TLS-ключи сохраняются для повторной установки. Полное удаление потребует заново подключить устройства. Другие службы VPS сохраняются.",
                    "Removal stops sync on every device and removes its service, automatic updates and firewall rule from the VPS. Data and TLS keys are retained for reinstallation by default. Full deletion requires connecting devices again. Other VPS services are retained.")));
            return;
        }
        items.add(UnigramGeneralSettingsCell.Factory.check(DEV, label("Использовать dev-версию", "Use development version")).setChecked(options.useDev));
        items.add(UnigramGeneralSettingsCell.Factory.check(AUTO_UPDATE, label("Автоматически обновлять сервер", "Automatically update the server")).setChecked(options.autoUpdate));
        items.add(UnigramGeneralSettingsCell.Factory.button(INTERVAL, label("Интервал проверки обновлений, часы: ", "Update check interval, hours: ")+options.updateHours));
        items.add(UnigramGeneralSettingsCell.Factory.button(PREPARE, updateMode ? label("Проверить обновление", "Check for update") : label("Проверить перед установкой", "Check before installing")));
        if (updateMode) items.add(UnigramGeneralSettingsCell.Factory.button(CONFIGURE, label("Сохранить настройки автообновления", "Save automatic update settings")));
        else items.add(UnigramGeneralSettingsCell.Factory.button(EXISTING, label("Подключиться через VPS", "Connect through VPS")));
        if (!updateMode) items.add(UItem.asShadow(label("Подключение через VPS находит группу по вашему Telegram-аккаунту и восстанавливает её ключи. Root-доступ даёт права администратора и доступ к резервной копии ключей. Для старой группы сначала выполните это подключение на уже доверенном устройстве, чтобы сохранить копию.",
                "Connecting through VPS finds your Telegram account’s group and restores its keys. Root access grants administration and access to the key backup. For a legacy group, first connect through VPS on an enrolled device to save its copy.")));
        if (manageMode) items.add(UnigramGeneralSettingsCell.Factory.button(REMOVE_SERVICE, label("Удалить службу с VPS…", "Remove service from VPS…")));
        items.add(UnigramGeneralSettingsCell.Factory.button(FORGET_ACCESS, label("Удалить сохранённые данные управления…", "Remove saved management access…")));
        items.add(UItem.asShadow(label("Данные управления сохраняются в защищённом хранилище этого аккаунта. Обновление сохраняет порт, HTTPS и синхронизацию. Пакет загружается на VPS из выбранного канала GitHub.",
                "Management access is saved in this account's secure storage. Updates preserve the port, HTTPS and sync. The VPS downloads the package from the selected GitHub channel.")));
    }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (busy && item.id != CANCEL && item.id != APPROVE) return;
        switch (item.id) {
            case REMOVE_SERVICE: presentFragment(new UnigramSyncSetupActivity(Mode.REMOVE)); break;
            case FORGET_ACCESS:
                showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(label("Удалить данные управления?", "Remove management access?"))
                        .setMessage(label("Пароли и SSH-ключ на этом устройстве будут удалены. Подключение к синхронизации сохранится.", "Saved passwords and the SSH key on this device will be removed. The sync connection will remain."))
                        .setPositiveButton(label("Удалить", "Remove"), (dialog, which) -> UnigramServerManagement.forget(currentAccount, result -> {
                            if (destroyed) return;
                            if ("administration_forgotten".equals(result.message)) {
                                for (byte[] value : new byte[][]{options.password, options.sudoPassword, options.keyPassword, options.identityData}) if (value != null) Arrays.fill(value, (byte)0);
                                options.password = options.sudoPassword = options.keyPassword = options.identityData = null;
                                options.identity = null; options.host = options.tlsHost = ""; options.user = "root"; options.sshFingerprint = options.sshHostKey = options.sshAlgorithm = "";
                            }
                            status = UnigramServerSyncActivity.message(result.message); refresh();
                        }))
                        .setNegativeButton(label("Отмена", "Cancel"), null).create()); break;
            case HOST: input(label("Адрес VPS", "VPS address"), false, value -> { if (!value.equals(options.host)) options.sshFingerprint = options.sshHostKey = options.sshAlgorithm = ""; options.host = value; if (options.tlsHost.isEmpty()) options.tlsHost = value; }); break;
            case TLS: input(label("Имя или IP для HTTPS", "HTTPS hostname or IP"), false, value -> options.tlsHost = value); break;
            case USER: input(label("SSH-пользователь", "SSH username"), false, value -> options.user = value); break;
            case SSH_PORT: input("SSH port", false, value -> { int port = Integer.parseInt(value); if (port != options.sshPort) options.sshFingerprint = options.sshHostKey = options.sshAlgorithm = ""; options.sshPort = port; }); break;
            case PORT: input(label("Порт синхронизации", "Sync port"), false, value -> options.syncPort = Integer.parseInt(value)); break;
            case DEV: options.useDev = !options.useDev; refresh(); break;
            case AUTO_UPDATE: options.autoUpdate = !options.autoUpdate; refresh(); break;
            case INTERVAL: input(label("Интервал проверки в часах (1–720)", "Check interval in hours (1–720)"), false, value -> {
                int hours = Integer.parseInt(value); if (hours < 1 || hours > 720) throw new IllegalArgumentException(); options.updateHours = hours;
            }); break;
            case PASSWORD: input(label("Пароль SSH", "SSH password"), true, value -> { wipe(options.password); options.password = UnigramSyncWire.utf8(value); }); break;
            case KEY_PASSWORD: input(label("Пароль ключа", "Key passphrase"), true, value -> { wipe(options.keyPassword); options.keyPassword = UnigramSyncWire.utf8(value); }); break;
            case SUDO: input(label("Пароль sudo", "sudo password"), true, value -> { wipe(options.sudoPassword); options.sudoPassword = UnigramSyncWire.utf8(value); }); break;
            case BLOCK: options.blockWebPorts = !options.blockWebPorts; refresh(); break;
            case PURGE: options.purgeData = !options.purgeData; refresh(); break;
            case KEY:
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
                startActivityForResult(intent, 7311); break;
            case PREPARE: prepare(removeMode ? UnigramSyncSetup.Action.UNINSTALL : updateMode ? UnigramSyncSetup.Action.UPDATE : UnigramSyncSetup.Action.INSTALL); break;
            case EXISTING: prepare(UnigramSyncSetup.Action.CONNECT); break;
            case CONFIGURE: prepare(UnigramSyncSetup.Action.CONFIGURE); break;
            case INSTALL:
                if (setup == null || preview == null) return;
                preview = null;
                busy = true; refresh();
                final UnigramSyncSetup pending = setup;
                pending.install((result, code, success) -> { if (!destroyed && setup == pending) complete(result, code, success); }); break;
            case CANCEL:
                cancelSetup(); break;
            case APPROVE:
                UnigramSyncSetup.Confirmation answer = confirmation; confirmation = null;
                if (answer != null) { refresh(); answer.choose(true); } break;
            case EDIT:
                if (setup != null) setup.close(); setup = null;
                inProgressView = false; preview = null; confirmation = null; status = ""; refresh(); break;
            case DONE: finishFragment(); break;
        }
    }
    private void prepare(UnigramSyncSetup.Action action) {
        if (busy) return;
        options.action = action; options.account = currentAccount; if (options.tlsHost.isEmpty()) options.tlsHost = options.host;
        if (setup != null) setup.close(); setup = new UnigramSyncSetup(options);
        busy = true; inProgressView = true; completed = false; preview = null; confirmation = null;
        currentStage = "validation"; status = ""; refresh();
        final UnigramSyncSetup pending = setup;
        pending.onProgress(stage -> { if (!destroyed && setup == pending) { currentStage = stage; updateProgress(); } });
        setup.prepare((fingerprint, confirmation) -> {
            if (destroyed || setup != pending) { confirmation.choose(false); return; }
            this.confirmation = confirmation;
            if ("owner_assignment".equals(fingerprint)) {
                confirmationText = label("В старой установке несколько профилей, поэтому первого владельца определить нельзя. Закрепить управление сервером за текущим аккаунтом на всех его доверенных устройствах?", "This existing installation has several profiles, so its first owner cannot be determined. Assign server management to the current account on all its trusted devices?");
                confirmationButton = label("Назначить владельцем", "Assign as owner"); refresh(); return;
            }
            confirmationText = label("Отпечаток SSH-сервера", "SSH server fingerprint")+"\n"+options.host+":"+options.sshPort+"\n\n"+fingerprint+"\n\n"+label("Сравните отпечаток с данными VPS. Продолжите, только если он совпадает.", "Compare this fingerprint with your VPS information. Continue only if it matches.");
            confirmationButton = label("Отпечаток совпадает", "Fingerprint matches"); refresh();
        }, confirmation -> {
            if (destroyed || setup != pending) { confirmation.choose(false); return; }
            this.confirmation = confirmation;
            confirmationText = label("Установщик скачивается из MrTeeett/nx-sync-server. Для неподписанного пакета невозможно подтвердить автора; запуск с правами администратора небезопасен без доверия к источнику. Если включено автообновление, это согласие распространяется на будущие неподписанные версии выбранного канала.",
                    "The installer downloads from MrTeeett/nx-sync-server. An unsigned package cannot establish its author; administrator execution is unsafe unless you trust the source. Enabling automatic updates also authorizes future unsigned releases from the selected channel.");
            confirmationButton = label("Продолжить", "Continue"); refresh();
        }, (result, code, success) -> { if (!destroyed && setup == pending) complete(result, code, success); });
    }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
    private void complete(JSONObject preview, String code, boolean success) {
        if (destroyed) return;
        confirmation = null;
        busy = false; this.preview = success ? preview : null;
        if (!success) status = setupError(preview);
        else if (preview != null && preview.optBoolean("root_connected")) {
            this.preview = null; completed = true;
            status = label("Аккаунт подключён к прежней группе. Права администратора и восстановление через VPS включены. Выберите поля для синхронизации.",
                    "Account connected to its existing group. Administrator access and VPS recovery are enabled. Select fields to synchronize.");
        } else if (preview != null && preview.optBoolean("maintenance_complete")) {
            this.preview = null;
            if (preview.optBoolean("uninstalled")) {
                String removed = preview.optBoolean("purged")
                        ? label("Служба, данные, TLS-ключи и резервные копии удалены с VPS. Для нового сервера заново подключите устройства.", "The service, data, TLS keys and backups were removed from the VPS. Connect devices again for a new server.")
                        : label("Служба удалена с VPS. Данные и TLS-ключи сохранены: повторная установка восстановит прежние подключения.", "The service was removed from the VPS. Data and TLS keys are retained: reinstallation restores existing connections.");
                completed = true;
                status = removed + (preview.optBoolean("pause_failed")
                        ? label("\nНе удалось сохранить паузу автообмена; отключите его на странице сервера.", "\nCould not save the automatic sync pause; disable it on the server page.")
                        : preview.optBoolean("paused") ? label("\nАвтообмен на этом устройстве приостановлен.", "\nAutomatic sync on this device is paused.") : "");
                refresh(); return;
            }
            completed = true;
            status = preview.optBoolean("settings_only") ? label("Настройки автообновления сохранены", "Automatic update settings saved")
                    : preview.optBoolean("updated") ? label("Сервер обновлён. Настройки автообновления сохранены.", "Server updated. Automatic update settings saved.")
                    : label("Новая версия не требуется. Настройки автообновления сохранены.", "No newer version is needed. Automatic update settings saved.");
        } else if (code != null) {
            this.preview = null; busy = true; connecting = true; currentStage = "https_connect";
            final UnigramSyncSetup pending = setup;
            UnigramServerSync.connect(currentAccount, code, result -> {
                if (destroyed || setup != pending) return;
                busy = false; connecting = false;
                if ("connected".equals(result.message)) {
                    completed = true;
                    status = label("Сервер готов и подключён. Выберите поля для синхронизации на странице сервера.", "Server ready and connected. Select sync fields on the server page.");
                } else if ("already_connected".equals(result.message)) {
                    completed = true;
                    status = label("Служба готова. Это устройство уже подключено; для смены сервера сначала забудьте прежнее подключение.", "Service ready. This device is already connected; forget its previous connection before switching servers.");
                }
                else { status = label("Служба установлена, но HTTPS-подключение не прошло. Проверьте внешний firewall и публичный адрес; данные остаются на устройстве.",
                        "Service installed, but HTTPS connection failed. Check the provider firewall and public address; data stays on this device."); }
                refresh();
            });
        }
        refresh();
    }
    private LinearLayout progressView() {
        if (progressView == null) {
            progressView = new LinearLayout(getParentActivity());
            progressView.setOrientation(LinearLayout.VERTICAL);
            progressView.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(20), AndroidUtilities.dp(24), AndroidUtilities.dp(20));
            progressText = new TextView(getParentActivity());
            progressText.setTextSize(16);
            progressText.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, getResourceProvider()));
            progressText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            progressView.addView(progressText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            progressBar = new ProgressBar(getParentActivity(), null, android.R.attr.progressBarStyleHorizontal);
            progressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText, getResourceProvider())));
            progressView.addView(progressBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 4, 0, 16, 0, 0));
        }
        updateProgress();
        return progressView;
    }
    private void updateProgress() {
        if (progressText == null) return;
        progressText.setText(status.isEmpty()
                ? label("Настройка сервера\nЭтап: ", "Server setup\nStage: ")+errorStage(currentStage)
                : status);
        progressBar.setIndeterminate(busy && confirmation == null);
        progressBar.setProgress(completed ? 100 : preview != null ? 50 : 0);
    }
    private void cancelSetup() {
        if (setup != null) setup.close(); setup = null;
        if (connecting) UnigramServerSync.policyChanged();
        connecting = false; confirmation = null; busy = false; preview = null;
        status = removeMode && "uninstall".equals(currentStage)
                ? label("Соединение остановлено. Удаление уже могло выполниться; проверьте состояние службы через SSH.", "Connection stopped. Removal may already have completed; check service status over SSH.")
                : label("Операция отменена.", "Operation cancelled."); refresh();
    }
    private void input(String title, boolean secret, Consumer<String> action) {
        LinearLayout layout = new LinearLayout(getParentActivity()); layout.setPadding(AndroidUtilities.dp(24), 0, AndroidUtilities.dp(24), 0);
        EditTextBoldCursor field = new EditTextBoldCursor(getParentActivity()); field.setHint(title); field.setSaveEnabled(false);
        field.setInputType(InputType.TYPE_CLASS_TEXT | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        if (Build.VERSION.SDK_INT >= 26) field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        layout.addView(field, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 64));
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(title).setView(layout)
                .setPositiveButton(label("Сохранить", "Save"), (dialog, which) -> {
                    String value = field.getText().toString(); field.setText("");
                    try { if (value.length() > 1024) throw new IllegalArgumentException(); action.accept(secret ? value : value.trim()); }
                    catch (RuntimeException invalid) { status = label("Проверьте введённое значение", "Check the entered value"); }
                    refresh();
                }).setNegativeButton(label("Отмена", "Cancel"), (dialog, which) -> field.setText("")).create());
    }
    @Override public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            if (requestCode == 7311) { wipe(options.identityData); options.identityData = null; options.identity = data.getData(); } refresh();
        }
    }
    private static void wipe(byte[] value) { if (value != null) Arrays.fill(value, (byte)0); }
    @Override public void onFragmentDestroy() {
        destroyed = true; if (setup != null) setup.close(); if (connecting) UnigramServerSync.policyChanged();
        wipe(options.password); wipe(options.sudoPassword); wipe(options.keyPassword); wipe(options.identityData); super.onFragmentDestroy();
    }
}

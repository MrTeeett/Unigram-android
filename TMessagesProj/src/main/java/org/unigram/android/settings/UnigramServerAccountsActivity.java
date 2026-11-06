package org.unigram.android.settings;

import android.view.Gravity;
import android.content.Context;
import android.text.TextUtils;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.graphics.Bitmap;
import android.graphics.Color;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.common.BitMatrix;
import org.telegram.ui.ActionBar.BaseFragment;
import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UniversalRecyclerView;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;

public final class UnigramServerAccountsActivity extends UniversalFragment {
    private static final int REFRESH = 1, MORE = 2, INVITE = 3, REVOKE_ALL = 4;
    private final ArrayList<JSONObject> accounts = new ArrayList<>();
    private boolean busy, destroyed;
    private UnigramServerManagement.Operation operation;
    private String next = "", status = "";
    private static String label(String ru, String en) { return UnigramGeneralSettings.russian() ? ru : en; }
    @Override protected CharSequence getTitle() { return label("Подключённые аккаунты", "Connected accounts"); }
    @Override public void onResume() {
        super.onResume();
        if (operation != null && operation.cancelled) { operation = null; busy = false; }
        refresh(); if (!busy) load(false);
    }
    @Override public void onPause() { if (operation != null) { operation.cancel(); operation = null; busy = false; } super.onPause(); }
    @Override public void onFragmentDestroy() { destroyed = true; if (operation != null) operation.cancel(); super.onFragmentDestroy(); }
    private void refresh() { if (!destroyed && listView != null && listView.adapter != null) listView.adapter.update(true); }
    private static String name(JSONObject account) {
        String name = account.optString("label").trim();
        String id = account.optString("profile_id");
        return name.isEmpty() ? label("Аккаунт ", "Account ") + id.substring(0, Math.min(8, id.length())) : name;
    }
    private static String activity(JSONObject item) {
        long seconds = item.optLong("last_active");
        return seconds > 0 && seconds <= System.currentTimeMillis()/1000+300 ? DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(seconds*1000)) : label("Нет сведений", "Unknown");
    }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(label("Ваш аккаунт", "Your account")));
        for (JSONObject account : accounts) if (account.optBoolean("owner")) items.add(accountItem(account));
        if (!accounts.isEmpty()) items.add(UnigramGeneralSettingsCell.Factory.button(REVOKE_ALL, label("Отключить всех остальных…", "Disconnect all other accounts…")));
        items.add(UItem.asShadow(label("Ваш аккаунт сохранит доступ на всех устройствах", "Your account will retain access on every device")));
        items.add(UItem.asHeader(label("Другие аккаунты", "Other accounts")));
        boolean others = false;
        for (JSONObject account : accounts) if (!account.optBoolean("owner")) { items.add(accountItem(account)); others = true; }
        if (!others && !busy) items.add(UItem.asShadow(label("Других подключённых аккаунтов нет", "No other accounts are connected")));
        if (busy) items.add(UItem.asShadow(label("Загрузка…", "Loading…")));
        if (!status.isEmpty()) items.add(UItem.asShadow(status));
        if (!next.isEmpty()) items.add(UnigramGeneralSettingsCell.Factory.button(MORE, label("Показать ещё", "Show more")));
        items.add(UnigramGeneralSettingsCell.Factory.button(INVITE, label("Пригласить аккаунт", "Invite an account")));
        items.add(UnigramGeneralSettingsCell.Factory.button(REFRESH, label("Обновить список", "Refresh accounts")));
        items.add(UItem.asShadow(label("Отключение затрагивает все устройства аккаунта. Вернуться можно по новому приглашению. Старые ещё не использованные приглашения отменяются.",
                "Disconnecting removes access on every device of that account. Rejoin with a new invitation. Existing unused invitations are cancelled.")));
    }
    private UItem accountItem(JSONObject account) {
        return AccountFactory.of(account, !busy, view -> { if (!busy) confirm(account); });
    }
    private static final class AccountCell extends FrameLayout {
        final AvatarDrawable drawable = new AvatarDrawable();
        final BackupImageView avatar;
        final TextView text, close;
        AccountCell(Context context, Theme.ResourcesProvider provider) {
            super(context); setMinimumHeight(AndroidUtilities.dp(96));
            avatar = new BackupImageView(context); avatar.setRoundRadius(AndroidUtilities.dp(22)); avatar.setImageDrawable(drawable);
            addView(avatar, LayoutHelper.createFrame(44, 44, Gravity.LEFT | Gravity.TOP, 20, 20, 0, 0));
            text = new TextView(context); text.setTextSize(15); text.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, provider));
            addView(text, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT, 80, 16, 52, 12));
            close = new TextView(context); close.setText("×"); close.setTextSize(28); close.setGravity(Gravity.CENTER);
            close.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, provider));
            addView(close, LayoutHelper.createFrame(48, 64, Gravity.RIGHT | Gravity.TOP, 0, 14, 4, 0));
            setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector, provider)));
        }
    }
    public static final class AccountFactory extends UItem.UItemFactory<AccountCell> {
        static { setup(new AccountFactory()); }
        public static UItem of(JSONObject account, boolean enabled, View.OnClickListener onClick) {
            UItem item = UItem.ofFactory(AccountFactory.class);
            JSONArray devices = account.optJSONArray("devices");
            item.text = name(account); item.textValue = account.optString("profile_id");
            item.checked = account.optBoolean("owner"); item.enabled = enabled; item.object = account;
            item.subtext = label("Устройств: ", "Devices: ") + (devices == null ? 0 : devices.length()) + "\n" + label("Последняя активность: ", "Last activity: ") + activity(account);
            item.clickCallback = onClick;
            return item;
        }
        @Override public AccountCell createView(Context context, RecyclerListView listView, int account, int guid, Theme.ResourcesProvider provider) { return new AccountCell(context, provider); }
        @Override public void bindView(View view, UItem item, boolean divider, UniversalAdapter adapter, UniversalRecyclerView listView) {
            AccountCell cell = (AccountCell)view;
            cell.drawable.setInfo(item.textValue.toString().hashCode(), item.text.toString(), null);
            cell.text.setText(item.text + (item.checked ? " · " + label("Владелец", "Owner") : "") + "\n" + item.subtext);
            cell.close.setVisibility(item.checked ? View.GONE : View.VISIBLE);
            cell.close.setEnabled(item.enabled); cell.close.setOnClickListener(item.clickCallback);
            cell.close.setContentDescription(label("Отключить аккаунт ", "Disconnect account ") + item.text);
        }
        @Override public boolean equals(UItem first, UItem second) { return TextUtils.equals(first.textValue, second.textValue); }
        @Override public boolean contentsEquals(UItem first, UItem second) { return first.checked == second.checked && first.enabled == second.enabled && TextUtils.equals(first.text, second.text) && TextUtils.equals(first.subtext, second.subtext); }
    }
    private void details(JSONObject account) {
        StringBuilder text = new StringBuilder();
        JSONArray devices = account.optJSONArray("devices");
        if (devices != null) for (int i = 0; i < devices.length(); ++i) {
            JSONObject device = devices.optJSONObject(i); if (device == null) continue;
            String platform = "android".equals(device.optString("platform")) ? "Android" : "desktop".equals(device.optString("platform")) ? "Desktop" : label("Устройство", "Device");
            if (text.length() != 0) text.append("\n\n");
            text.append(platform).append(" · ").append(device.optString("label")).append("\n").append(device.optString("version")).append("\n").append(activity(device));
        }
        if (text.length() == 0) text.append(label("Нет активных устройств", "No active devices"));
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(name(account)).setMessage(text.toString()).setPositiveButton(label("Закрыть", "Close"), null).create());
    }
    private void load(boolean more) {
        if (busy || destroyed) return;
        busy = true; refresh();
        operation = UnigramServerManagement.accounts(currentAccount, more ? next : "", result -> {
            if (destroyed) return;
            busy = false;
            if ("server_accounts".equals(result.message)) {
                try {
                    JSONObject page = new JSONObject(result.code);
                    if (!more) accounts.clear();
                    JSONArray values = page.getJSONArray("accounts");
                    for (int i = 0; i < values.length(); ++i) {
                        JSONObject account = values.getJSONObject(i); boolean found = false;
                        for (JSONObject prior : accounts) if (prior.optString("profile_id").equals(account.optString("profile_id"))) { found = true; break; }
                        if (!found) accounts.add(account);
                    }
                    next = page.getString("next"); status = "";
                } catch (Exception malformed) { status = UnigramServerSyncActivity.message("unavailable"); }
            } else status = UnigramServerSyncActivity.message(result.message);
            refresh();
        });
    }
    private void confirm(JSONObject account) {
        String target = account == null ? "" : account.optString("profile_id");
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(account == null ? label("Отключить всех остальных?", "Disconnect all other accounts?") : label("Отключить ", "Disconnect ") + name(account) + "?")
                .setMessage(label("Доступ потеряют все устройства этих аккаунтов. Локальные данные сохранятся. Вернуться можно только по новому приглашению.",
                        "Every device of these accounts will lose access. Local data remains. Rejoin only with a new invitation."))
                .setPositiveButton(label("Отключить", "Disconnect"), (dialog, which) -> {
                    busy = true; refresh();
                    operation = UnigramServerManagement.revoke(currentAccount, target, result -> { if (destroyed) return; busy = false; status = UnigramServerSyncActivity.message(result.message); refresh(); if ("account_revoked_done".equals(result.message)) load(false); });
                }).setNegativeButton(label("Отмена", "Cancel"), null).create());
    }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (busy) return;
        if (item.instanceOf(AccountFactory.class)) { details((JSONObject)item.object); return; }
        switch (item.id) {
            case REFRESH: load(false); break;
            case MORE: load(true); break;
            case REVOKE_ALL: confirm(null); break;
            case INVITE:
                busy = true; refresh();
                operation = UnigramServerManagement.invite(currentAccount, result -> {
                    if (destroyed) return; busy = false; status = UnigramServerSyncActivity.message(result.message); refresh();
                    if (result.code != null) showInvitation(this, result.code);
                }); break;
        }
    }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
    static void showInvitation(BaseFragment fragment, String code) {
        if (fragment.getParentActivity() == null) return;
        LinearLayout content = new LinearLayout(fragment.getParentActivity()); content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(12), AndroidUtilities.dp(20), AndroidUtilities.dp(12));
        try {
            BitMatrix matrix = new QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 360, 360);
            Bitmap bitmap = Bitmap.createBitmap(360, 360, Bitmap.Config.ARGB_8888);
            int[] pixels = new int[360 * 360];
            for (int y = 0; y < 360; ++y) for (int x = 0; x < 360; ++x) pixels[y * 360 + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
            bitmap.setPixels(pixels, 0, 360, 0, 0, 360, 360);
            ImageView image = new ImageView(fragment.getParentActivity()); image.setImageBitmap(bitmap);
            image.setContentDescription(label("QR приглашения аккаунта", "Account invitation QR"));
            content.addView(image, LayoutHelper.createLinear(240, 240, Gravity.CENTER_HORIZONTAL));
        } catch (Exception unavailable) { }
        TextView text = new TextView(fragment.getParentActivity()); text.setTextSize(14);
        text.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, fragment.getResourceProvider()));
        text.setText(label("Откройте сервер синхронизации в Unigram под другим аккаунтом и отсканируйте QR или вставьте код. Приглашение одноразовое, действует 5 минут.",
                "Open Unigram sync server with the other account and scan this QR or paste the code. The invitation is single-use and expires in 5 minutes."));
        content.addView(text, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 16, 0, 0));
        fragment.showDialog(new AlertDialog.Builder(fragment.getParentActivity(), fragment.getResourceProvider()).setTitle(label("Пригласить аккаунт", "Invite an account"))
                .setView(content).setPositiveButton(label("Копировать код", "Copy code"), (dialog, which) -> AndroidUtilities.addToClipboard(code)).setNegativeButton(label("Закрыть", "Close"), null).create());
    }
}

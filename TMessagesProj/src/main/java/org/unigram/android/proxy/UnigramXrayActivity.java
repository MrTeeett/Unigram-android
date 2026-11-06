package org.unigram.android.proxy;

import android.net.Uri;
import android.view.View;
import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;

/** Xray settings; proxy selection stays in Telegram's ProxyListActivity. */
public final class UnigramXrayActivity extends UniversalFragment {
    private final ArrayList<String> sources = new ArrayList<>();
    private boolean refreshScheduled;
    private final Runnable refreshTask = () -> { refreshScheduled = false; refresh(); };
    private final Runnable listener = this::scheduleRefresh;
    private boolean scanWhenOpened;
    private String pendingQr;

    public UnigramXrayActivity() {}
    public UnigramXrayActivity(boolean scan) { scanWhenOpened = scan; }

    void acceptQr(String text) { pendingQr = text; }

    private void showPendingQr() {
        if (isPaused() || inTransitionAnimation || ApplicationLoader.mainInterfacePaused || getParentActivity() == null) return;
        if (pendingQr != null && UnigramXrayUi.input(this, 0, null, pendingQr)) pendingQr = null;
    }

    @Override public void onTransitionAnimationEnd(boolean isOpen, boolean backward) {
        super.onTransitionAnimationEnd(isOpen, backward);
        if (!isOpen || isPaused() || getParentActivity() == null) return;
        if (scanWhenOpened) {
            scanWhenOpened = false;
            presentFragment(new UnigramXrayQrActivity(this));
        } else showPendingQr();
    }

    public static String label(String ru, String en) { return UnigramXrayUi.label(ru, en); }
    public static String statusText(String value) { return UnigramXrayUi.statusText(value); }
    @Override public CharSequence getTitle() { return label("Настройки Xray", "Xray settings"); }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        sources.clear();
        items.add(UItem.asHeader(label("Подписки", "Subscriptions")));
        JSONArray list = UnigramXray.sources();
        for (int i = 0; i < list.length(); i++) {
            JSONObject source = list.optJSONObject(i);
            if (source == null) continue;
            sources.add(source.optString("id"));
            JSONArray nodes = source.optJSONArray("nodes");
            int count = nodes == null ? 0 : nodes.length();
            String host = Uri.parse(source.optString("url")).getHost();
            String title = host == null ? label("Импортированные прокси", "Imported proxies") : host;
            items.add(UItem.asButton(100 + sources.size() - 1, title, Integer.toString(count)));
        }
        items.add(UItem.asButton(1, label("Добавить подписку или конфигурацию", "Add subscription or configuration")));
        items.add(UItem.asButton(10, label("Добавить по QR-коду", "Add from QR code")));
        items.add(UItem.asButton(2, label("Обновить подписки", "Update subscriptions")));
        items.add(UItem.asButton(3, label("Проверить прокси", "Test proxies")));
        if (UnigramXray.busy()) items.add(UItem.asButton(4, label("Отменить операцию", "Cancel operation")));
        items.add(UItem.asShadow(statusText(UnigramXray.status())));
        items.add(UItem.asCheck(5, label("Обновлять автоматически", "Update automatically")).setChecked(UnigramXray.autoUpdate()));
        if (UnigramXray.autoUpdate()) items.add(UItem.asButton(6, label("Интервал обновления", "Update interval"), UnigramXray.intervalHours() + label(" ч", " h")));
        items.add(UItem.asShadow(label("Подписки обновляются, пока работает приложение. Локальные правки узлов сохраняются.",
                "Subscriptions update while the app is running. Local node edits are kept.")));
        items.add(UItem.asHeader(label("Xray", "Xray")));
        items.add(UItem.asCheck(7, label("Автовключение", "Auto-start")).setChecked(UnigramXray.automatic()));
        items.add(UItem.asButton(8, label("При отсутствии соединения", "When connection is unavailable"), UnigramXray.autoDelaySeconds() + label(" с", " s")));
        items.add(UItem.asShadow(label("Если Telegram не подключается, выбранный прокси Xray включается после заданной задержки. Ручное отключение или смена прокси не меняют эту настройку.",
                "If Telegram cannot connect, the selected Xray proxy starts after the configured delay. Turning off or changing the proxy does not change this setting.")));
        items.add(UItem.asCheck(9, label("Mini Apps и встроенный браузер", "Mini Apps and in-app browser")).setChecked(UnigramXray.webviews()));
        items.add(UItem.asShadow(label("Использовать активный Xray для всех WebView приложения. После изменения переоткройте Mini App или браузер.",
                "Use the active Xray proxy for all app WebViews. Reopen the Mini App or browser after changing this setting.")));
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == 1) UnigramXrayUi.input(this, 0, null);
        else if (item.id == 2) UnigramXray.refresh(true);
        else if (item.id == 3) UnigramXrayUi.checkNodes(this, null);
        else if (item.id == 4) UnigramXray.cancelUpdate();
        else if (item.id == 5) UnigramXray.setAutoUpdate(!UnigramXray.autoUpdate());
        else if (item.id == 6) UnigramXrayUi.input(this, 1, null);
        else if (item.id == 7) UnigramXray.setAutomatic(!UnigramXray.automatic());
        else if (item.id == 8) UnigramXrayUi.input(this, 2, null);
        else if (item.id == 9) UnigramXray.setWebviews(!UnigramXray.webviews());
        else if (item.id == 10) presentFragment(new UnigramXrayQrActivity(this));
        else if (item.id >= 100 && item.id - 100 < sources.size()) sourceActions(sources.get(item.id - 100));
    }

    private void sourceActions(String id) {
        JSONArray list = UnigramXray.sources();
        for (int i = 0; i < list.length(); i++) {
            JSONObject source = list.optJSONObject(i);
            if (source == null || !id.equals(source.optString("id"))) continue;
            JSONArray nodes = source.optJSONArray("nodes");
            int count = nodes == null ? 0 : nodes.length();
            String host = Uri.parse(source.optString("url")).getHost();
            long checked = source.optLong("checked");
            String info = label("Узлов: ", "Nodes: ") + count + " / " + source.optInt("received", count);
            if (checked != 0) info += "\n" + label("Обновлено: ", "Updated: ")
                    + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(checked));
            final boolean remote = host != null;
            showDialog(new AlertDialog.Builder(getParentActivity())
                    .setTitle(remote ? host : label("Импортированные прокси", "Imported proxies"))
                    .setMessage(info)
                    .setItems(remote ? new CharSequence[]{label("Изменить ссылку", "Edit URL"), label("Удалить подписку", "Delete subscription")}
                            : new CharSequence[]{label("Удалить", "Delete")}, (dialog, which) -> {
                        if (remote && which == 0) UnigramXrayUi.input(this, 4, id);
                        else showDialog(new AlertDialog.Builder(getParentActivity()).setTitle(label("Удалить подписку?", "Delete subscription?"))
                                .setMessage(label("Все её узлы и локальные правки будут удалены с устройства.", "All its nodes and local edits will be removed from this device."))
                                .setPositiveButton(label("Удалить", "Delete"), (d, w) -> UnigramXray.remove(id))
                                .setNegativeButton(label("Отмена", "Cancel"), null).create());
                    }).create());
            return;
        }
    }

    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        if (item.id >= 100 && item.id - 100 < sources.size()) {
            sourceActions(sources.get(item.id - 100));
            return true;
        }
        return false;
    }

    private void refresh() {
        if (listView == null || listView.adapter == null) return;
        saveScrollPosition(); listView.adapter.update(true); applyScrolledPosition();
    }
    private void scheduleRefresh() {
        if (refreshScheduled) return;
        refreshScheduled = true; AndroidUtilities.runOnUIThread(refreshTask);
    }
    private void cancelRefresh() { AndroidUtilities.cancelRunOnUIThread(refreshTask); refreshScheduled = false; }
    @Override public void onResume() { super.onResume(); UnigramXray.addListener(listener); refresh(); showPendingQr(); }
    @Override public void onPause() { UnigramXray.removeListener(listener); cancelRefresh(); super.onPause(); }
    @Override public void onFragmentDestroy() { pendingQr = null; UnigramXray.removeListener(listener); cancelRefresh(); super.onFragmentDestroy(); }
}

package org.unigram.android.settings;

import android.content.SharedPreferences;
import android.view.View;
import org.unigram.shared.contracts.UnigramGhostMode;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

public final class UnigramGhostSettingsActivity extends UnigramSettingsFragment {
    private static final int MASTER = 100, READ_AFTER = 101, READ_EXCEPTION = 102, TYPING_EXCEPTION = 103, REMOVE = 104, SYNC = 105;
    private final String peer;
    private final Map<Integer, String> exceptions = new HashMap<>();
    private SharedPreferences.OnSharedPreferenceChangeListener listener;

    public UnigramGhostSettingsActivity() { this(org.telegram.messenger.UserConfig.selectedAccount, null); }
    public UnigramGhostSettingsActivity(int account, String peer) { this.peer = peer; setCurrentAccount(account); }
    private static String label(String ru, String en) { return UnigramGhostSettings.label(ru, en); }
    @Override protected CharSequence getTitle() {
        return peer == null ? UnigramGhostSettings.title() : label("Исключения режима призрака", "Ghost mode exceptions");
    }
    @Override public boolean onFragmentCreate() {
        if (!super.onFragmentCreate()) return false;
        listener = (preferences, key) -> AndroidUtilities.runOnUIThread(this::refresh);
        UnigramGhostSettings.preferences().registerOnSharedPreferenceChangeListener(listener);
        return true;
    }
    @Override public void onFragmentDestroy() {
        if (listener != null) UnigramGhostSettings.preferences().unregisterOnSharedPreferenceChangeListener(listener);
        listener = null;
        super.onFragmentDestroy();
    }
    private void refresh() { if (listener != null && listView != null && listView.adapter != null) listView.adapter.update(true); }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        UnigramGhostMode.Config config = UnigramGhostSettings.get(currentAccount);
        if (peer != null) {
            items.add(UItem.asHeader(label("Этот чат", "This chat")));
            items.add(UnigramGeneralSettingsCell.Factory.check(READ_EXCEPTION,
                    label("Разрешать отправку прочтения", "Allow read receipts")).setChecked(config.excludes(peer, false)));
            items.add(UnigramGeneralSettingsCell.Factory.check(TYPING_EXCEPTION,
                    label("Разрешать индикаторы ввода", "Allow typing indicators")).setChecked(config.excludes(peer, true)));
            items.add(UnigramGeneralSettingsCell.Factory.button(REMOVE, label("Удалить исключения", "Remove exceptions")));
            items.add(UItem.asShadow(label("Исключения действуют для сообщений и историй этого чата и синхронизируются с устройствами этого аккаунта.",
                    "Exceptions apply to this chat's messages and stories and sync with this account's devices.")));
            return;
        }
        items.add(UItem.asHeader(UnigramGhostSettings.title()));
        items.add(UnigramGeneralSettingsCell.Factory.check(MASTER, label("Включить режим призрака", "Enable ghost mode")).setChecked(config.active()));
        String[] titles = {
                label("Не отправлять прочтение сообщений", "Hide message read receipts"),
                label("Не отправлять просмотры историй", "Hide story views"),
                label("Не отправлять онлайн-статус", "Hide online status"),
                label("Не отправлять индикаторы ввода", "Hide typing indicators"),
                label("Автоматический офлайн после отправки", "Automatically go offline after sending")};
        for (int i = 0; i < titles.length; i++) {
            int flag = 1 << i;
            boolean locked = (config.locked & flag) != 0;
            items.add(UnigramGeneralSettingsCell.Factory.of(flag, titles[i], locked
                    ? label("Закреплено: общий переключатель не меняет эту опцию", "Pinned: the main switch preserves this option") : null,
                    null, config.hides(flag), true, true));
        }
        items.add(UItem.asShadow(label("Удерживайте опцию, чтобы закрепить или открепить её. Хотя бы одна опция должна оставаться доступной общему переключателю.",
                "Long press an option to pin or unpin it. At least one option must remain controlled by the main switch.")));
        items.add(UItem.asHeader(label("После отправки", "After sending")));
        items.add(UnigramGeneralSettingsCell.Factory.check(READ_AFTER,
                label("Отмечать чат прочитанным после отправки", "Mark the chat read after sending")).setChecked(config.readAfterSend));
        items.add(UItem.asShadow(label("При отправке сообщения прочтение этого чата будет передано собеседнику, даже если скрыто обычное прочтение.",
                "Sending a message shares this chat's read receipt even when normal read receipts are hidden.")));
        items.add(UItem.asHeader(label("Исключения для чатов", "Chat exceptions")));
        exceptions.clear();
        int id = 200;
        for (String key : config.exceptions.keySet()) {
            if (isSearchIndexing()) break;
            exceptions.put(id, key);
            items.add(UnigramGeneralSettingsCell.Factory.button(id++, UnigramGhostRequests.peerTitle(currentAccount, key)));
        }
        items.add(UItem.asShadow(label("Чтобы добавить исключение, откройте меню сообщения в нужном чате → «Режим призрака». Опции и исключения текущего аккаунта применяются на других устройствах автоматически при включённой синхронизации.",
                "To add an exception, open a message menu in the chat → Ghost mode. This account's options and exceptions apply automatically on other devices when sync is enabled.")));
        items.add(UnigramGeneralSettingsCell.Factory.button(SYNC, label("Настроить синхронизацию", "Set up synchronization")));
    }
    private void save(UnigramGhostMode.Config config) {
        if (!UnigramGhostSettings.set(currentAccount, config) && getParentActivity() != null) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error,
                    label("Не удалось сохранить режим призрака", "Could not save ghost mode")).show();
        }
        refresh();
    }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        try { click(item); }
        catch (IllegalArgumentException limit) {
            if (getParentActivity() != null) BulletinFactory.of(this).createSimpleBulletin(R.raw.error,
                    label("Лимит исключений: " + UnigramGhostMode.MAX_EXCEPTIONS + " чатов", "Exception limit: " + UnigramGhostMode.MAX_EXCEPTIONS + " chats")).show();
        }
    }
    private void click(UItem item) {
        UnigramGhostMode.Config config = UnigramGhostSettings.get(currentAccount);
        if (exceptions.containsKey(item.id)) { presentFragment(new UnigramGhostSettingsActivity(currentAccount, exceptions.get(item.id))); return; }
        if (item.id == SYNC) UnigramCloudSettingsDialog.show(this);
        else if (item.id == MASTER) save(config.toggle(!config.active()));
        else if (item.id == READ_AFTER) save(config.readAfterSend(!config.readAfterSend));
        else if (peer != null && item.id == REMOVE) save(config.removeException(peer));
        else if (peer != null && (item.id == READ_EXCEPTION || item.id == TYPING_EXCEPTION)) {
            boolean typing = item.id == TYPING_EXCEPTION;
            save(config.exception(peer, typing, !config.excludes(peer, typing)));
        } else if (item.id > 0 && item.id <= UnigramGhostMode.AUTO_OFFLINE && (config.locked & item.id) == 0) {
            save(config.option(item.id, !config.hides(item.id)));
        }
    }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        if (peer != null || item.id <= 0 || item.id > UnigramGhostMode.AUTO_OFFLINE) return false;
        try { save(UnigramGhostSettings.get(currentAccount).lock(item.id)); }
        catch (IllegalArgumentException allPinned) {
            if (getParentActivity() != null) BulletinFactory.of(this).createSimpleBulletin(R.raw.error,
                    label("Оставьте хотя бы одну незакреплённую опцию", "Leave at least one option unpinned")).show();
        }
        return true;
    }
}

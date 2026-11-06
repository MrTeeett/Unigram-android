package org.unigram.android.settings;

import android.content.SharedPreferences;
import android.view.View;
import org.unigram.shared.contracts.UnigramLocalPremium;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import java.util.ArrayList;

public final class UnigramPremiumSettingsActivity extends UnigramChatSettingsActivity {
    private static final int MASTER = 100, RESET = 104, PROVIDER = 105, QUICK_REPLIES = 108, FOLDERS = 109, EDIT_FOLDERS = 110;
    private SharedPreferences.OnSharedPreferenceChangeListener listener;

    private static String label(String ru, String en) { return UnigramGhostSettings.label(ru, en); }
    @Override protected CharSequence getTitle() { return UnigramPremiumSettings.title(); }
    @Override protected boolean includesGroup(String id) { return "premium".equals(id) || "transcribe".equals(id); }
    @Override protected int firstRowId() { return 1000; }
    @Override public boolean onFragmentCreate() {
        if (!super.onFragmentCreate()) return false;
        listener = (preferences, key) -> AndroidUtilities.runOnUIThread(this::refresh);
        UnigramPremiumSettings.preferences().registerOnSharedPreferenceChangeListener(listener);
        UnigramChatSettings.addChangeListener(listener);
        return true;
    }
    @Override public void onFragmentDestroy() {
        if (listener != null) {
            UnigramPremiumSettings.preferences().unregisterOnSharedPreferenceChangeListener(listener);
            UnigramChatSettings.removeChangeListener(listener);
        }
        listener = null;
        super.onFragmentDestroy();
    }
    private void refresh() { if (listener != null && listView != null && listView.adapter != null) listView.adapter.update(true); }
    @Override public void onResume() { super.onResume(); refresh(); }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        UnigramLocalPremium.Config config = UnigramPremiumSettings.get(currentAccount);
        items.add(UItem.asHeader(label("Локальный Premium", "Local Premium")));
        items.add(UnigramGeneralSettingsCell.Factory.check(MASTER, label("Включить локальный Premium", "Enable local Premium")).setChecked(config.enabled));
        items.add(UItem.asShadow(label("Оформление видно на ваших устройствах Unigram. Выбирайте статус и цвета в обычных настройках профиля Telegram, иконку — в настройках оформления Telegram.",
                "Appearance is visible on your Unigram devices. Choose status and colors in Telegram's normal profile settings, and the icon in Telegram's appearance settings.")));
        option(items, config, UnigramLocalPremium.BADGE, label("Значок Premium", "Premium badge"));
        option(items, config, UnigramLocalPremium.STATUS, label("Эмодзи-статус", "Emoji status"));
        option(items, config, UnigramLocalPremium.COLORS, label("Цвета и фоновые эмодзи", "Colors and background emojis"));
        option(items, config, UnigramLocalPremium.ANIMATED_AVATARS, label("Анимированные аватары", "Animated avatars"));
        option(items, config, UnigramLocalPremium.HIDE_SPONSORED, label("Скрывать спонсорские вставки", "Hide sponsored inserts"));
        items.add(UItem.asHeader(label("Папки и список чатов", "Folders and chat list")));
        items.add(UnigramGeneralSettingsCell.Factory.check(FOLDERS, label("Локальные папки, закрепления и теги", "Local folders, pins and tags"))
                .setChecked(UnigramChatFolders.enabled(currentAccount)));
        if (UnigramChatFolders.enabled(currentAccount)) items.add(UnigramGeneralSettingsCell.Factory.button(EDIT_FOLDERS,
                label("Настроить папки и теги", "Edit folders and tags")));
        items.add(UItem.asShadow(label("Настраиваются через обычные экраны Telegram. Изменения остаются в Unigram даже с официальным Premium. При первом включении создаётся локальная копия текущих папок и закреплений.",
                "Use Telegram's normal screens. Changes stay in Unigram even with official Premium. The first activation creates a local copy of your current folders and pins.")));
        items.add(UItem.asHeader(label("Редакторы сообщений", "Message editors")));
        option(items, config, UnigramLocalPremium.EDITOR, label("Расширенный редактор (бета)", "Expanded editor (beta)"));
        option(items, config, UnigramLocalPremium.AUTO_CONVERT, label("Автопреобразование без Premium", "Auto-convert without Premium"));
        option(items, config, UnigramLocalPremium.AI_EDITOR, label("AI Editor: переводчик Unigram", "AI Editor: Unigram translator"));
        items.add(UnigramGeneralSettingsCell.Factory.button(PROVIDER, label("Настройки переводчика AI Editor", "AI Editor translation settings")));
        items.add(UItem.asShadow(label("Редактор доступен без подписки. Разбор Markdown и преобразование таблиц находятся в бета-тестировании. Блоки, требующие серверного Premium, можно преобразовать в обычный текст.",
                "The editor works without a subscription. Markdown parsing and table conversion are in beta. Blocks that require server Premium can be converted to ordinary text.")));
        items.add(UItem.asShadow(label("Автопреобразование отправляет обычный текст при нажатии «Отправить», без предложения подписки. Работает без официального Premium; вложения не удаляются автоматически.",
                "Automatic conversion sends ordinary text when you tap Send, without a subscription prompt. It applies without official Premium; attachments are not removed automatically.")));
        items.add(UItem.asShadow(label("Перевод использует выбранный провайдер Unigram. Стили, исправление текста, добавление эмодзи и локальная нейросеть — планируются.",
                "Translation uses your selected Unigram provider. Styles, proofreading, emojify and an on-device model are planned.")));
        super.fillItems(items, adapter);
        items.add(UnigramGeneralSettingsCell.Factory.button(QUICK_REPLIES, UnigramQuickRepliesActivity.title()));
        items.add(UnigramGeneralSettingsCell.Factory.button(RESET, label("Сбросить локальное оформление", "Reset local appearance")));
    }
    private static void option(ArrayList<UItem> items, UnigramLocalPremium.Config config, int flag, String title) {
        items.add(UnigramGeneralSettingsCell.Factory.check(200 + flag, title).setChecked((config.flags & flag) != 0));
    }
    private void save(UnigramLocalPremium.Config config) {
        if (!UnigramPremiumSettings.set(currentAccount, config)) error(label("Не удалось сохранить настройки", "Could not save settings"));
        refresh();
    }
    private void error(String text) {
        if (getParentActivity() != null) BulletinFactory.of(this).createSimpleBulletin(R.raw.error, text).show();
    }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        UnigramLocalPremium.Config config = UnigramPremiumSettings.get(currentAccount);
        if (item.id >= firstRowId()) { super.onClick(item, view, position, x, y); return; }
        if (item.id == MASTER) save(config.enabled(!config.enabled));
        else if (item.id == FOLDERS) {
            if (!UnigramChatFolders.setEnabled(currentAccount, !UnigramChatFolders.enabled(currentAccount))) error(label("Не удалось включить локальные папки. Дождитесь загрузки чатов и папок.",
                    "Could not change local folders. Wait for your chats and folders to load."));
            refresh();
        }
        else if (item.id == EDIT_FOLDERS) presentFragment(new org.telegram.ui.FiltersSetupActivity(currentAccount));
        else if (item.id == PROVIDER) presentFragment(new UnigramTranslationSettingsActivity());
        else if (item.id == QUICK_REPLIES) presentFragment(new UnigramQuickRepliesActivity(currentAccount));
        else if (item.id == RESET) {
            UnigramLocalPremium.Config reset = UnigramLocalPremium.Config.defaults();
            reset = reset.option(UnigramLocalPremium.EDITOR, config.has(UnigramLocalPremium.EDITOR)).option(UnigramLocalPremium.AI_EDITOR, config.has(UnigramLocalPremium.AI_EDITOR))
                    .option(UnigramLocalPremium.AUTO_CONVERT, config.has(UnigramLocalPremium.AUTO_CONVERT));
            save(reset);
        } else {
            int flag = item.id - 200;
            if (flag > 0 && flag <= UnigramLocalPremium.ALL && (flag & (flag - 1)) == 0) save(config.option(flag, (config.flags & flag) == 0));
        }
    }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
}

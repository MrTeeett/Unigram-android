package org.unigram.android.settings;

import android.content.Context;
import android.view.View;
import android.widget.EditText;

import org.telegram.messenger.R;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MediaDataController;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import org.telegram.ui.StickersActivity;
import org.telegram.ui.SettingsActivity.SettingCell;
import org.telegram.ui.Components.IconBackgroundColors;

import java.util.ArrayList;

/**
 * Fork-owned settings root for feature pages and settings search.
 */
public final class UnigramSettingsActivity extends UniversalFragment {
    private static final int TRANSLATION_SETTINGS = 100;
    private static final int GENERAL_SETTINGS = 101;
    private static final int STICKER_SETTINGS = 102;
    private static final int CHAT_SETTINGS = 103;
    private static final int SECURITY_SETTINGS = 104;
    private static final int TRANSFER_SETTINGS = 105;
    private static final int CLOUD_MENU = 106;
    private static final int GHOST_SETTINGS = 107;
    private static final int PREMIUM_SETTINGS = 108;
    private static final int XRAY_SETTINGS = 109;
    private static final int SEARCH_MENU = 110;
    private static final int UPDATES = 111;
    private boolean searching;
    private String searchQuery = "";
    private ArrayList<UnigramSettingsSearch.Entry> searchEntries = new ArrayList<>();

    public static void addMainEntry(
            ArrayList<UItem> items,
            BaseFragment parent) {
        Context context = parent.getContext();
        if (context == null) {
            return;
        }

        SettingCell cell = new SettingCell(
                context,
                parent.getResourceProvider());
        cell.set(IconBackgroundColors.PURPLE.top, IconBackgroundColors.PURPLE.bottom,
                R.drawable.unigram_settings, settingsTitle(), null, null);
        cell.setBackground(Theme.getSelectorDrawable(
                true,
                parent.getResourceProvider()));
        cell.setOnClickListener(view -> parent.presentFragment(
                new UnigramSettingsActivity()));
        items.add(UItem.asCustom(cell));
        items.add(UItem.asShadow(null));
    }

    private static String settingsTitle() {
        return LocaleController.getString(R.string.UnigramSettings);
    }

    @Override
    protected CharSequence getTitle() {
        return settingsTitle();
    }

    @Override
    public View createView(Context context) {
        View view = super.createView(context);
        actionBar.createMenu().addItem(SEARCH_MENU, R.drawable.outline_header_search)
                .setIsSearchField(true)
                .setActionBarMenuItemSearchListener(new ActionBarMenuItem.ActionBarMenuItemSearchListener() {
                    @Override public void onSearchExpand() {
                        searching = true;
                        searchEntries = UnigramSettingsSearch.index(currentAccount);
                        listView.adapter.update(false);
                    }
                    @Override public void onSearchCollapse() {
                        searching = false;
                        searchQuery = "";
                        searchEntries.clear();
                        listView.adapter.update(false);
                    }
                    @Override public void onTextChanged(EditText editText) {
                        searchQuery = editText.getText().toString();
                        listView.adapter.update(false);
                    }
                }).setSearchFieldHint(LocaleController.getString(R.string.Search));
        actionBar.createMenu().addItem(CLOUD_MENU, R.drawable.unigram_cloud_sync, getResourceProvider())
                .setContentDescription(UnigramGeneralSettings.russian() ? "Облачные настройки" : "Cloud settings");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override public void onItemClick(int id) {
                if (id == -1) finishFragment();
                else if (id == CLOUD_MENU) UnigramCloudSettingsDialog.show(UnigramSettingsActivity.this);
            }
        });
        return view;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (searching) {
            if (searchQuery.trim().isEmpty()) {
                items.add(UItem.asShadow(UnigramGeneralSettings.russian() ? "Введите название настройки Unigram" : "Search Unigram settings by name"));
                return;
            }
            int id = 10000;
            for (UnigramSettingsSearch.Entry entry : searchEntries) {
                if (!UnigramSettingsSearch.matches(entry, searchQuery)) continue;
                UItem item = UnigramGeneralSettingsCell.Factory.of(id++, entry.title, entry.path, null, false, false, true);
                item.object = entry;
                items.add(item);
            }
            if (items.isEmpty()) items.add(UItem.asShadow(LocaleController.getString(R.string.NoResult)));
            return;
        }
        items.add(UItem.asHeader(LocaleController.getString(R.string.UnigramFeatures)));
        items.add(SettingCell.Factory.of(GENERAL_SETTINGS, IconBackgroundColors.BLUE.top, IconBackgroundColors.BLUE.bottom,
                R.drawable.msg_settings, UnigramGeneralSettings.title()));
        items.add(SettingCell.Factory.of(TRANSLATION_SETTINGS, IconBackgroundColors.CYAN.top, IconBackgroundColors.CYAN.bottom,
                R.drawable.msg_translate, LocaleController.getString(R.string.TranslatorSettings)));
        items.add(SettingCell.Factory.of(CHAT_SETTINGS, IconBackgroundColors.ORANGE.top, IconBackgroundColors.ORANGE.bottom,
                R.drawable.msg_discussion, UnigramChatSettings.title()));
        items.add(SettingCell.Factory.of(GHOST_SETTINGS, IconBackgroundColors.PURPLE.top, IconBackgroundColors.PURPLE.bottom,
                R.drawable.unigram_ghost, UnigramGhostSettings.title()));
        items.add(SettingCell.Factory.of(PREMIUM_SETTINGS, IconBackgroundColors.BLUE_DEEP.top, IconBackgroundColors.BLUE_DEEP.bottom,
                R.drawable.msg_settings_premium, UnigramPremiumSettings.title()));
        items.add(SettingCell.Factory.of(SECURITY_SETTINGS, IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom,
                R.drawable.msg_secret, org.unigram.android.security.UnigramEncryptionMode.label("Безопасность", "Security")));
        items.add(SettingCell.Factory.of(XRAY_SETTINGS, IconBackgroundColors.GRAY.top, IconBackgroundColors.GRAY.bottom,
                R.drawable.msg_settings, org.unigram.android.proxy.UnigramXrayActivity.label("Прокси", "Proxies")));
        items.add(SettingCell.Factory.of(TRANSFER_SETTINGS, IconBackgroundColors.BLUE_ALT.top, IconBackgroundColors.BLUE_ALT.bottom,
                R.drawable.unigram_cloud_sync, org.unigram.android.security.UnigramEncryptionMode.label("Облачные настройки", "Cloud settings")));
        items.add(SettingCell.Factory.of(UPDATES, IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom,
                R.drawable.msg_download_solar, UnigramUpdatesActivity.title()));
        if (UnigramGeneralSettings.bool("ShowStickersRowToplevel")) {
            items.add(SettingCell.Factory.of(STICKER_SETTINGS, IconBackgroundColors.ORANGE_DEEP.top, IconBackgroundColors.ORANGE_DEEP.bottom,
                    R.drawable.msg2_sticker, LocaleController.getString(R.string.StickersName)));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.object instanceof UnigramSettingsSearch.Entry) {
            org.telegram.messenger.AndroidUtilities.hideKeyboard(view);
            ((UnigramSettingsSearch.Entry) item.object).open(this);
        } else if (item.id == GENERAL_SETTINGS) {
            presentFragment(new UnigramGeneralSettingsActivity());
        } else if (item.id == TRANSLATION_SETTINGS) {
            presentFragment(new UnigramTranslationSettingsActivity());
        } else if (item.id == CHAT_SETTINGS) {
            presentFragment(new UnigramChatSettingsActivity());
        } else if (item.id == PREMIUM_SETTINGS) {
            presentFragment(new UnigramPremiumSettingsActivity());
        } else if (item.id == GHOST_SETTINGS) {
            presentFragment(new UnigramGhostSettingsActivity(currentAccount, null));
        } else if (item.id == SECURITY_SETTINGS) {
            presentFragment(new org.unigram.android.security.UnigramSecuritySettingsActivity());
        } else if (item.id == XRAY_SETTINGS) {
            presentFragment(new org.telegram.ui.ProxyListActivity());
        } else if (item.id == TRANSFER_SETTINGS) {
            UnigramCloudSettingsDialog.show(this);
        } else if (item.id == UPDATES) {
            presentFragment(new UnigramUpdatesActivity());
        } else if (item.id == STICKER_SETTINGS) {
            presentFragment(new StickersActivity(MediaDataController.TYPE_IMAGE, null));
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (searching) searchEntries = UnigramSettingsSearch.index(currentAccount);
        if (listView != null && listView.adapter != null) listView.adapter.update(true);
    }

    @Override
    protected boolean onLongClick(
            UItem item,
            View view,
            int position,
            float x,
            float y) {
        return false;
    }
}

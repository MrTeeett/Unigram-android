package org.unigram.android.settings;

import org.json.JSONObject;
import org.unigram.android.security.UnigramSecuritySettingsActivity;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;
import java.util.Locale;

final class UnigramSettingsSearch {
    interface PageFactory { BaseFragment create(); }

    static final class Entry {
        final String title, path, words;
        final PageFactory factory;
        final boolean setting;
        String fallback;

        Entry(String title, String path, String description, PageFactory factory, boolean setting) {
            this.title = title;
            this.path = path;
            this.words = normalize(title + " " + path + " " + description);
            this.factory = factory;
            this.setting = setting;
        }

        void open(BaseFragment parent) {
            BaseFragment page = factory.create();
            page.setCurrentAccount(parent.getCurrentAccount());
            if (setting && page instanceof UnigramSettingsFragment) ((UnigramSettingsFragment) page).focusSetting(title, fallback);
            parent.presentFragment(page);
        }
    }

    static ArrayList<Entry> index(int account) {
        ArrayList<Entry> entries = new ArrayList<>();
        addPage(entries, account, UnigramGeneralSettingsActivity::new);
        addPage(entries, account, UnigramChatSettingsActivity::new);
        addPage(entries, account, UnigramTranslationSettingsActivity::new);
        addPage(entries, account, UnigramGhostSettingsActivity::new);
        addPage(entries, account, UnigramPremiumSettingsActivity::new);
        addPage(entries, account, UnigramSecuritySettingsActivity::new);
        addPage(entries, account, UnigramSettingsTransferActivity::new);
        addPage(entries, account, UnigramServerSyncActivity::new);
        addPage(entries, account, UnigramUpdatesActivity::new);
        entries.add(new Entry(UnigramGeneralSettings.russian() ? "Прокси" : "Proxies", "Unigram",
                "proxy прокси VLESS Reality Xray VPN", org.telegram.ui.ProxyListActivity::new, false));
        entries.add(new Entry(LocaleController.getString(R.string.StickersName), "Unigram", "stickers стикеры",
                () -> new org.telegram.ui.StickersActivity(org.telegram.messenger.MediaDataController.TYPE_IMAGE, null), false));
        return entries;
    }

    private static void addPage(ArrayList<Entry> entries, int account, PageFactory factory) {
        UnigramSettingsFragment page = (UnigramSettingsFragment) factory.create();
        page.setCurrentAccount(account);
        String title = page.searchTitle().toString();
        entries.add(new Entry(title, "Unigram", "", factory, false));
        String group = "";
        for (UItem item : page.searchItems()) {
            if (item.viewType == UniversalAdapter.VIEW_TYPE_HEADER) {
                group = item.text == null ? "" : item.text.toString();
            } else if (item.instanceOf(UnigramGeneralSettingsCell.Factory.class) && item.text != null) {
                String path = group.isEmpty() || group.equals(title) ? title : title + " › " + group;
                String description = item.subtext == null ? "" : item.subtext.toString();
                String fallback = null;
                if (item.object2 instanceof JSONObject) {
                    JSONObject row = (JSONObject) item.object2;
                    JSONObject labels = row.optJSONObject("title");
                    description += " " + row.optString("key") + " " + labels.optString("ru") + " " + labels.optString("en");
                    String parent = row.optString("parent");
                    if (!parent.isEmpty()) {
                        JSONObject metadata = page instanceof UnigramGeneralSettingsActivity
                                ? UnigramGeneralSettings.metadata(parent) : UnigramChatSettings.metadata(parent);
                        fallback = UnigramGeneralSettings.localized(metadata.optJSONObject("title"));
                    }
                }
                Entry entry = new Entry(item.text.toString(), path, description, factory, true);
                entry.fallback = fallback;
                entries.add(entry);
            }
        }
    }

    static boolean matches(Entry entry, String query) {
        for (String word : normalize(query).split("\\s+")) {
            if (!entry.words.contains(word)) return false;
        }
        return true;
    }

    private static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT).replace('ё', 'е').trim();
    }

    private UnigramSettingsSearch() {}
}

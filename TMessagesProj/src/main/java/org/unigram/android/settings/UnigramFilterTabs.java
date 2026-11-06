package org.unigram.android.settings;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.Components.FilterTabsView;

public final class UnigramFilterTabs {
    private UnigramFilterTabs() {
    }

    public static int additionalWidth(int count, FilterTabsView.Tab defaultTab, int tabsWidth, int availableWidth) {
        if (count == 0) return 0;
        int measuredWidth = tabsWidth;
        if (defaultTab != null && !UnigramGeneralSettings.bool("HideAllTab")) {
            defaultTab.setTitle(LocaleController.getString(R.string.FilterAllChats), null, false);
            measuredWidth -= defaultTab.getWidth(false);
            defaultTab.setTitle(LocaleController.getString(tabsWidth > availableWidth
                    ? R.string.FilterAllChatsShort : R.string.FilterAllChats), null, false);
            measuredWidth += defaultTab.getWidth(false);
        }
        return measuredWidth < availableWidth ? (availableWidth - measuredWidth) / count : 0;
    }
}

package org.unigram.android.settings;

import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalFragment;

import java.util.ArrayList;

/** Shares search metadata and result navigation with the existing settings pages. */
public abstract class UnigramSettingsFragment extends UniversalFragment {
    private boolean searchIndexing;
    private String searchTarget;
    private String searchFallback;

    protected final boolean isSearchIndexing() { return searchIndexing; }
    final CharSequence searchTitle() { return getTitle(); }

    final ArrayList<UItem> searchItems() {
        ArrayList<UItem> items = new ArrayList<>();
        searchIndexing = true;
        try {
            fillItems(items, null);
        } finally {
            searchIndexing = false;
        }
        return items;
    }

    final void focusSetting(String title, String fallback) {
        searchTarget = title;
        searchFallback = fallback;
    }

    @Override
    public void onTransitionAnimationEnd(boolean isOpen, boolean backward) {
        super.onTransitionAnimationEnd(isOpen, backward);
        if (!isOpen || searchTarget == null || listView == null) return;
        int position = findSetting(searchTarget);
        if (position < 0 && searchFallback != null) position = findSetting(searchFallback);
        if (position < 0) return;
        int target = position;
        listView.layoutManager.scrollToPositionWithOffset(target, AndroidUtilities.dp(8));
        listView.highlightRow(() -> target, 1500);
        searchTarget = searchFallback = null;
    }

    private int findSetting(String title) {
        for (int i = 0; i < listView.adapter.getItemCount(); i++) {
            UItem item = listView.adapter.getItem(i);
            if (TextUtils.equals(item.text, title)) return i;
        }
        return -1;
    }
}

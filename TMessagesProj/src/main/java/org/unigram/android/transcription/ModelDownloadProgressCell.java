package org.unigram.android.transcription;

import android.content.Context;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalRecyclerView;

final class ModelDownloadProgressCell extends LinearLayout {
    private final TextView details;
    private final ProgressBar progress;

    private ModelDownloadProgressCell(Context context, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        setOrientation(VERTICAL);
        int side = AndroidUtilities.dp(21);
        setPadding(side, AndroidUtilities.dp(4), side, AndroidUtilities.dp(16));

        progress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        int color = Theme.getColor(Theme.key_windowBackgroundWhiteValueText, resourcesProvider);
        progress.setProgressTintList(ColorStateList.valueOf(color));
        progress.setIndeterminateTintList(ColorStateList.valueOf(color));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(
                Theme.getColor(Theme.key_windowBackgroundGray, resourcesProvider)));
        progress.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(progress, new LayoutParams(LayoutParams.MATCH_PARENT, AndroidUtilities.dp(8)));

        details = new TextView(context);
        details.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        details.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2, resourcesProvider));
        details.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        LayoutParams params = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = AndroidUtilities.dp(8);
        addView(details, params);
    }

    public static final class Factory extends UItem.UItemFactory<ModelDownloadProgressCell> {
        static {
            setup(new Factory());
        }

        @Override
        public ModelDownloadProgressCell createView(Context context, RecyclerListView listView,
                                                    int currentAccount, int classGuid,
                                                    Theme.ResourcesProvider resourcesProvider) {
            return new ModelDownloadProgressCell(context, resourcesProvider);
        }

        @Override
        public void bindView(View view, UItem item, boolean divider, UniversalAdapter adapter,
                             UniversalRecyclerView listView) {
            ModelDownloadProgressCell cell = (ModelDownloadProgressCell) view;
            cell.details.setText(item.text);
            cell.progress.setIndeterminate(item.checked);
            cell.progress.setProgress(item.intValue);
        }

        @Override
        public boolean isClickable() {
            return false;
        }

        @Override
        public boolean equals(UItem a, UItem b) {
            return a.id == b.id;
        }

        @Override
        public boolean contentsEquals(UItem a, UItem b) {
            return a.intValue == b.intValue && a.checked == b.checked && TextUtils.equals(a.text, b.text);
        }

        static UItem of(int id, String details, float fraction, boolean verifying) {
            UItem item = UItem.ofFactory(Factory.class);
            item.id = id;
            item.text = details;
            item.intValue = Math.round(Math.max(0, Math.min(1, fraction)) * 1000);
            item.checked = verifying;
            return item;
        }
    }
}

package org.unigram.android.settings;

import android.content.Context;
import android.content.DialogInterface;
import android.widget.LinearLayout;

import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

public final class UnigramSettingsChoiceDialog {
    public static final class Builder extends AlertDialog.Builder {
        private final Context context;
        private final Theme.ResourcesProvider resourcesProvider;
        private final AlertDialog dialog;

        public Builder(Context context, Theme.ResourcesProvider resourcesProvider) {
            super(context, resourcesProvider);
            this.context = context;
            this.resourcesProvider = resourcesProvider;
            this.dialog = super.create();
        }

        @Override
        public AlertDialog.Builder setItems(CharSequence[] items, DialogInterface.OnClickListener listener) {
            LinearLayout content = new LinearLayout(context);
            content.setOrientation(LinearLayout.VERTICAL);
            for (int i = 0; i < items.length; i++) {
                final int index = i;
                UnigramGeneralSettingsCell cell = new UnigramGeneralSettingsCell(context, resourcesProvider);
                cell.setData(items[i], null, null, false, false, false, true);
                cell.setBackground(Theme.getSelectorDrawable(false, resourcesProvider));
                cell.setOnClickListener(view -> {
                    final AlertDialog selectedDialog = dialog;
                    selectedDialog.dismiss();
                    if (listener != null) listener.onClick(selectedDialog, index);
                });
                content.addView(cell, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            }
            return setView(content);
        }

    }
}

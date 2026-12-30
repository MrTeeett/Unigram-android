package org.unigram.android.settings;

import android.view.View;

import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.unigram.android.updates.UnigramUpdater;

import java.util.ArrayList;

public final class UnigramUpdatesActivity extends UnigramSettingsFragment {
    private static final int CHECK = 1, DEV = 2, AUTO = 3;

    private static String label(String ru, String en) {
        return UnigramGeneralSettings.russian() ? ru : en;
    }

    static String title() {
        return label("Обновления Unigram", "Unigram updates");
    }

    @Override protected CharSequence getTitle() {
        return title();
    }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(label("Установленная версия", "Installed version")));
        items.add(UnigramGeneralSettingsCell.Factory.button(CHECK, label("Обновить", "Update"), UnigramUpdater.version()));
        items.add(UnigramGeneralSettingsCell.Factory.check(AUTO,
                label("Проверять автоматически", "Check automatically")).setChecked(UnigramUpdater.automatic()));
        items.add(UItem.asShadow(label("Проверка при открытии приложения, не чаще раза в 6 часов. Скачивание только с вашего согласия.",
                "Check when the app opens, at most once every 6 hours. Downloads require your approval.")));
        items.add(UItem.asHeader(label("Канал обновлений", "Update channel")));
        items.add(UnigramGeneralSettingsCell.Factory.check(DEV,
                label("Тестовые сборки (dev)", "Development builds (dev)")).setChecked(UnigramUpdater.dev()));
        items.add(UItem.asShadow(label("По умолчанию устанавливаются стабильные релизы. В dev изменения появляются раньше, но возможны ошибки. Возврат на стабильный канал не понижает версию.",
                "Stable releases are the default. Dev builds have newer changes and may contain bugs. Switching back never downgrades the app.")));
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == CHECK) {
            UnigramUpdater.check(getParentActivity(), true, null);
        } else if (item.id == DEV || item.id == AUTO) {
            if (item.id == DEV) UnigramUpdater.setDev(!UnigramUpdater.dev());
            else UnigramUpdater.setAutomatic(!UnigramUpdater.automatic());
            listView.adapter.update(true);
        }
    }

    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}

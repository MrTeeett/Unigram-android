package org.unigram.android.settings;

import org.unigram.shared.contracts.UnigramSettingsSync;

import java.util.Map;
import java.util.TreeMap;

final class UnigramSettingsTransferSelection {
    private UnigramSettingsTransferSelection() { }

    static UnigramSettingsSync.Selection withFields(UnigramSettingsSync.Selection selection,
            java.util.Collection<String> ids, UnigramSettingsSync.Platform platform, boolean enabled) {
        for (String id : ids) selection = withField(selection, UnigramSettingsSync.find(id), platform, enabled);
        return selection;
    }

    static UnigramSettingsSync.Direction effectiveDirection(UnigramSettingsSync.Field field,
            UnigramSettingsSync.Platform platform, UnigramSettingsSync.Selection selection) {
        UnigramSettingsSync.Direction category = selection.categories.getOrDefault(field.category, UnigramSettingsSync.Direction.INHERIT);
        UnigramSettingsSync.Direction direction = selection.fields.getOrDefault(field.id, UnigramSettingsSync.Direction.INHERIT);
        boolean send = UnigramSettingsSync.evaluate(field.id, platform, UnigramSettingsSync.Operation.EXPORT,
                true, false, false, category, direction) == UnigramSettingsSync.Decision.ALLOW;
        boolean receive = UnigramSettingsSync.evaluate(field.id, platform, UnigramSettingsSync.Operation.IMPORT,
                true, false, false, category, direction) == UnigramSettingsSync.Decision.ALLOW;
        return send ? receive ? UnigramSettingsSync.Direction.BOTH : UnigramSettingsSync.Direction.SEND
                : receive ? UnigramSettingsSync.Direction.RECEIVE : UnigramSettingsSync.Direction.OFF;
    }

    static boolean selected(UnigramSettingsSync.Field field, UnigramSettingsSync.Platform platform,
            UnigramSettingsSync.Selection selection) {
        return effectiveDirection(field, platform, selection) != UnigramSettingsSync.Direction.OFF;
    }

    static UnigramSettingsSync.Selection withField(UnigramSettingsSync.Selection selection,
            UnigramSettingsSync.Field field, UnigramSettingsSync.Platform platform, boolean enabled) {
        if (field == null || UnigramSettingsSync.evaluate(field.id, platform, UnigramSettingsSync.Operation.EXPORT,
                true, false, false, UnigramSettingsSync.Direction.BOTH, UnigramSettingsSync.Direction.BOTH) != UnigramSettingsSync.Decision.ALLOW) {
            throw new IllegalArgumentException("Field is not transferable");
        }
        Map<String, UnigramSettingsSync.Direction> categories = new TreeMap<>(selection.categories);
        Map<String, UnigramSettingsSync.Direction> fields = new TreeMap<>(selection.fields);
        for (UnigramSettingsSync.Field peer : UnigramSettingsSync.fields()) {
            if (peer.category.equals(field.category) && UnigramSettingsSync.evaluate(peer.id, platform,
                    UnigramSettingsSync.Operation.EXPORT, true, false, false, UnigramSettingsSync.Direction.BOTH,
                    UnigramSettingsSync.Direction.BOTH) == UnigramSettingsSync.Decision.ALLOW) {
                fields.put(peer.id, effectiveDirection(peer, platform, selection));
            }
        }
        categories.put(field.category, UnigramSettingsSync.Direction.BOTH);
        fields.put(field.id, enabled ? UnigramSettingsSync.Direction.BOTH : UnigramSettingsSync.Direction.OFF);
        return new UnigramSettingsSync.Selection(selection.enabled, selection.allowPlaintext, categories, fields);
    }
}

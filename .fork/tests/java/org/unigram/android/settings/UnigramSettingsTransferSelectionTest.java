package org.unigram.android.settings;

import org.unigram.shared.contracts.UnigramSettingsSync;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

public final class UnigramSettingsTransferSelectionTest {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        int cases = 0;
        for (UnigramSettingsSync.Platform platform : UnigramSettingsSync.Platform.values()) {
            for (boolean replies : new boolean[]{true, false}) {
                java.util.ArrayList<String> ids = new java.util.ArrayList<>();
                for (UnigramSettingsSync.Field field : UnigramSettingsSync.fields()) if (field.source.equals("premium")
                        && (replies ? field.key.startsWith("Reply") : field.key.startsWith("Folder") || field.key.equals("ArchivePins"))) ids.add(field.id);
                require(ids.size() == (replies ? 32 : 36), "Wrong grouped field set");
                for (UnigramSettingsSync.Direction direction : UnigramSettingsSync.Direction.values()) {
                    if (direction == UnigramSettingsSync.Direction.INVALID) continue;
                    Map<String, UnigramSettingsSync.Direction> categories = new TreeMap<>(), fields = new TreeMap<>();
                    categories.put("premium", direction);
                    fields.put("premium.State", UnigramSettingsSync.Direction.RECEIVE);
                    fields.put(ids.get(0), UnigramSettingsSync.Direction.SEND);
                    UnigramSettingsSync.Selection before = new UnigramSettingsSync.Selection(false, false, categories, fields);
                    for (boolean enabled : new boolean[]{false, true}) {
                        UnigramSettingsSync.Selection after = UnigramSettingsTransferSelection.withFields(before, ids, platform, enabled);
                        for (UnigramSettingsSync.Field field : UnigramSettingsSync.fields()) require(
                                UnigramSettingsTransferSelection.effectiveDirection(field, platform, after)
                                == (ids.contains(field.id) ? enabled ? UnigramSettingsSync.Direction.BOTH : UnigramSettingsSync.Direction.OFF
                                : UnigramSettingsTransferSelection.effectiveDirection(field, platform, before)), "Group changed unrelated field: " + field.id);
                    }
                    java.util.ArrayList<String> invalid = new java.util.ArrayList<>(ids); invalid.add("missing.State");
                    try { UnigramSettingsTransferSelection.withFields(before, invalid, platform, true); throw new AssertionError("Accepted unknown field"); }
                    catch (IllegalArgumentException expected) { }
                    require(before.categories.equals(categories) && before.fields.equals(fields), "Group mutated input on failure");
                }
            }
            for (UnigramSettingsSync.Field target : UnigramSettingsSync.fields()) {
                if (UnigramSettingsSync.evaluate(target.id, platform, UnigramSettingsSync.Operation.EXPORT,
                        true, false, false, UnigramSettingsSync.Direction.BOTH, UnigramSettingsSync.Direction.BOTH)
                        != UnigramSettingsSync.Decision.ALLOW) continue;
                for (int category = 0; category < 5; category++) {
                    for (int field = 0; field < 5; field++) {
                        Map<String, UnigramSettingsSync.Direction> categories = new TreeMap<>();
                        Map<String, UnigramSettingsSync.Direction> fields = new TreeMap<>();
                        categories.put(target.category, UnigramSettingsSync.Direction.values()[category]);
                        fields.put(target.id, UnigramSettingsSync.Direction.values()[field]);
                        UnigramSettingsSync.Selection before = new UnigramSettingsSync.Selection(false, true, categories, fields);
                        for (boolean enabled : new boolean[]{false, true}) {
                            UnigramSettingsSync.Selection after = UnigramSettingsTransferSelection.withField(before, target, platform, enabled);
                            require(after.enabled == before.enabled && after.allowPlaintext == before.allowPlaintext,
                                    "Transport flags changed");
                            require(UnigramSettingsTransferSelection.effectiveDirection(target, platform, after)
                                    == (enabled ? UnigramSettingsSync.Direction.BOTH : UnigramSettingsSync.Direction.OFF), target.id);
                            for (UnigramSettingsSync.Field peer : UnigramSettingsSync.fields()) {
                                if (peer.id.equals(target.id)) continue;
                                require(UnigramSettingsTransferSelection.effectiveDirection(peer, platform, before)
                                        == UnigramSettingsTransferSelection.effectiveDirection(peer, platform, after),
                                        "Changed another field: " + target.id + " -> " + peer.id);
                            }
                            require(before.categories.equals(categories) && before.fields.equals(fields), "Modified input selection");
                            cases++;
                        }
                    }
                }
            }
            UnigramSettingsSync.Selection defaults = new UnigramSettingsSync.Selection(false, false,
                    Collections.emptyMap(), Collections.emptyMap());
            for (UnigramSettingsSync.Field field : UnigramSettingsSync.fields()) {
                if (field.secret) require(!UnigramSettingsTransferSelection.selected(field, platform, defaults), "Secret enabled by default");
                if (UnigramSettingsSync.evaluate(field.id, platform, UnigramSettingsSync.Operation.EXPORT,
                        true, false, false, UnigramSettingsSync.Direction.BOTH, UnigramSettingsSync.Direction.BOTH)
                        == UnigramSettingsSync.Decision.ALLOW) continue;
                boolean rejected = false;
                try { UnigramSettingsTransferSelection.withField(defaults, field, platform, true); }
                catch (IllegalArgumentException expected) { rejected = true; }
                require(rejected, "Selected a local or unsupported field: " + field.id);
            }
        }
        System.out.println("PASS: " + cases + " field toggles preserve every other field, legacy directions and secret defaults.");
    }
}

package org.unigram.android.settings;

import java.lang.reflect.Field;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.ui.Components.UItem;

public final class UnigramServerAccountsTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static ArrayList<UItem> render(UnigramServerAccountsActivity screen) {
        ArrayList<UItem> items = new ArrayList<>();
        screen.fillItems(items, null);
        ArrayList<UItem> accounts = new ArrayList<>();
        for (UItem item : items) {
            if (item.viewType >= UItem.factoryViewTypeStartsWith) accounts.add(item);
        }
        return accounts;
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        UnigramServerAccountsActivity screen = new UnigramServerAccountsActivity();
        check(render(screen).isEmpty(), "Empty page must render before the response");
        Field field = UnigramServerAccountsActivity.class.getDeclaredField("accounts");
        field.setAccessible(true);
        ArrayList<JSONObject> accounts = (ArrayList<JSONObject>)field.get(screen);
        boolean ownerFirst = "owner".equals(args[0]);
        JSONObject first = new JSONObject().put("owner", ownerFirst)
                .put("profile_id", "profile-first").put("label", "First account")
                .put("devices", new JSONArray().put(new JSONObject()).put(new JSONObject()));
        accounts.add(first);
        UItem row = render(screen).get(0);
        check(row.checked == ownerFirst && row.enabled, "Role and enabled state");
        check("First account".contentEquals(row.text), "Account name");
        check(row.subtext.toString().startsWith("Devices: 2\n"), "Device count");
        check(row.object == first && row.clickCallback != null, "Account and disconnect callback");
        check(UItem.findFactory(row.viewType) != null, "Cold row factory must be registered");

        accounts.add(new JSONObject().put("owner", !ownerFirst).put("profile_id", "other-profile"));
        ArrayList<UItem> both = render(screen);
        check(both.size() == 2 && both.get(0).checked && !both.get(1).checked, "Owner then other accounts");
        check(both.get(0).viewType == both.get(1).viewType, "One shared cell factory");
        UItem repeated = render(screen).get(ownerFirst ? 0 : 1);
        UItem.UItemFactory<?> factory = UItem.findFactory(row.viewType);
        check(row.equals(repeated) && factory.contentsEquals(row, repeated), "Repeated response stays stable");
        first.put("label", "Renamed account");
        UItem renamed = render(screen).get(ownerFirst ? 0 : 1);
        check(row.equals(renamed) && !factory.contentsEquals(row, renamed), "Rename updates an existing row");
        Field busy = UnigramServerAccountsActivity.class.getDeclaredField("busy");
        busy.setAccessible(true);
        busy.setBoolean(screen, true);
        for (UItem item : render(screen)) check(!item.enabled, "Requests disable account actions");
        busy.setBoolean(screen, false);
        UnigramGeneralSettings.ru = true;
        check(render(screen).get(0).subtext.toString().startsWith("Устройств: "), "Russian labels");
        System.out.println("PASS: cold account list, " + args[0] + " first; refresh, roles, device metadata and busy state");
    }
}

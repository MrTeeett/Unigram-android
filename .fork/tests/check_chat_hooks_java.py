#!/usr/bin/env python3
"""Exercise production chat helpers with deterministic view/graphics doubles.

This is a host JVM regression test, not an Android UI or rendering acceptance test.
Compilation requires a verified process-tree cgroup limit.
"""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
group = next(line[3:] for line in Path("/proc/self/cgroup").read_text().splitlines()
             if line.startswith("0::"))
cgroup = Path("/sys/fs/cgroup") / group.lstrip("/")
limit = (cgroup / "memory.max").read_text().strip()
if not limit.isdigit() or not 0 < int(limit) <= 4 * 1024 ** 3 or (cgroup / "memory.swap.max").read_text().strip() != "0":
    raise SystemExit("Refusing compilation without memory.max <= 4 GiB and swap 0")
jdk = Path(os.environ["JAVA_HOME"]) / "bin"

STUBS = {
    "android/graphics/Color.java": "public class Color { public static int rgb(int r,int g,int b) { return 0xff000000 | r<<16 | g<<8 | b; } }",
    "org/telegram/tgnet/TLRPC.java": """public class TLRPC {
        public static class User { public long id; public boolean self,bot,support; public UserStatus status; }
        public static class UserStatus { public int expires; }
    }""",
    "org/telegram/tgnet/ConnectionsManager.java": """public class ConnectionsManager {
        public static int now=1800000000;
        public static ConnectionsManager getInstance(int account) { return new ConnectionsManager(); }
        public int getCurrentTime() { return now; }
    }""",
    "org/telegram/messenger/MessagesController.java": """public class MessagesController {
        private static final MessagesController[] accounts={new MessagesController(),new MessagesController()};
        public final java.util.Map<Long,Integer> onlinePrivacy=new java.util.HashMap<>();
        public final java.util.Map<Long,org.telegram.tgnet.TLRPC.User> users=new java.util.HashMap<>();
        public static MessagesController getInstance(int account) { return accounts[account]; }
        public org.telegram.tgnet.TLRPC.User getUser(long id) { return users.get(id); }
        public static boolean isSupportUser(org.telegram.tgnet.TLRPC.User user) { return user.support; }
    }""",
    "org/telegram/ui/ActionBar/Theme.java": """public class Theme {
        public interface ResourcesProvider {}
        public static final int key_chats_onlineCircle=0xff12ab34;
        public static int getColor(int key,ResourcesProvider theme) { return key; }
    }""",
    "android/content/Context.java": "public class Context {}",
    "android/content/res/Resources.java": """public class Resources {
        public android.graphics.drawable.Drawable getDrawable(int id) {
            return new android.graphics.drawable.Drawable(id);
        }
    }""",
    "android/graphics/Canvas.java": """public class Canvas {
        public int draws; public float x, y; public int alpha, icon;
        public void save() {} public void restore() {}
        public void translate(float x, float y) { this.x=x; this.y=y; }
    }""",
    "android/graphics/drawable/Drawable.java": """public class Drawable {
        public final int id; private int alpha=255;
        public Drawable(int id) { this.id=id; }
        public Drawable mutate() { return this; }
        public void setBounds(int l,int t,int r,int b) {}
        public void setTint(int color) {}
        public int getAlpha() { return alpha; }
        public void setAlpha(int value) { alpha=value; }
        public void draw(android.graphics.Canvas c) { c.draws++; c.alpha=alpha; c.icon=id; }
    }""",
    "android/text/TextUtils.java": """public class TextUtils {
        public static boolean equals(CharSequence a, CharSequence b) { return java.util.Objects.equals(a,b); }
    }""",
    "android/view/View.java": """public class View {
        public int calls, flags, feedback;
        public boolean attached, shown=true; public int invalidations; public Runnable pending;
        public OnAttachStateChangeListener listener;
        public interface OnAttachStateChangeListener {
            void onViewAttachedToWindow(View v); void onViewDetachedFromWindow(View v);
        }
        public void addOnAttachStateChangeListener(OnAttachStateChangeListener listener) { this.listener=listener; }
        public boolean isAttachedToWindow() { return attached; }
        public boolean isShown() { return shown; }
        public void invalidate() { invalidations++; }
        public boolean postDelayed(Runnable task,long delay) { pending=task; return true; }
        public boolean removeCallbacks(Runnable task) { if(pending==task) pending=null; return true; }
        public View(android.content.Context context) {}
        public boolean performHapticFeedback(int value) { return performHapticFeedback(value,0); }
        public boolean performHapticFeedback(int value,int flags) {
            calls++; this.flags=flags; feedback=value; return true;
        }
        public int getMeasuredWidth() { return 100; }
        public int getMeasuredHeight() { return 60; }
        public android.content.res.Resources getResources() { return new android.content.res.Resources(); }
    }""",
    "android/view/ViewGroup.java": "public class ViewGroup extends View { public ViewGroup(android.content.Context c) { super(c); } }",
    "android/widget/FrameLayout.java": "public class FrameLayout extends android.view.ViewGroup { public FrameLayout(android.content.Context c) { super(c); } }",
    "androidx/recyclerview/widget/RecyclerView.java": "public class RecyclerView extends android.view.ViewGroup { public RecyclerView(android.content.Context c) { super(c); } }",
    "org/telegram/ui/ActionBar/INavigationLayout.java": "public interface INavigationLayout {}",
    "org/telegram/ui/Components/SizeNotifierFrameLayout.java": "public class SizeNotifierFrameLayout extends android.widget.FrameLayout { public SizeNotifierFrameLayout(android.content.Context c, org.telegram.ui.ActionBar.INavigationLayout p) { super(c); } }",
    "org/telegram/messenger/R.java": "public class R { public static class string { public static final int FilterAllChats=1, FilterAllChatsShort=2; } }",
    "org/telegram/messenger/LocaleController.java": "public class LocaleController { public static String getString(int key) { return key==1 ? \"All chats\" : \"All\"; } }",
    "org/telegram/ui/Components/FilterTabsView.java": """public class FilterTabsView {
        public static class Tab {
            public String title="All chats";
            public void setTitle(String s, Object entities, boolean animate) { title=s; }
            public int getWidth(boolean store) { return title.equals("All") ? 40 : 80; }
        }
    }""",
    "android/content/SharedPreferences.java": """public interface SharedPreferences {
        interface OnSharedPreferenceChangeListener { void onSharedPreferenceChanged(SharedPreferences preferences, String key); }
    }""",
    "org/unigram/android/settings/UnigramChatSettings.java": """public class UnigramChatSettings {
        public static boolean disabled,presence;
        public static final java.util.Set<android.content.SharedPreferences.OnSharedPreferenceChangeListener> listeners=new java.util.HashSet<>();
        public static boolean bool(String key) { return key.equals("ShowOnlineStatus") ? presence : disabled; }
        public static boolean boolForDisplay(String key) { return bool(key); }
        public static void addChangeListener(android.content.SharedPreferences.OnSharedPreferenceChangeListener listener) { listeners.add(listener); }
        public static void removeChangeListener(android.content.SharedPreferences.OnSharedPreferenceChangeListener listener) { listeners.remove(listener); }
        public static void setPresence(boolean value) {
            presence=value;
            for (var listener : new java.util.ArrayList<>(listeners)) listener.onSharedPreferenceChanged(null,"ShowOnlineStatus");
        }
    }""",
    "org/unigram/android/settings/UnigramGeneralSettings.java": "public class UnigramGeneralSettings { public static int mode=2; public static boolean hidden; public static int integer(String key) { return mode; } public static boolean bool(String key) { return hidden; } }",
    "org/unigram/android/settings/FolderIconHelper.java": "public class FolderIconHelper { public static int getIconWidth() { return 28; } public static int getTabIcon(String emoji) { return emoji==null ? 0 : emoji.hashCode(); } }",
}

TEST = r"""package org.unigram.android.settings;
import android.content.Context;
import android.graphics.Canvas;
import android.view.View;
import org.telegram.ui.Components.FilterTabsView.Tab;

public class UnigramChatHooksTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        checkPresence();
        Context context = new Context();
        View[] views = { new UnigramHaptic.CellLayout(context) {}, new UnigramHaptic.FrameLayout(context),
            new UnigramHaptic.ChatLayout(context, null), new UnigramHaptic.RecyclerView(context) };
        for (View view : views) {
            UnigramChatSettings.disabled = true;
            check(!view.performHapticFeedback(3), "single-argument vibration must be blocked");
            check(!view.performHapticFeedback(7, 3), "ignore flags must not bypass preference");
            check(view.calls == 0, "disabled preference reached native feedback");
            UnigramChatSettings.disabled = false;
            check(view.performHapticFeedback(7, 3), "re-enable must restore native feedback");
            check(view.calls == 1 && view.feedback == 7 && view.flags == 3, "native arguments changed");
            UnigramChatSettings.disabled = true;
            check(!view.performHapticFeedback(3), "preference must not be cached by a view");
        }

        Tab tab = new Tab();
        check(UnigramFilterTabs.additionalWidth(0, null, 0, 100) == 0, "empty list");
        check(UnigramFilterTabs.additionalWidth(2, tab, 200, 180) == 10, "short default label must free space");
        check(tab.title.equals("All"), "overflow label");
        check(UnigramFilterTabs.additionalWidth(2, null, 240, 180) == 0, "overflow cannot create negative spacing");
        UnigramGeneralSettings.hidden = true;
        tab.title = "unchanged";
        check(UnigramFilterTabs.additionalWidth(2, tab, 120, 200) == 40, "hidden default must not change layout width");
        check(tab.title.equals("unchanged"), "hidden default was relabeled");

        UnigramFolderIcon icon = new UnigramFolderIcon(new View(context));
        Canvas canvas = new Canvas();
        UnigramGeneralSettings.mode = 0;
        icon.draw(canvas, "A", false, 40, 1, 1);
        check(canvas.draws == 0, "text-only mode rendered an icon");
        UnigramGeneralSettings.mode = 2;
        icon.draw(canvas, "A", false, 40, 1, 1);
        check(canvas.x == 30 && canvas.y == 16 && canvas.alpha == 255, "icon geometry");
        check(icon.animateChange("B", 60, 1), "icon or position change must animate");
        icon.draw(canvas, "B", false, 60, 1, .5f);
        check(canvas.x == 25 && canvas.alpha == 127, "animation interpolation");
        icon.resetAnimation();
        int draws = canvas.draws;
        icon.draw(canvas, "B", false, 60, 1, .5f);
        check(canvas.draws == draws + 1 && canvas.x == 20 && canvas.alpha == 255,
            "cancel must discard both transition drawables and reset position");
        UnigramFolderIcon another = new UnigramFolderIcon(new View(context));
        another.draw(canvas, "A", false, 40, 1, 1);
        check(canvas.x == 30 && canvas.icon == "A".hashCode(), "icon state leaked between tabs");
        System.out.println("Chat helper regressions passed (host JVM, not Android UI).");
    }

    private static void checkPresence() {
        int now=org.telegram.tgnet.ConnectionsManager.now;
        int green=org.telegram.ui.ActionBar.Theme.key_chats_onlineCircle;
        int[] elapsed={0,899,900,1799,1800,3599,3600};
        int[] expected={0xffeaea1e,0xffeaea1e,0xffea841e,0xffea841e,0xffea1e1e,0xffea1e1e,0};
        for (int i=0;i<elapsed.length;i++) {
            check(UnigramPresence.colorForStatus(now-elapsed[i],now,false,green,true)==expected[i], "presence boundary "+elapsed[i]);
            check(UnigramPresence.colorForStatus(now-elapsed[i],now,false,green,false)==0, "disabled recent marker");
        }
        for (boolean enabled : new boolean[]{false,true}) {
            check(UnigramPresence.colorForStatus(now+1,now,false,green,enabled)==green, "native online remains green");
            for (int hidden : new int[]{0,-1,-2,-3,-4}) {
                check(UnigramPresence.colorForStatus(hidden,now,false,green,enabled)==0, "hidden timestamp must not imply recency");
                check(UnigramPresence.colorForStatus(hidden,now,true,green,enabled)==green, "local activity remains online");
            }
        }
        UnigramChatSettings.presence=true;
        org.telegram.tgnet.TLRPC.User user=new org.telegram.tgnet.TLRPC.User();
        user.id=42;
        check(UnigramPresence.dialogColor(user,0,null)==0, "missing status");
        user.status=new org.telegram.tgnet.TLRPC.UserStatus();
        user.status.expires=now-1;
        check(UnigramPresence.dialogColor(user,0,null)==expected[0], "recent user");
        user.self=true;
        check(UnigramPresence.dialogColor(user,0,null)==0, "self excluded"); user.self=false;
        user.bot=true;
        check(UnigramPresence.dialogColor(user,0,null)==0, "bot excluded"); user.bot=false;
        user.support=true;
        check(UnigramPresence.dialogColor(user,0,null)==0, "support excluded"); user.support=false;
        org.telegram.tgnet.TLRPC.User fresh=new org.telegram.tgnet.TLRPC.User();
        fresh.id=user.id; fresh.status=new org.telegram.tgnet.TLRPC.UserStatus();
        fresh.status.expires=now-1800;
        org.telegram.messenger.MessagesController.getInstance(1).users.put(user.id,fresh);
        check(UnigramPresence.dialogColor(user,1,null)==expected[4], "use current cell account and refreshed user");
        check(UnigramPresence.dialogColor(user,0,null)==expected[0], "account states must not leak");
        UnigramChatSettings.presence=false;
        check(UnigramPresence.dialogColor(user,0,null)==0, "setting applies without view recreation");
        check(UnigramPresence.avatarColor(fresh,1,null)==0, "disabled avatar marker");
        View view=new View(new Context());
        UnigramPresence.installUpdates(view);
        check(view.pending==null, "detached view must not schedule work");
        view.attached=true; view.listener.onViewAttachedToWindow(view);
        check(view.pending==null && view.invalidations==0, "disabled markers need no periodic repaint");
        UnigramChatSettings.setPresence(true);
        check(view.pending!=null && view.invalidations==1, "enabling must refresh and schedule the marker");
        view.pending.run();
        check(view.invalidations==2, "visible marker must age without server updates");
        view.shown=false; view.pending.run();
        check(view.invalidations==2, "hidden view must not repaint");
        UnigramChatSettings.setPresence(false);
        check(view.pending==null && view.invalidations==3, "disabling must clear and stop the marker");
        view.attached=false; view.listener.onViewDetachedFromWindow(view);
        check(view.pending==null, "detach must release pending refresh");
        check(UnigramChatSettings.listeners.isEmpty(), "detach must unregister settings notifications");
    }
}
"""

with tempfile.TemporaryDirectory(prefix="unigram-chat-hooks-") as directory:
    fixture = Path(directory)
    sources = []
    for name, body in STUBS.items():
        path = fixture / name
        path.parent.mkdir(parents=True, exist_ok=True)
        package = name.rsplit("/", 1)[0].replace("/", ".")
        path.write_text("package " + package + ";\n" + body + "\n")
        sources.append(str(path))
    test = fixture / "org/unigram/android/settings/UnigramChatHooksTest.java"
    test.write_text(TEST)
    sources.append(str(test))
    for name in ("UnigramHaptic", "UnigramFilterTabs", "UnigramFolderIcon", "UnigramPresence"):
        sources.append(str(ROOT / f"TMessagesProj/src/main/java/org/unigram/android/settings/{name}.java"))
    output = fixture / "classes"
    subprocess.run([str(jdk / "javac"), "-J-Xmx256m", "-J-XX:ActiveProcessorCount=1",
                    "-d", str(output), *sources], check=True)
    subprocess.run([str(jdk / "java"), "-Xmx128m", "-XX:ActiveProcessorCount=1",
                    "-cp", str(output), "org.unigram.android.settings.UnigramChatHooksTest"], check=True)

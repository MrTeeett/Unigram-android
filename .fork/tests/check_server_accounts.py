#!/usr/bin/env python3
"""Replay cold account-list rendering with production activity and UItem code.

Host JVM doubles replace Android services and unrelated settings, not the
factory registry or account-row construction. This is not a full UI test.
"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
group = next((line[3:] for line in Path("/proc/self/cgroup").read_text().splitlines()
              if line.startswith("0::")), None)
if group is None:
    raise SystemExit("A cgroup v2 process-tree memory limit is required")
control = Path("/sys/fs/cgroup") / group.lstrip("/")
limit = (control / "memory.max").read_text().strip()
swap = (control / "memory.swap.max").read_text().strip()
if not limit.isdigit() or not 0 < int(limit) <= 4 * 1024 ** 3 or swap != "0":
    raise SystemExit("Refusing compilation: MemoryMax <= 4 GiB and swap 0 required")

javac = str(Path(os.environ["JAVA_HOME"]) / "bin/javac") if os.environ.get("JAVA_HOME") else shutil.which("javac")
if not javac:
    raise SystemExit("Set JAVA_HOME to the Android build JDK")
sdk = Path(os.environ.get("ANDROID_SDK_ROOT", os.environ.get("ANDROID_HOME", "")))
platforms = sorted((sdk / "platforms").glob("*/android.jar"))
classes = ROOT / "TMessagesProj/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
if not platforms or not (classes / "org/telegram/ui/Components/UItem.class").is_file():
    raise SystemExit("Android SDK and existing debug module classes required")
caches = Path(os.environ.get("GRADLE_USER_HOME", str(Path.home() / ".gradle"))) / "caches"
dependencies = list(caches.glob("*/transforms/*/transformed/**/*api.jar"))
for cache in (caches, ROOT.parent / ".gradle-baseline/caches"):
    for artifact in ("com.google.zxing/core", "androidx.collection/collection-jvm"):
        dependencies += list((cache / "modules-2/files-2.1" / artifact).glob("*/*/*.jar"))
classpath = os.pathsep.join(map(str, [classes, platforms[-1], *dependencies]))

STUBS = {
    "android/util/LongSparseArray.java": """package android.util;
public class LongSparseArray<T> {
    private final java.util.HashMap<Long,T> values = new java.util.HashMap<>();
    public void put(long key, T value) { values.put(key,value); }
    public T get(long key) { return values.get(key); }
}""",
    "android/text/TextUtils.java": """package android.text;
public class TextUtils {
    public static boolean equals(CharSequence a, CharSequence b) {
        return a == b || a != null && b != null && a.toString().equals(b.toString());
    }
    public static boolean isEmpty(CharSequence value) { return value == null || value.length() == 0; }
}""",
    "org/json/JSONObject.java": """package org.json;
public class JSONObject {
    private final java.util.HashMap<String,Object> values = new java.util.HashMap<>();
    public JSONObject() {}
    public JSONObject(String ignored) { throw new AssertionError("Network parsing is outside this replay"); }
    public JSONObject put(String key, Object value) { values.put(key,value); return this; }
    public String optString(String key) { return String.valueOf(values.getOrDefault(key,"")); }
    public boolean optBoolean(String key) { return Boolean.TRUE.equals(values.get(key)); }
    public long optLong(String key) { Object value=values.get(key); return value instanceof Number ? ((Number)value).longValue() : 0; }
    public JSONArray optJSONArray(String key) { return (JSONArray)values.get(key); }
    public JSONArray getJSONArray(String key) { return optJSONArray(key); }
    public String getString(String key) { return optString(key); }
}""",
    "org/json/JSONArray.java": """package org.json;
public class JSONArray {
    private final java.util.ArrayList<JSONObject> values = new java.util.ArrayList<>();
    public JSONArray put(JSONObject value) { values.add(value); return this; }
    public int length() { return values.size(); }
    public JSONObject optJSONObject(int index) { return values.get(index); }
    public JSONObject getJSONObject(int index) { return values.get(index); }
}""",
    "org/telegram/ui/ActionBar/BaseFragment.java": """package org.telegram.ui.ActionBar;
public class BaseFragment {
    protected int currentAccount;
    public android.content.Context getContext() { return null; }
    public android.app.Activity getParentActivity() { return null; }
    public int getCurrentAccount() { return currentAccount; }
    public int getClassGuid() { return 0; }
    public Theme.ResourcesProvider getResourceProvider() { return null; }
    public android.app.Dialog showDialog(android.app.Dialog dialog) { throw new AssertionError("No dialogs in account replay"); }
    public void onResume() {}
    public void onPause() {}
    public void onFragmentDestroy() {}
}""",
    "org/telegram/ui/Components/UniversalFragment.java": """package org.telegram.ui.Components;
public abstract class UniversalFragment extends org.telegram.ui.ActionBar.BaseFragment {
    public UniversalRecyclerView listView;
    protected abstract CharSequence getTitle();
    protected abstract void fillItems(java.util.ArrayList<UItem> items, UniversalAdapter adapter);
    protected abstract void onClick(UItem item, android.view.View view, int position, float x, float y);
    protected abstract boolean onLongClick(UItem item, android.view.View view, int position, float x, float y);
}""",
    "org/unigram/android/settings/UnigramGeneralSettings.java": """package org.unigram.android.settings;
public class UnigramGeneralSettings {
    public static boolean ru;
    public static boolean russian() { return ru; }
}""",
    "org/unigram/android/settings/UnigramGeneralSettingsCell.java": """package org.unigram.android.settings;
public class UnigramGeneralSettingsCell {
    public static class Factory {
        public static org.telegram.ui.Components.UItem button(int id, CharSequence title) {
            org.telegram.ui.Components.UItem item = new org.telegram.ui.Components.UItem(-1);
            item.id=id; item.text=title; return item;
        }
    }
}""",
}

with tempfile.TemporaryDirectory(prefix="unigram-server-accounts-") as directory:
    output = Path(directory)
    sources = []
    for name, content in STUBS.items():
        path = output / "src" / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        sources.append(path)
    sources += [
        ROOT / "TMessagesProj/src/main/java/org/telegram/ui/Components/UItem.java",
        ROOT / "TMessagesProj/src/main/java/org/unigram/android/settings/UnigramServerAccountsActivity.java",
        ROOT / ".fork/tests/java/org/unigram/android/settings/UnigramServerAccountsTest.java",
    ]
    compilation = subprocess.run([javac, "-J-Xmx384m", "-J-XX:ActiveProcessorCount=1",
                    "-proc:none", "-implicit:none", "--release", "17", "-encoding", "UTF-8",
                    "-cp", classpath, "-d", str(output / "classes"), *map(str, sources)])
    if compilation.returncode:
        raise SystemExit(compilation.returncode)
    for first in ("owner", "member"):
        replay = subprocess.run([str(Path(javac).with_name("java")), "-Xmx192m", "-XX:ActiveProcessorCount=1",
                        "-cp", str(output / "classes") + os.pathsep + classpath,
                        "org.unigram.android.settings.UnigramServerAccountsTest", first])
        if replay.returncode:
            raise SystemExit(replay.returncode)

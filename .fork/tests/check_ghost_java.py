#!/usr/bin/env python3
"""Test production ghost settings/requests with real Telegram TL classes.

Android services, account storage and schedulers use deterministic host doubles.
This checks policy and lifetime behavior, not JNI or Android UI rendering.
"""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
group = next(line[3:] for line in Path("/proc/self/cgroup").read_text().splitlines() if line.startswith("0::"))
scope = Path("/sys/fs/cgroup") / group.lstrip("/")
limit = (scope / "memory.max").read_text().strip()
if not limit.isdigit() or not 0 < int(limit) <= 4294967296 or (scope / "memory.swap.max").read_text().strip() != "0":
    raise SystemExit("Refusing compilation: memory.max <= 4 GiB and swap 0 required")
print("Verified memory.max=" + limit + ", swap=0, compiler workers=1", flush=True)
jdk = Path(os.environ["JAVA_HOME"]) / "bin"
source = ROOT / "TMessagesProj/src/main/java"
classpath = ROOT / "TMessagesProj/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
if not (classpath / "org/telegram/tgnet/TLRPC.class").is_file():
    raise SystemExit("Compile the Android Telegram classes first; this test must use actual TL types")

STUBS = {
    "android/content/SharedPreferences.java": """public interface SharedPreferences {
        String getString(String key,String fallback); Editor edit();
        interface Editor { Editor putString(String key,String value); boolean commit(); }
    }""",
    "android/content/Context.java": """public class Context {
        public static final int MODE_PRIVATE=0;
        public final java.util.Map<String,SharedPreferences> stores=new java.util.HashMap<>();
        public SharedPreferences getSharedPreferences(String name,int mode) {
            return stores.computeIfAbsent(name, k -> new Memory());
        }
        public static class Memory implements SharedPreferences {
            public final java.util.Map<String,String> values=new java.util.HashMap<>();
            public boolean writable=true;
            public String getString(String key,String fallback) { return values.getOrDefault(key,fallback); }
            public Editor edit() { return new Editor() {
                final java.util.Map<String,String> pending=new java.util.HashMap<>();
                public Editor putString(String key,String value) { pending.put(key,value); return this; }
                public boolean commit() { if(!writable) return false; values.putAll(pending); return true; }
            }; }
        }
    }""",
    "org/telegram/messenger/ApplicationLoader.java": """public class ApplicationLoader {
        public static android.content.Context applicationContext=new android.content.Context();
        public static boolean mainInterfacePaused;
    }""",
    "org/telegram/messenger/AndroidUtilities.java": """public class AndroidUtilities {
        public static final java.util.Queue<Runnable> queue=new java.util.ArrayDeque<>(),delayed=new java.util.ArrayDeque<>();
        public static void runOnUIThread(Runnable task) { queue.add(task); }
        public static void runOnUIThread(Runnable task,long delay) { delayed.add(task); }
        public static void flush() { while(!queue.isEmpty()) queue.remove().run(); }
    }""",
    "org/telegram/messenger/UserConfig.java": """public class UserConfig {
        public static final int MAX_ACCOUNT_COUNT=2;
        static final UserConfig[] slots={new UserConfig(),new UserConfig()};
        public long user;
        public boolean test;
        public static UserConfig getInstance(int slot) { return slots[slot]; }
        public boolean isClientActivated() { return user>0; }
        public long getClientUserId() { return user; }
    }""",
    "org/telegram/messenger/MessagesController.java": """public class MessagesController {
        static final MessagesController[] slots={new MessagesController(),new MessagesController()};
        public int updates, differences;
        public static MessagesController getInstance(int slot) { return slots[slot]; }
        public org.telegram.tlgen.TLGen_Chat getChat(long id) { return null; }
        public org.telegram.tlgen.TLGen_User getUser(long id) { return null; }
        public static org.telegram.tlgen.TLGen_InputChannel getInputChannel(org.telegram.tlgen.TLGen_InputPeer p) {
            var result=new org.telegram.tlgen.TLGen_InputChannel_inputChannel(); result.channel_id=p.channel_id; return result;
        }
        public void processUpdates(org.telegram.tlgen.TLGen_Updates u,boolean queue) { updates++; }
        public void processNewDifferenceParams(int id,int pts,int date,int count) { differences++; }
        public java.util.ArrayList<org.telegram.tlgen.TLGen_Update> receipts;
        public boolean processUpdateArray(java.util.ArrayList<org.telegram.tlgen.TLGen_Update> values,
                java.util.ArrayList<org.telegram.tlgen.TLGen_User> users,
                java.util.ArrayList<org.telegram.tlgen.TLGen_Chat> chats,boolean difference,int date) {
            receipts=values; return true;
        }
    }""",
    "org/telegram/messenger/MessagesStorage.java": """public class MessagesStorage {
        public interface IntCallback { void run(int value); }
        public static int max=99;
        public static long dialog;
        public static IntCallback pending;
        public static MessagesStorage getInstance(int slot) { return new MessagesStorage(); }
        public void getDialogMaxMessageId(long id,IntCallback callback) { dialog=id; pending=callback; }
        public static void finish() { var callback=pending; pending=null; if(callback!=null) callback.run(max); }
    }""",
    "org/telegram/messenger/ChatObject.java": "public class ChatObject { public static boolean isChannel(org.telegram.tlgen.TLGen_Chat chat) { return chat instanceof org.telegram.tlgen.TLGen_Chat_channel; } }",
    "org/telegram/messenger/DialogObject.java": "public class DialogObject { public static boolean isEncryptedDialog(long id) { return (id & (1L<<62))!=0; } public static int getEncryptedChatId(long id) { return (int)id; } }",
    "org/telegram/messenger/UserObject.java": "public class UserObject { public static String getUserName(org.telegram.tlgen.TLGen_User user) { return user.first_name; } }",
    "org/telegram/messenger/KeepAliveJob.java": "public class KeepAliveJob { public static int finished; public static void finishJob() { finished++; } }",
    "org/telegram/messenger/NotificationCenter.java": """public class NotificationCenter {
        public static final int mainUserInfoChanged=1;
        public static final java.util.List<Integer> accounts=new java.util.ArrayList<>();
        private final int slot;
        private NotificationCenter(int slot) { this.slot=slot; }
        public static NotificationCenter getInstance(int slot) { return new NotificationCenter(slot); }
        public void postNotificationName(int event) { if(event==mainUserInfoChanged) accounts.add(slot); }
    }""",
    "org/telegram/messenger/FileLog.java": "public class FileLog { public static void e(Throwable error) { throw new AssertionError(error); } public static void e(String error) { throw new AssertionError(error); } }",
    "org/telegram/messenger/BuildVars.java": "public class BuildVars { public static final boolean LOGS_ENABLED=false,DEBUG_PRIVATE_VERSION=false; }",
    "org/unigram/android/security/UnigramDeviceProfile.java": "public class UnigramDeviceProfile { public static boolean ready=true; public static void requireReady() { if(!ready) throw new IllegalStateException(); } }",
    "org/unigram/android/settings/UnigramGeneralSettings.java": "public class UnigramGeneralSettings { public static boolean russian() { return true; } }",
    "org/unigram/android/settings/UnigramSyncWire.java": """public class UnigramSyncWire {
        static String accountScope(org.unigram.shared.contracts.UnigramSettingsFile.Account account) { return account.userId+(account.test?\":test\":\":production\"); }
    }""",
    "org/unigram/android/settings/UnigramServerSync.java": "public class UnigramServerSync { static boolean ghostChanged(int slot, org.unigram.shared.contracts.UnigramSettingsFile.Account account) { return true; } }",
    "org/unigram/android/settings/UnigramSettingsTransfer.java": """public class UnigramSettingsTransfer {
        public static final Object WRITER_LOCK=new Object();
        public static org.unigram.shared.contracts.UnigramSettingsFile.Account account(int slot) throws java.io.IOException {
            var user=org.telegram.messenger.UserConfig.getInstance(slot);
            if(!user.isClientActivated()) throw new java.io.IOException();
            return new org.unigram.shared.contracts.UnigramSettingsFile.Account(user.user,user.test);
        }
    }""",
    "org/telegram/tgnet/ConnectionsManager.java": """public class ConnectionsManager {
        public static final java.util.List<TLObject> sent=new java.util.ArrayList<>();
        public static final java.util.Map<TLObject,RequestDelegate> callbacks=new java.util.IdentityHashMap<>();
        private final int slot;
        private ConnectionsManager(int slot) { this.slot=slot; }
        public static ConnectionsManager getInstance(int slot) { return new ConnectionsManager(slot); }
        public int sendRequest(TLMethod<?> request,RequestDelegate callback) {
            var prepared=org.unigram.android.settings.UnigramGhostRequests.intercept(slot,request,callback,null);
            if(prepared.response==null) { sent.add(request); callbacks.put(request,prepared.completion); }
            else if(prepared.completion!=null) prepared.completion.run(prepared.response,null);
            return sent.size();
        }
    }""",
}

with tempfile.TemporaryDirectory(prefix="unigram-ghost-android-") as temporary:
    fixture = Path(temporary)
    files = []
    for name, body in STUBS.items():
        path = fixture / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("package " + name.rsplit("/", 1)[0].replace("/", ".") + ";\n" + body + "\n")
        files.append(path)
    files += [source / "org/unigram/android/settings/UnigramGhostRequests.java", source / "org/unigram/android/settings/UnigramGhostSettings.java",
              source / "org/unigram/shared/contracts/UnigramGhostMode.java", ROOT / ".fork/tests/java/org/unigram/android/settings/GhostRequestsConformance.java"]
    classes = fixture / "classes"
    subprocess.run([str(jdk / "javac"), "-J-Xmx384m", "-J-XX:ActiveProcessorCount=1", "-proc:none", "-implicit:none",
                    "--release", "17", "-encoding", "UTF-8", "-cp", str(classpath), "-d", str(classes), *map(str, files)], check=True)
    subprocess.run([str(jdk / "java"), "-Xmx256m", "-XX:ActiveProcessorCount=1", "-cp", os.pathsep.join(map(str,(classes,classpath))),
                    "org.unigram.android.settings.GhostRequestsConformance"], check=True)

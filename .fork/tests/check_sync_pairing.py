#!/usr/bin/env python3
"""Replay production pairing with fake Telegram transport and real JNI crypto.

No network or real account/storage is used. JSON/Base64 host adapters replace
Android framework classes. UI and the existing HTTPS enrollment are separate
from this transport/state-machine test.
"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
group = next(line[3:] for line in Path('/proc/self/cgroup').read_text().splitlines() if line.startswith('0::'))
control = Path('/sys/fs/cgroup') / group.lstrip('/')
limit = (control / 'memory.max').read_text().strip()
if not limit.isdigit() or not 0 < int(limit) <= 4294967296 or (control / 'memory.swap.max').read_text().strip() != '0':
    raise SystemExit('Refusing compilation: MemoryMax <= 4 GiB and swap 0 required')
jdk = Path(os.environ['JAVA_HOME'])
crypto = Path(os.environ['UNIGRAM_SYNC_CRYPTO_BUILD_DIR'])
vectors = Path(os.environ['UNIGRAM_PAIRING_VECTORS'])
cache = Path(os.environ.get('GRADLE_USER_HOME', str(Path.home() / '.gradle'))) / 'caches/modules-2/files-2.1'
gson = sorted((cache / 'com.google.code.gson/gson').glob('*/*/*.jar'))[-1]


def scanner_lifecycle_source(source):
    """Compile the production callback/stop bodies against a deterministic UI queue."""
    def body(signature):
        start = source.index('{', source.index(signature))
        depth = 0
        for end in range(start, len(source)):
            depth += (source[end] == '{') - (source[end] == '}')
            if depth == 0:
                return source[start:end + 1]
        raise AssertionError('Unbalanced scanner method: ' + signature)

    return '''package org.unigram.android.settings;
import org.telegram.messenger.AndroidUtilities;
class ScannerLifecycle {
 boolean destroyed, paused;
 int scanGeneration;
 Runnable scanResult;
 BottomSheet scanSheet;
 final java.util.List<String> accepted = new java.util.ArrayList<>();
 static class BottomSheet { int dismissals; void dismiss() { dismissals++; } }
 boolean isPaused() { return paused; }
 void confirmOrAdd(String code) { accepted.add(code); }
 void handleScanResult(int generation, String code) @RESULT@
 void stopScanner() @STOP@
 void dismissed(int generation) @DISMISS@
}'''.replace('@RESULT@', body('private void handleScanResult(')).replace(
        '@STOP@', body('private void stopScanner(')).replace('@DISMISS@', body('public void onDismiss()'))


STUBS = {
'org/json/JSONObject.java': '''package org.json;
import com.google.gson.*;
public class JSONObject {
 final JsonObject value;
 public JSONObject() { value = new JsonObject(); }
 public JSONObject(String text) { value = JsonParser.parseString(text).getAsJsonObject(); }
 JSONObject(JsonObject value) { this.value = value; }
 static JsonElement wrap(Object value) {
  if (value instanceof JSONObject o) return o.value;
  if (value instanceof JSONArray a) return a.value;
  return new Gson().toJsonTree(value);
 }
 public JSONObject put(String key, Object item) { value.add(key, wrap(item)); return this; }
 public Object get(String key) {
  JsonElement item = value.get(key); if (item == null) throw new IllegalArgumentException(key);
  if (item.isJsonObject()) return new JSONObject(item.getAsJsonObject());
  if (item.isJsonArray()) return new JSONArray(item.getAsJsonArray());
  JsonPrimitive p = item.getAsJsonPrimitive();
  if (p.isBoolean()) return p.getAsBoolean(); if (p.isString()) return p.getAsString(); return p.getAsLong();
 }
 public String getString(String key) { return (String)get(key); }
 public boolean getBoolean(String key) { return (Boolean)get(key); }
 public int getInt(String key) { return ((Number)get(key)).intValue(); }
 public JSONObject getJSONObject(String key) { return (JSONObject)get(key); }
 public JSONObject optJSONObject(String key) { return has(key) && get(key) instanceof JSONObject o ? o : null; }
 public JSONArray getJSONArray(String key) { return (JSONArray)get(key); }
 public boolean has(String key) { return value.has(key); }
 public Object remove(String key) { return value.remove(key); }
 public boolean optBoolean(String key) { return has(key) && getBoolean(key); }
 public String optString(String key) { return has(key) ? getString(key) : ""; }
 public String toString() { return value.toString(); }
}''',
'org/json/JSONArray.java': '''package org.json;
import com.google.gson.*;
public class JSONArray {
 final JsonArray value;
 public JSONArray() { value = new JsonArray(); }
 JSONArray(JsonArray value) { this.value = value; }
 public int length() { return value.size(); }
 public JSONArray put(Object item) { value.add(JSONObject.wrap(item)); return this; }
 public JSONObject getJSONObject(int i) { return new JSONObject(value.get(i).getAsJsonObject()); }
}''',
'android/util/Base64.java': '''package android.util;
public class Base64 {
 public static final int NO_WRAP=2, NO_PADDING=1, URL_SAFE=8;
 public static byte[] decode(String v,int flags) { return ((flags&URL_SAFE)!=0?java.util.Base64.getUrlDecoder():java.util.Base64.getDecoder()).decode(v); }
 public static String encodeToString(byte[] v,int flags) {
  java.util.Base64.Encoder e=(flags&URL_SAFE)!=0?java.util.Base64.getUrlEncoder():java.util.Base64.getEncoder();
  return ((flags&NO_PADDING)!=0?e.withoutPadding():e).encodeToString(v);
 }
}''',
'android/os/SystemClock.java': '''package android.os;
public class SystemClock { public static long now=1000; public static long elapsedRealtime(){return now;} }''',
'android/content/SharedPreferences.java': '''package android.content;
public class SharedPreferences {
 final java.util.Map<String,Long> values=new java.util.HashMap<>();
 public java.util.Map<String,Long> getAll(){return new java.util.HashMap<>(values);}
 public long getLong(String k,long d){return values.getOrDefault(k,d);}
 public Editor edit(){return new Editor();}
 public class Editor {
  public Editor putLong(String k,long v){values.put(k,v);return this;}
  public Editor remove(String k){values.remove(k);return this;}
  public boolean commit(){return true;} public void apply(){}
 }
}''',
'android/content/Context.java': '''package android.content;
public class Context { public static final int MODE_PRIVATE=0; final SharedPreferences prefs=new SharedPreferences();
 public SharedPreferences getSharedPreferences(String n,int m){return prefs;} }''',
'org/telegram/messenger/ApplicationLoader.java': '''package org.telegram.messenger;
public class ApplicationLoader { public static boolean mainInterfacePaused; public static android.content.Context applicationContext=new android.content.Context(); }''',
'org/telegram/messenger/AndroidUtilities.java': '''package org.telegram.messenger;
public class AndroidUtilities {
 public static final java.util.ArrayDeque<Runnable> queue=new java.util.ArrayDeque<>();
 public static final java.util.Map<Runnable,Long> timers=new java.util.HashMap<>();
 public static void runOnUIThread(Runnable r){queue.add(r);}
 public static void runOnUIThread(Runnable r,long delay){timers.put(r,android.os.SystemClock.now+delay);}
 public static void cancelRunOnUIThread(Runnable r){timers.remove(r);queue.remove(r);}
 public static void drain(){int n=0;while(!queue.isEmpty()){if(++n>100)throw new AssertionError("loop");queue.remove().run();}}
 public static void advance(long ms){android.os.SystemClock.now+=ms;for(var e:new java.util.HashMap<>(timers).entrySet())if(e.getValue()<=android.os.SystemClock.now){timers.remove(e.getKey());queue.add(e.getKey());}drain();}
}''',
'org/telegram/messenger/UserConfig.java': '''package org.telegram.messenger;
public class UserConfig {
 public static final int MAX_ACCOUNT_COUNT=2; static UserConfig[] slots={new UserConfig(),new UserConfig()};
 public long user=123456;public static UserConfig getInstance(int slot){return slots[slot];}
 public long getClientUserId(){return user;}public boolean isClientActivated(){return true;}
}''',
'org/telegram/messenger/MessageObject.java': '''package org.telegram.messenger;
public class MessageObject { public org.telegram.tgnet.TLRPC.Message messageOwner; public MessageObject(org.telegram.tgnet.TLRPC.Message m){messageOwner=m;} }''',
'org/telegram/messenger/NotificationCenter.java': '''package org.telegram.messenger;
public class NotificationCenter {
 public static final int didReceiveNewMessages=1,didUpdateConnectionState=2,appDidLogout=3;
 public interface NotificationCenterDelegate {void didReceivedNotification(int id,int slot,Object...args);}
 static NotificationCenter[] slots={new NotificationCenter(0),new NotificationCenter(1)};
 final int slot; final java.util.Map<Integer,java.util.Set<NotificationCenterDelegate>> observers=new java.util.HashMap<>();
 NotificationCenter(int s){slot=s;}public static NotificationCenter getInstance(int s){return slots[s];}
 public void addObserver(NotificationCenterDelegate o,int id){observers.computeIfAbsent(id,k->new java.util.HashSet<>()).add(o);}
 public void removeObserver(NotificationCenterDelegate o,int id){if(observers.containsKey(id))observers.get(id).remove(o);}
 public void post(int id,Object...args){for(var o:new java.util.HashSet<>(observers.getOrDefault(id,java.util.Set.of())))o.didReceivedNotification(id,slot,args);}
}''',
'org/telegram/messenger/MessagesController.java': '''package org.telegram.messenger;
public class MessagesController {
 public static MessagesController getInstance(int slot){return new MessagesController();}
 public void processUpdates(org.telegram.tgnet.TLRPC.Updates u,boolean b){}
 public void deleteMessages(java.util.ArrayList<Integer> ids,Object a,Object b,long self,int c,boolean d,int e,boolean f){}
}''',
'org/telegram/tgnet/TLRPC.java': '''package org.telegram.tgnet;
public class TLRPC {
 public static class TL_inputPeerSelf{}
 public static class Peer{public long user_id=123456;}
 public static class Message{public int id;public Peer peer_id=new Peer();public String message;}
 public static class Update{}
 public static class Updates{public int id;public java.util.ArrayList<Update> updates=new java.util.ArrayList<>();}
 public static class TL_updateShortSentMessage extends Updates{}
 public static class TL_messages_sendMessage{public TL_inputPeerSelf peer;public boolean silent,no_webpage;public String message;public long random_id;}
 public static class TL_messages_getHistory{public TL_inputPeerSelf peer;public int limit;}
 public static class TL_messages_deleteMessages{public java.util.ArrayList<Integer> id;public boolean revoke;}
 public static class messages_Messages{public java.util.ArrayList<Message> messages=new java.util.ArrayList<>();}
}''',
'org/telegram/tgnet/tl/TL_update.java': '''package org.telegram.tgnet.tl;
public class TL_update {
 public static class TL_updateMessageID extends org.telegram.tgnet.TLRPC.Update{public long random_id;public int id;}
 public static class TL_updateNewMessage extends org.telegram.tgnet.TLRPC.Update{public org.telegram.tgnet.TLRPC.Message message;}
}''',
'org/telegram/tgnet/ConnectionsManager.java': '''package org.telegram.tgnet;
import org.telegram.messenger.*;
public class ConnectionsManager {
 public interface Callback{void complete(Object response,Object error);}
 static ConnectionsManager[] slots={new ConnectionsManager(),new ConnectionsManager()};
 public static java.util.ArrayList<TLRPC.Message> messages=new java.util.ArrayList<>();
 public static int sequence, histories, sends;public static boolean failSend;
 public static ConnectionsManager getInstance(int slot){return slots[slot];}
 public int sendRequest(Object query,Callback callback){
  int request=++sequence;
  AndroidUtilities.runOnUIThread(()->{
   if(query instanceof TLRPC.TL_messages_sendMessage q){
    sends++;if(failSend){callback.complete(null,new Object());return;}
    TLRPC.Message m=new TLRPC.Message();m.id=request;m.message=q.message;messages.add(m);
    TLRPC.TL_updateShortSentMessage u=new TLRPC.TL_updateShortSentMessage();u.id=m.id;callback.complete(u,null);
    for(int i=0;i<2;i++)NotificationCenter.getInstance(i).post(NotificationCenter.didReceiveNewMessages,123456L,new java.util.ArrayList<>(java.util.List.of(new MessageObject(m))));
   }else if(query instanceof TLRPC.TL_messages_getHistory){histories++;TLRPC.messages_Messages r=new TLRPC.messages_Messages();r.messages.addAll(messages);callback.complete(r,null);}
   else if(query instanceof TLRPC.TL_messages_deleteMessages q){messages.removeIf(m->q.id.contains(m.id));callback.complete(new Object(),null);}
  });return request;
 }
 public void cancelRequest(int id,boolean b){}
}''',
'org/unigram/android/settings/UnigramSettingsTransfer.java': '''package org.unigram.android.settings;
class UnigramSettingsTransfer {static org.unigram.shared.contracts.UnigramSettingsFile.Account account(int s){return new org.unigram.shared.contracts.UnigramSettingsFile.Account(org.telegram.messenger.UserConfig.getInstance(s).getClientUserId(),false);}}''',
'org/unigram/android/settings/UnigramServerSync.java': '''package org.unigram.android.settings;
import org.json.JSONObject;import org.telegram.messenger.AndroidUtilities;
class UnigramServerSync {
 interface Callback{void complete(Result r);}
 static class Result{String message,code;Result(String m,String c,Object p){message=m;code=c;}}
 static Result ok(String m){return new Result(m,null,null);}
 static JSONObject[] keys=new JSONObject[2];static boolean[] connected={true,false};static int adds,joins,cancels;
 static JSONObject metadata()throws Exception{return new JSONObject().put("version",1).put("profile_id","a".repeat(32)).put("generation","b".repeat(32)).put("endpoint","https://sync.example:18443");}
 static void deviceOffer(int s,Callback done){try{JSONObject v=metadata();UnigramSyncWire.bind(v,UnigramSettingsTransfer.account(s));done.complete(new Result("device_offer",UnigramSyncWire.code(UnigramSyncPairingCode.OFFER,v),null));}catch(Exception e){throw new RuntimeException(e);}}
 static void deviceRequest(int s,Callback done){try{
  if(connected[s]){done.complete(ok("already_connected"));return;}
  if(keys[s]==null)keys[s]=UnigramSyncWire.keys(UnigramSettingsTransfer.account(s));
  JSONObject v=new JSONObject().put("version",1).put("device_id",keys[s].getString("device_id")).put("public_key",keys[s].getString("device_public_key"));
  UnigramSyncWire.bind(v,UnigramSettingsTransfer.account(s));done.complete(new Result("device_request",UnigramSyncWire.code("nxdevice1:",v),null));
 }catch(Exception e){throw new RuntimeException(e);}}
 static void addDevice(int s,String code,Callback done){try{
  JSONObject v=UnigramSyncWire.code("nxdevice1:",code);if(v.has("target_profile_id"))UnigramSyncPairingCode.verifyTarget(v,metadata());
  adds++;JSONObject invitation=metadata().put("kind","join").put("device_id",v.getString("device_id"));
  done.complete(new Result("invitation",UnigramSyncWire.code("nxsync1:",invitation),null));
 }catch(Exception e){done.complete(ok("pairing_invalid"));}}
 static void connect(int s,String code,Callback done){try{
  JSONObject v=UnigramSyncWire.code("nxsync1:",code);if(!v.getString("device_id").equals(keys[s].getString("device_id")))throw new Exception();
  joins++;connected[s]=true;AndroidUtilities.runOnUIThread(()->done.complete(ok("connected")));
 }catch(Exception e){done.complete(ok("pairing_invalid"));}}
 static void policyChanged(){cancels++;}
}'''
}

def run(command):
    subprocess.run(list(map(str, command)), check=True)

with tempfile.TemporaryDirectory(prefix='unigram-pairing-test-') as temporary:
    temp = Path(temporary)
    sources = []
    for name, content in STUBS.items():
        path = temp / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)
        sources.append(path)
    base = ROOT / 'TMessagesProj/src/main/java'
    sources += [base / 'org/unigram/android/settings' / name for name in ('UnigramSyncPairing.java', 'UnigramSyncPairingCode.java', 'UnigramSyncWire.java', 'UnigramSyncRecovery.java')]
    sources += [base / 'org/unigram/shared/contracts' / name for name in ('UnigramSyncClient.java', 'UnigramSyncCrypto.java', 'UnigramSettingsFile.java', 'UnigramSettingsFileCrypto.java', 'UnigramSettingsSync.java')]
    scanner = temp / 'ScannerLifecycle.java'
    scanner.write_text(scanner_lifecycle_source((base / 'org/unigram/android/settings/UnigramServerSyncActivity.java').read_text(encoding='utf-8')), encoding='utf-8')
    sources += [scanner]
    sources += [ROOT / '.fork/tests/java/org/unigram/android/settings' / name for name in ('UnigramSyncPairingTest.java', 'UnigramSyncRecoveryTest.java', 'UnigramSyncScannerTest.java')]
    library = temp / 'libunigram_sync_pairing_test.so'
    native = ROOT / 'TMessagesProj/jni/unigram/settings_file'
    run(['cc', '-shared', '-fPIC', '-O0', '-I'+str(jdk/'include'), '-I'+str(jdk/'include/linux'), '-I'+str(native), native/'settings_sync_jni.c', crypto/'Release/libunigram_settings_file_crypto.a', crypto/'sodium/Release/libunigram_sodium.a', '-pthread', '-o', library])
    run([jdk/'bin/javac', '-J-Xmx384m', '-J-XX:ActiveProcessorCount=1', '-proc:none', '--release', '17', '-encoding', 'UTF-8', '-cp', gson, '-d', temp/'classes', *sources])
    run([jdk/'bin/java', '-Xmx192m', '-XX:ActiveProcessorCount=1', '-cp', str(temp/'classes')+os.pathsep+str(gson), 'org.unigram.android.settings.UnigramSyncPairingTest', library, vectors])
    run([jdk/'bin/java', '-Xmx128m', '-XX:ActiveProcessorCount=1', '-cp', str(temp/'classes')+os.pathsep+str(gson), 'org.unigram.android.settings.UnigramSyncScannerTest'])
    if os.environ.get('UNIGRAM_RECOVERY_VECTORS'):
        run([jdk/'bin/java', '-Xmx192m', '-XX:ActiveProcessorCount=1', '-cp', str(temp/'classes')+os.pathsep+str(gson), 'org.unigram.android.settings.UnigramSyncRecoveryTest', library, Path(os.environ['UNIGRAM_RECOVERY_VECTORS'])])

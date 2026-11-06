package org.unigram.android.settings;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.json.JSONObject;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

public final class UnigramSyncPairingTest {
    static void check(boolean value, String name) { if (!value) throw new AssertionError(name); }
    interface Checked { void run() throws Exception; }
    static void reject(Checked action, String name) throws Exception {
        try { action.run(); } catch (Exception expected) { return; }
        throw new AssertionError(name);
    }
    static void reset() {
        AndroidUtilities.queue.clear(); AndroidUtilities.timers.clear();
        ConnectionsManager.messages.clear(); ConnectionsManager.failSend = false;
        ApplicationLoader.mainInterfacePaused = false;
        UnigramServerSync.keys = new JSONObject[2]; UnigramServerSync.connected = new boolean[]{true,false};
        UnigramServerSync.adds = UnigramServerSync.joins = 0;
        UserConfig.getInstance(1).user = 123456;
    }
    static final class Flow {
        String offer, request, result;
        int approvals;
        UnigramSyncPairing enrolled = new UnigramSyncPairing(0, code -> offer = code, r -> {
            check("pairing_request".equals(r.message), "enrolled device receives a request for confirmation");
            request = r.code; approvals++;
        });
        UnigramSyncPairing fresh = new UnigramSyncPairing(1, code -> {}, r -> result = r.message);
        Flow() { enrolled.offer(); AndroidUtilities.drain(); }
        void join() { fresh.join(offer); AndroidUtilities.drain(); }
        void stop() { enrolled.stop(); fresh.stop(); }
    }
    static void post(int slot, String text) {
        TLRPC.Message m = new TLRPC.Message(); m.id = ++ConnectionsManager.sequence; m.message = text;
        NotificationCenter.getInstance(slot).post(NotificationCenter.didReceiveNewMessages, 123456L,
                new java.util.ArrayList<>(java.util.List.of(new org.telegram.messenger.MessageObject(m))));
        AndroidUtilities.drain();
    }
    public static void main(String[] args) throws Exception {
        check(UnigramSyncPairingCode.action("nxpair-offer1:fixture", false) == UnigramSyncPairingCode.Action.JOIN_OFFER,
                "new device accepts an enrolled device QR");
        check(UnigramSyncPairingCode.action("nxpair1:fixture", true) == UnigramSyncPairingCode.Action.APPROVE_REQUEST,
                "enrolled device approves a new device QR");
        check(UnigramSyncPairingCode.action("nxsync1:fixture", false) == UnigramSyncPairingCode.Action.ACCEPT_INVITATION,
                "other-account invitations remain available");
        check(UnigramSyncPairingCode.action("nxpair-offer1:fixture", true) == UnigramSyncPairingCode.Action.INVALID
                && UnigramSyncPairingCode.action("nxpair1:fixture", false) == UnigramSyncPairingCode.Action.INVALID
                && UnigramSyncPairingCode.action("nxsync1:fixture", true) == UnigramSyncPairingCode.Action.INVALID,
                "QR roles cannot silently replace an existing connection");
        for (String code : new String[]{null, "", "nxdevice1:fixture", "https://example.invalid"}) {
            check(UnigramSyncPairingCode.action(code, true) == UnigramSyncPairingCode.Action.INVALID
                    && UnigramSyncPairingCode.action(code, false) == UnigramSyncPairingCode.Action.INVALID,
                    "raw legacy requests and unrelated codes rejected");
        }
        System.load(args[0]);
        JSONObject vector = new JSONObject(Files.readString(Path.of(args[1])));
        JSONObject fixture = vector.getJSONObject("offer");
        String hash = UnigramSyncWire.hex(java.security.MessageDigest.getInstance("SHA-256").digest(UnigramSyncPairingCode.offerAAD(fixture)));
        check(hash.equals("2b07433bc3113882d909d06f2d1cade9b046cb2676c8d6e5dcea52601146cd57"), "Qt/Java offer AAD parity");
        UnigramSyncPairingCode.parseOffer(UnigramSyncWire.code(UnigramSyncPairingCode.OFFER,fixture),new UnigramSettingsFile.Account(123456,false),1800000000);
        byte[] opened = UnigramSyncWire.crypt(fixture,"reply_key",2,UnigramSyncPairingCode.offerAAD(fixture),UnigramSyncWire.unb64(vector.getString("ciphertext")),false);
        check(Arrays.equals(opened,UnigramSyncWire.unb64(vector.getString("request"))), "Java decrypts the actual Qt request");
        for (String key : new String[]{"profile_id","generation","endpoint"}) {
            JSONObject changed = new JSONObject(fixture.toString()).put(key,"changed");
            reject(() -> UnigramSyncPairingCode.verifyReply(changed,fixture),"reply target changed");
        }
        reset();
        Flow good = new Flow(); good.join();
        check(good.request != null && good.approvals == 1 && UnigramServerSync.adds == 0 && UnigramServerSync.joins == 0, "scan or paste waits for explicit enrolled-device approval");
        JSONObject request = UnigramSyncPairing.parse(0,good.request);
        java.lang.reflect.Method aad = UnigramSyncPairing.class.getDeclaredMethod("aad",JSONObject.class); aad.setAccessible(true);
        JSONObject wrongReply = UnigramServerSync.metadata().put("kind","join").put("device_id",request.getString("device_id")).put("endpoint","https://other.example");
        byte[] wrongBox = UnigramSyncWire.crypt(request,"reply_key",2,(byte[])aad.invoke(null,request),UnigramSyncWire.utf8(UnigramSyncWire.code("nxsync1:",wrongReply)),true);
        post(1,"nxpair-reply1:"+request.getString("request_id")+":"+UnigramSyncWire.b64(wrongBox));
        check(UnigramServerSync.joins == 0 && good.result == null,"reply cannot switch the scanned server");
        UnigramSyncPairing.approve(0,good.request,r -> check("pairing_sent".equals(r.message),"reply delivered"));
        AndroidUtilities.drain();
        check("connected".equals(good.result) && UnigramServerSync.adds == 1 && UnigramServerSync.joins == 1,"confirmed device joins automatically without a copied reply code");
        good.fresh.resume(); AndroidUtilities.drain();
        check(UnigramServerSync.joins == 1,"completed waiter cannot join again"); good.stop();
        reset();
        Flow wrongAccount = new Flow(); UserConfig.getInstance(1).user = 654321; wrongAccount.join();
        check("pairing_invalid".equals(wrongAccount.result) && UnigramServerSync.keys[1] == null,"wrong account rejected before device keys are generated"); wrongAccount.stop();
        reset();
        Flow expired = new Flow();
        JSONObject old = UnigramSyncWire.code(UnigramSyncPairingCode.OFFER,expired.offer).put("expires_at",Long.toString(System.currentTimeMillis()/1000-1));
        expired.fresh.join(UnigramSyncWire.code(UnigramSyncPairingCode.OFFER,old)); AndroidUtilities.drain();
        check("pairing_invalid".equals(expired.result) && UnigramServerSync.keys[1] == null,"expired code rejected before enrollment"); expired.stop();
        reset();
        Flow cancelled = new Flow(); cancelled.join(); cancelled.fresh.stop();
        UnigramSyncPairing.approve(0,cancelled.request,r -> {}); AndroidUtilities.drain();
        check(UnigramServerSync.joins == 0 && cancelled.result == null,"closing new-device dialog prevents joining after a late reply"); cancelled.stop();
        reset();
        Flow closed = new Flow(); closed.enrolled.stop(); closed.join();
        check(closed.request == null && UnigramServerSync.adds == 0,"closed offer cannot approve an incoming request"); closed.stop();
        reset();
        Flow failure = new Flow(); ConnectionsManager.failSend = true; failure.join();
        check("pairing_delivery_failed".equals(failure.result) && UnigramServerSync.adds == 0,"delivery failure has a recoverable result"); failure.stop();
        reset();
        Flow timeout = new Flow(); timeout.enrolled.stop(); timeout.join();
        AndroidUtilities.advance(300001);
        check("pairing_expired".equals(timeout.result) && UnigramServerSync.joins == 0,"monotonic timeout stops waiting"); timeout.stop();
        reset();
        Flow paused = new Flow(); ApplicationLoader.mainInterfacePaused = true; paused.join();
        check(paused.request == null,"background receiver does not approve");
        ApplicationLoader.mainInterfacePaused = false; paused.enrolled.resume(); paused.fresh.resume(); AndroidUtilities.drain();
        check(paused.request != null,"foreground history fetch recovers a request missed while paused");
        UnigramSyncPairing.approve(0,paused.request,r -> {}); AndroidUtilities.drain();
        check("connected".equals(paused.result),"recovered request completes"); paused.stop();
        reset();
        Flow logout = new Flow(); NotificationCenter.getInstance(0).post(NotificationCenter.appDidLogout); logout.join();
        check(logout.request == null && UnigramServerSync.adds == 0,"logout stops the offer"); logout.stop();
        reset();
        String[] requestCode = {null}, requestResult = {null};
        UnigramSyncPairing requesting = new UnigramSyncPairing(1,c -> requestCode[0]=c,r -> requestResult[0]=r.message);
        requesting.start(); AndroidUtilities.drain();
        check(requestCode[0] != null && UnigramServerSync.adds == 0 && UnigramServerSync.joins == 0,
                "new device shows a QR without enrolling before approval");
        check(UnigramSyncPairingCode.action(requestCode[0], true) == UnigramSyncPairingCode.Action.APPROVE_REQUEST,
                "enrolled scanner routes the new device QR to confirmation");
        UnigramSyncPairing.approve(0,requestCode[0],r -> {}); AndroidUtilities.drain();
        check("connected".equals(requestResult[0]) && UnigramServerSync.adds == 1 && UnigramServerSync.joins == 1,
                "reverse QR flow joins automatically after explicit approval"); requesting.stop();
        reset();
        String[] cancelledCode = {null}, cancelledResult = {null};
        UnigramSyncPairing cancelledRequest = new UnigramSyncPairing(1,c -> cancelledCode[0]=c,r -> cancelledResult[0]=r.message);
        cancelledRequest.start(); AndroidUtilities.drain(); cancelledRequest.stop();
        UnigramSyncPairing.approve(0,cancelledCode[0],r -> {}); AndroidUtilities.drain();
        check(cancelledResult[0] == null && UnigramServerSync.joins == 0,
                "closing reverse QR prevents enrollment from a late reply");
        System.out.println("Android pairing state machine and Qt/Java crypto interoperability: PASS");
    }
}

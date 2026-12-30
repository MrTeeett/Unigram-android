package org.unigram.android.settings;

import org.unigram.shared.contracts.UnigramGhostMode;
import org.telegram.messenger.*;
import org.telegram.tgnet.*;
import org.telegram.tlgen.*;

public final class GhostRequestsConformance {
    private static int checks;
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
    private static TLGen_InputPeer user(long id) { var peer=new TLGen_InputPeer_inputPeerUser(); peer.user_id=id; return peer; }
    private static TLMethod_messages_readHistory read(long id) {
        var request=new TLMethod_messages_readHistory(); request.peer=user(id); request.max_id=99; return request;
    }
    private static void response(TLMethod<?> request, UnigramGhostMode.Config config, Class<?> expected) {
        TLObject reply=UnigramGhostRequests.prepare(config,request,42,false);
        check(expected.isInstance(reply),"Local response type: "+request.getClass());
        var output=new SerializedData(); reply.serializeToStream(output);
        var input=new SerializedData(output.toByteArray());
        TLObject parsed=request.deserializeResponseT(input,input.readInt32(true),true);
        check(expected.isInstance(parsed),"Actual Telegram decoder accepts ghost response");
        if (expected == TLEnumObject.class) check(TLGen_Bool.boolTrue.is(parsed), "Boolean true");
        if(parsed instanceof TLGen_messages_AffectedMessages) {
            var affected=(TLGen_messages_AffectedMessages)parsed;
            check(affected.pts==-1 && affected.pts_count==0,"Do not advance server pts");
        }
    }
    public static void main(String[] args) throws Exception {
        var hidden=UnigramGhostMode.Config.hidden();
        var off=UnigramGhostMode.Config.defaults();
        var exceptions=hidden.exception("user:7",false,true).exception("chat:7",true,true);
        response(read(8),hidden,TLGen_messages_AffectedMessages.class);
        check(UnigramGhostRequests.prepare(off,read(8),42,false)==null,"Disabled read remains native");
        check(UnigramGhostRequests.prepare(exceptions,read(7),42,false)==null,"Read exception allowed");
        check(UnigramGhostRequests.prepare(hidden,read(8),42,true)==null,"Explicit after-send read permit");
        var contents=new TLMethod_messages_readMessageContents(); contents.id.add(10);
        response(contents,hidden,TLGen_messages_AffectedMessages.class);
        check(UnigramGhostRequests.prepare(exceptions,contents,42,false,"user:7")==null,"Voice/content exception resolves its chat");
        var discussion=new TLMethod_messages_readDiscussion(); discussion.peer=user(8);
        response(discussion,hidden,TLEnumObject.class);
        var channel=new TLGen_InputChannel_inputChannel(); channel.channel_id=7;
        var channelRead=new TLMethod_channels_readHistory(); channelRead.channel=channel;
        response(channelRead,hidden,TLEnumObject.class);
        check(UnigramGhostRequests.prepare(exceptions,channelRead,42,false)!=null,"User and channel IDs cannot collide");
        var channelContents=new TLMethod_channels_readMessageContents(); channelContents.channel=channel; channelContents.id.add(10);
        response(channelContents,hidden,TLEnumObject.class);
        var secretPeer=new TLGen_InputEncryptedChat(); secretPeer.chat_id=9;
        var secretRead=new TLMethod_messages_readEncryptedHistory(); secretRead.peer=secretPeer;
        response(secretRead,hidden,TLEnumObject.class);
        var typing=new TLMethod_messages_setTyping(); typing.peer=user(7); typing.action=new TLGen_SendMessageAction_sendMessageTypingAction();
        response(typing,exceptions,TLEnumObject.class);
        typing.peer=new TLGen_InputPeer_inputPeerChat(); typing.peer.chat_id=7;
        check(UnigramGhostRequests.prepare(exceptions,typing,42,false)==null,"Independent typing exception");
        var encryptedTyping=new TLMethod_messages_setEncryptedTyping(); encryptedTyping.peer=secretPeer;
        response(encryptedTyping,hidden,TLEnumObject.class);
        var storyRead=new TLMethod_stories_readStories(); storyRead.peer=user(8); storyRead.max_id=5;
        response(storyRead,hidden,Vector.class);
        check(UnigramGhostRequests.prepare(hidden.exception("user:8",false,true),storyRead,42,false)==null,"Story read exception");
        var storyViews=new TLMethod_stories_incrementStoryViews(); storyViews.peer=user(8); storyViews.id.add(5);
        response(storyViews,hidden,TLEnumObject.class);
        var views=new TLMethod_messages_getMessagesViews(); views.peer=user(8); views.increment=true;
        check(UnigramGhostRequests.prepare(hidden,views,42,false)==null && !views.increment,"Fetch real view counts without increment");
        views.peer=user(7); views.increment=true;
        UnigramGhostRequests.prepare(exceptions,views,42,false);
        check(views.increment,"View increment for excepted chat");
        var status=new TLMethod_account_updateStatus();
        UnigramGhostRequests.prepare(hidden,status,42,false); check(status.offline,"Online status forced offline");
        status.offline=false; UnigramGhostRequests.prepare(off,status,42,false); check(!status.offline,"Normal online status allowed");

        UserConfig.getInstance(0).user=42; UserConfig.getInstance(1).user=43;
        check(UnigramGhostSettings.set(0,hidden),"Save account ghost state");
        AndroidUtilities.flush(); ConnectionsManager.sent.clear();
        check(UnigramGhostSettings.get(0).active() && !UnigramGhostSettings.get(1).active(),"Account-specific preferences");
        check(UnigramGhostRequests.keepUnread(0,8) && !UnigramGhostRequests.keepUnread(1,8),"Preserve unread counters only in the configured account");
        check(UnigramGhostSettings.set(0,hidden.exception("user:8",false,true)) && !UnigramGhostRequests.keepUnread(0,8),"Read exceptions retain normal local read behavior");
        check(UnigramGhostSettings.set(0,hidden),"Restore hidden state");
        UserConfig.getInstance(0).user=43;
        check(!UnigramGhostSettings.get(0).active(),"Slot reuse cannot expose another account's settings");
        UserConfig.getInstance(0).user=42; UserConfig.getInstance(0).test=true;
        check(!UnigramGhostSettings.get(0).active(),"Test backend has separate settings");
        UserConfig.getInstance(0).test=false;
        var send=new TLRPC.TL_messages_sendMessage(); send.peer=user(8);
        int[] callbacks={0};
        var prepared=UnigramGhostRequests.intercept(0,send,(reply,error)->callbacks[0]++,null);
        check(prepared.response==null,"Sending a message remains native");
        prepared.completion.run(new TLGen_Updates_updates(),null); AndroidUtilities.flush(); MessagesStorage.finish();
        check(callbacks[0]==1 && ConnectionsManager.sent.stream().anyMatch(r->r instanceof TLMethod_messages_readHistory),"Success preserves callback and grants one read");
        var allowedRead=ConnectionsManager.sent.stream().filter(r->r instanceof TLMethod_messages_readHistory).findFirst().orElseThrow();
        var acknowledged=new TLGen_messages_AffectedMessages(); acknowledged.pts=5; acknowledged.pts_count=1;
        ConnectionsManager.callbacks.get(allowedRead).run(acknowledged,null);
        var refresh=ConnectionsManager.sent.stream().filter(r->r instanceof TLMethod_messages_getPeerDialogs).findFirst().orElseThrow();
        var receipt=new TLGen_messages_PeerDialogs();
        var dialog=new TLGen_Dialog_dialog(); dialog.peer=new TLGen_Peer_peerUser(); dialog.peer.user_id=8;
        dialog.read_inbox_max_id=99; dialog.unread_count=2; receipt.dialogs.add(dialog);
        ConnectionsManager.callbacks.get(refresh).run(receipt,null);
        check(MessagesController.getInstance(0).differences==1
                && MessagesController.getInstance(0).receipts.get(0) instanceof TLGen_Update_updateReadHistoryInbox,
                "Confirmed after-send reads update counters through the native server-update path");
        check(UnigramGhostRequests.intercept(0,read(8),null,null).response!=null,"Read permit cannot leak into subsequent reads");
        ConnectionsManager.sent.clear();
        var error=new TLRPC.TL_error(); error.code=400;
        prepared.completion.run(null,error); AndroidUtilities.flush();
        check(ConnectionsManager.sent.isEmpty() && MessagesStorage.pending==null,"Failed send does not disclose read or status");
        send.flags=TLObject.FLAG_10;
        var scheduled=UnigramGhostRequests.intercept(0,send,(reply,e)->{},null);
        scheduled.completion.run(new TLGen_Updates_updates(),null); AndroidUtilities.flush();
        check(MessagesStorage.pending==null,"Scheduled send does not read now");
        send.flags=0;
        var beforeLogout=UnigramGhostRequests.intercept(0,send,(reply,e)->{},null);
        UserConfig.getInstance(0).user=43;
        beforeLogout.completion.run(new TLGen_Updates_updates(),null); AndroidUtilities.flush();
        check(ConnectionsManager.sent.isEmpty() && MessagesStorage.pending==null,"Late completion after slot reuse has no effects");
        UserConfig.getInstance(0).user=42;
        var withoutCallback=UnigramGhostRequests.intercept(0,send,null,null);
        withoutCallback.completion.run(new TLGen_Updates_updates(),null); AndroidUtilities.flush();
        check(MessagesController.getInstance(0).updates==1 && KeepAliveJob.finished==1,"Default send still processes Telegram updates");
        UserConfig.getInstance(0).user=43; MessagesStorage.finish();
        check(ConnectionsManager.sent.isEmpty(),"Delayed storage result cannot send a read under another account");
        UserConfig.getInstance(0).user=42;
        var memory=(android.content.Context.Memory)UnigramGhostSettings.preferences();
        memory.writable=false;
        check(!UnigramGhostSettings.set(0,off) && UnigramGhostSettings.get(0).active(),"Failed commit keeps prior state");
        memory.writable=true;
        memory.values.put(UnigramGhostSettings.key(UnigramSettingsTransfer.account(0)),"invalid");
        check(UnigramGhostSettings.get(0).active() && !UnigramGhostSettings.get(0).readAfterSend,"Malformed storage cannot disclose presence/read");
        System.out.println("PASS: Android actual TL requests/replies, chat exceptions, callbacks, scheduling, account lifetime and storage: "+checks+" assertions");
    }
}

package org.unigram.android.settings;

import org.unigram.shared.contracts.UnigramGhostMode;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.KeepAliveJob;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.RequestDelegate;
import org.telegram.tgnet.RequestDelegateTimestamp;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.Vector;
import org.telegram.tgnet.TLEnumObject;
import org.telegram.tlgen.*;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

public final class UnigramGhostRequests {
    private static final Map<TLObject, UnigramSettingsFile.Account> AUTHORIZED_READS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<TLObject, ReadPeer> READ_PEERS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final int OFFLINE_DELAY_MS = 1000;
    private UnigramGhostRequests() {}

    private static final class ReadPeer {
        final UnigramSettingsFile.Account account;
        final String peer;
        ReadPeer(UnigramSettingsFile.Account account, String peer) { this.account = account; this.peer = peer; }
    }
    public static void bindReadPeer(int slot, org.telegram.tgnet.TLMethod<?> request, long dialog) {
        try { READ_PEERS.put(request, new ReadPeer(UnigramSettingsTransfer.account(slot), dialogPeer(slot, dialog))); }
        catch (java.io.IOException unavailable) { }
    }

    private static boolean relevant(org.telegram.tgnet.TLMethod<?> request) {
        return request instanceof TLMethod_account_updateStatus || request instanceof TLMethod_messages_setTyping
                || request instanceof TLMethod_messages_setEncryptedTyping || request instanceof TLMethod_stories_readStories
                || request instanceof TLMethod_stories_incrementStoryViews || request instanceof TLMethod_messages_getMessagesViews
                || request instanceof TLMethod_messages_readHistory || request instanceof TLMethod_messages_readMessageContents
                || request instanceof TLMethod_messages_readDiscussion || request instanceof TLMethod_messages_readEncryptedHistory
                || request instanceof TLMethod_channels_readHistory || request instanceof TLMethod_channels_readMessageContents
                || sentPeer(request) != null;
    }
    private static TLGen_InputPeer sentPeer(org.telegram.tgnet.TLMethod<?> request) {
        if (request instanceof TLRPC.TL_messages_sendMessage) {
            TLRPC.TL_messages_sendMessage send = (TLRPC.TL_messages_sendMessage)request;
            return (send.flags & TLObject.FLAG_10) == 0 ? send.peer : null;
        }
        if (request instanceof TLRPC.TL_messages_sendMedia) {
            TLRPC.TL_messages_sendMedia send = (TLRPC.TL_messages_sendMedia)request;
            return (send.flags & TLObject.FLAG_10) == 0 ? send.peer : null;
        }
        if (request instanceof TLMethod_messages_sendMultiMedia) {
            TLMethod_messages_sendMultiMedia send = (TLMethod_messages_sendMultiMedia)request;
            return (send.flags & TLObject.FLAG_10) == 0 ? send.peer : null;
        }
        if (request instanceof TLMethod_messages_sendInlineBotResult) {
            TLMethod_messages_sendInlineBotResult send = (TLMethod_messages_sendInlineBotResult)request;
            return (send.flags & TLObject.FLAG_10) == 0 ? send.peer : null;
        }
        return null;
    }

    public static String peer(TLGen_InputPeer peer, long self) {
        if (peer == null) return "";
        if (peer instanceof TLGen_InputPeer_inputPeerSelf) return "user:" + self;
        return peer.user_id != 0 ? "user:" + peer.user_id : peer.chat_id != 0
                ? "chat:" + peer.chat_id : peer.channel_id != 0 ? "channel:" + peer.channel_id : "";
    }
    private static String channel(TLGen_InputChannel peer) { return peer == null || peer.channel_id == 0 ? "" : "channel:" + peer.channel_id; }
    private static String secret(TLGen_InputEncryptedChat peer) { return peer == null ? "" : "secret:" + peer.chat_id; }

    public static String dialogPeer(int slot, long dialog) {
        if (DialogObject.isEncryptedDialog(dialog)) return "secret:" + DialogObject.getEncryptedChatId(dialog);
        if (dialog > 0) return "user:" + dialog;
        TLGen_Chat chat = MessagesController.getInstance(slot).getChat(-dialog);
        return (ChatObject.isChannel(chat) ? "channel:" : "chat:") + -dialog;
    }
    public static boolean keepUnread(int slot, long dialog) {
        return UnigramGhostSettings.get(slot).blocksRead(dialogPeer(slot, dialog));
    }
    public static String peerTitle(int slot, String peer) {
        if (!UnigramGhostMode.validPeer(peer)) return UnigramGhostSettings.label("Чат", "Chat");
        long id = Long.parseLong(peer.substring(peer.indexOf(':') + 1));
        MessagesController controller = MessagesController.getInstance(slot);
        if (peer.startsWith("user:")) {
            TLGen_User user = controller.getUser(id);
            if (user != null) return org.telegram.messenger.UserObject.getUserName(user);
        } else if (!peer.startsWith("secret:")) {
            TLGen_Chat chat = controller.getChat(id);
            if (chat != null) return chat.title;
        }
        return UnigramGhostSettings.label("Чат ", "Chat ") + id;
    }

    public static TLObject prepare(UnigramGhostMode.Config config, org.telegram.tgnet.TLMethod<?> request, long self, boolean authorized) {
        return prepare(config, request, self, authorized, "");
    }
    public static TLObject prepare(UnigramGhostMode.Config config, org.telegram.tgnet.TLMethod<?> request, long self, boolean authorized, String readPeer) {
        String peer = readPeer;
        if (request instanceof TLMethod_account_updateStatus) {
            if (config.hides(UnigramGhostMode.ONLINE)) ((TLMethod_account_updateStatus)request).offline = true;
            return null;
        }
        if (request instanceof TLMethod_messages_setTyping) peer = peer(((TLMethod_messages_setTyping)request).peer, self);
        else if (request instanceof TLMethod_messages_setEncryptedTyping) peer = secret(((TLMethod_messages_setEncryptedTyping)request).peer);
        if (request instanceof TLMethod_messages_setTyping || request instanceof TLMethod_messages_setEncryptedTyping) {
            return config.blocksTyping(peer) ? new TLEnumObject<>(TLGen_Bool.boolTrue) : null;
        }
        if (request instanceof TLMethod_stories_readStories) {
            peer = peer(((TLMethod_stories_readStories)request).peer, self);
            return config.blocksStories(peer) ? new Vector<Vector.Int>(Vector.Int::TLDeserialize) : null;
        }
        if (request instanceof TLMethod_stories_incrementStoryViews) {
            peer = peer(((TLMethod_stories_incrementStoryViews)request).peer, self);
            return config.blocksStories(peer) ? new TLEnumObject<>(TLGen_Bool.boolTrue) : null;
        }
        if (request instanceof TLMethod_messages_getMessagesViews) {
            TLMethod_messages_getMessagesViews views = (TLMethod_messages_getMessagesViews)request;
            if (config.blocksRead(peer(views.peer, self))) views.increment = false;
            return null;
        }
        if (authorized) return null;
        boolean affected = request instanceof TLMethod_messages_readHistory || request instanceof TLMethod_messages_readMessageContents;
        boolean read = affected || request instanceof TLMethod_messages_readDiscussion
                || request instanceof TLMethod_messages_readEncryptedHistory || request instanceof TLMethod_channels_readHistory
                || request instanceof TLMethod_channels_readMessageContents;
        if (!read) return null;
        if (request instanceof TLMethod_messages_readHistory) peer = peer(((TLMethod_messages_readHistory)request).peer, self);
        else if (request instanceof TLMethod_messages_readDiscussion) peer = peer(((TLMethod_messages_readDiscussion)request).peer, self);
        else if (request instanceof TLMethod_messages_readEncryptedHistory) peer = secret(((TLMethod_messages_readEncryptedHistory)request).peer);
        else if (request instanceof TLMethod_channels_readHistory) peer = channel(((TLMethod_channels_readHistory)request).channel);
        else if (request instanceof TLMethod_channels_readMessageContents) peer = channel(((TLMethod_channels_readMessageContents)request).channel);
        if (!config.blocksRead(peer)) return null;
        if (!affected) return new TLEnumObject<>(TLGen_Bool.boolTrue);
        TLGen_messages_AffectedMessages response = new TLGen_messages_AffectedMessages();
        response.pts = -1;
        response.pts_count = 0;
        return response;
    }

    public static final class Intercept {
        public final TLObject response;
        public final RequestDelegate completion;
        public final RequestDelegateTimestamp timestampCompletion;
        Intercept(TLObject response, RequestDelegate completion, RequestDelegateTimestamp timestampCompletion) {
            this.response = response; this.completion = completion; this.timestampCompletion = timestampCompletion;
        }
    }
    public static Intercept intercept(int slot, org.telegram.tgnet.TLMethod<?> request, RequestDelegate completion, RequestDelegateTimestamp timestamp) {
        if (!relevant(request)) return new Intercept(null, completion, timestamp);
        UnigramSettingsFile.Account permit = AUTHORIZED_READS.remove(request);
        ReadPeer context = READ_PEERS.remove(request);
        if (permit != null && !current(slot, permit)) {
            return new Intercept(prepare(UnigramGhostMode.Config.hidden(), request, permit.userId, false), completion, timestamp);
        }
        if (!UserConfig.getInstance(slot).isClientActivated()) return new Intercept(null, completion, timestamp);
        UnigramSettingsFile.Account account;
        try { account = UnigramSettingsTransfer.account(slot); }
        catch (java.io.IOException unavailable) { return new Intercept(null, completion, timestamp); }
        UnigramGhostMode.Config config = UnigramGhostSettings.get(slot);
        TLObject response = prepare(config, request, account.userId, permit != null && permit.matches(account),
                context != null && context.account.matches(account) ? context.peer : "");
        TLGen_InputPeer sentPeer = sentPeer(request);
        if (sentPeer == null || (!config.readsAfterSend(peer(sentPeer, account.userId))
                && !config.offlineAfterSend(peer(sentPeer, account.userId)))) return new Intercept(response, completion, timestamp);
        RequestDelegate wrapped = completion == null ? null : (reply, error) -> {
            try { completion.run(reply, error); }
            finally { if (error == null && reply != null) afterSend(slot, account, sentPeer); }
        };
        RequestDelegateTimestamp timed = timestamp == null ? null : (reply, error, time) -> {
            try { timestamp.run(reply, error, time); }
            finally { if (error == null && reply != null) afterSend(slot, account, sentPeer); }
        };
        if (completion == null && timestamp == null) wrapped = (reply, error) -> {
            if (reply instanceof TLGen_Updates) {
                KeepAliveJob.finishJob();
                MessagesController.getInstance(slot).processUpdates((TLGen_Updates)reply, false);
            }
            if (error == null && reply != null) afterSend(slot, account, sentPeer);
        };
        return new Intercept(response, wrapped, timed);
    }

    public interface LocalCompletion { void complete(NativeByteBuffer response); }
    public static void reply(TLObject response, LocalCompletion completion) {
        NativeByteBuffer buffer = null;
        try {
            buffer = new NativeByteBuffer(response.getObjectSize());
            response.serializeToStream(buffer);
            completion.complete(buffer);
        } catch (Exception unavailable) { FileLog.e(unavailable); }
        finally { if (buffer != null) buffer.reuse(); response.freeResources(); }
    }
    private static boolean current(int slot, UnigramSettingsFile.Account account) {
        try { return UserConfig.getInstance(slot).isClientActivated() && account.matches(UnigramSettingsTransfer.account(slot)); }
        catch (java.io.IOException unavailable) { return false; }
    }
    public static void updatePresence(int slot, UnigramSettingsFile.Account account) {
        AndroidUtilities.runOnUIThread(() -> {
            if (!current(slot, account)) return;
            TLMethod_account_updateStatus request = new TLMethod_account_updateStatus();
            request.offline = ApplicationLoader.mainInterfacePaused || UnigramGhostSettings.get(slot).hides(UnigramGhostMode.ONLINE);
            ConnectionsManager.getInstance(slot).sendRequest(request, (response, error) -> { });
        });
    }
    private static void afterSend(int slot, UnigramSettingsFile.Account account, TLGen_InputPeer input) {
        AndroidUtilities.runOnUIThread(() -> {
            if (!current(slot, account)) return;
            String peer = peer(input, account.userId);
            UnigramGhostMode.Config config = UnigramGhostSettings.get(slot);
            if (config.readsAfterSend(peer)) {
                long dialog = input instanceof TLGen_InputPeer_inputPeerSelf ? account.userId : input.user_id != 0
                        ? input.user_id : input.chat_id != 0 ? -input.chat_id : -input.channel_id;
                MessagesStorage.getInstance(slot).getDialogMaxMessageId(dialog, maxId -> {
                    if (maxId <= 0 || !current(slot, account) || !UnigramGhostSettings.get(slot).readsAfterSend(peer)) return;
                    org.telegram.tgnet.TLMethod<?> request;
                    if (input.channel_id != 0) {
                        TLMethod_channels_readHistory read = new TLMethod_channels_readHistory();
                        read.channel = MessagesController.getInputChannel(input); read.max_id = maxId; request = read;
                    } else {
                        TLMethod_messages_readHistory read = new TLMethod_messages_readHistory();
                        read.peer = input; read.max_id = maxId; request = read;
                    }
                    AUTHORIZED_READS.put(request, account);
                    ConnectionsManager.getInstance(slot).sendRequest(request, (response, error) -> {
                        if (error != null || response == null || !current(slot, account)) return;
                        if (response instanceof TLGen_messages_AffectedMessages) {
                            TLGen_messages_AffectedMessages affected = (TLGen_messages_AffectedMessages)response;
                            MessagesController.getInstance(slot).processNewDifferenceParams(-1, affected.pts, -1, affected.pts_count);
                        }
                        refreshReadReceipt(slot, account, input);
                    });
                });
            }
            if (config.offlineAfterSend(peer)) AndroidUtilities.runOnUIThread(() -> {
                if (!current(slot, account) || !UnigramGhostSettings.get(slot).offlineAfterSend(peer)) return;
                TLMethod_account_updateStatus request = new TLMethod_account_updateStatus(); request.offline = true;
                ConnectionsManager.getInstance(slot).sendRequest(request, (response, error) -> { });
            }, OFFLINE_DELAY_MS);
        });
    }
    private static void refreshReadReceipt(int slot, UnigramSettingsFile.Account account, TLGen_InputPeer input) {
        if (!current(slot, account)) return;
        TLMethod_messages_getPeerDialogs request = new TLMethod_messages_getPeerDialogs();
        TLGen_InputDialogPeer_inputDialogPeer target = new TLGen_InputDialogPeer_inputDialogPeer();
        target.peer = input;
        request.peers.add(target);
        ConnectionsManager.getInstance(slot).sendRequest(request, (response, error) -> {
            if (error != null || !current(slot, account) || !(response instanceof TLGen_messages_PeerDialogs)) return;
            TLGen_messages_PeerDialogs received = (TLGen_messages_PeerDialogs) response;
            java.util.ArrayList<TLGen_Update> updates = new java.util.ArrayList<>();
            for (TLGen_Dialog dialog : received.dialogs) {
                if (dialog.peer.channel_id != 0) {
                    TLGen_Update_updateReadChannelInbox update = new TLGen_Update_updateReadChannelInbox();
                    update.channel_id = dialog.peer.channel_id;
                    update.max_id = dialog.read_inbox_max_id;
                    update.still_unread_count = dialog.unread_count;
                    updates.add(update);
                } else {
                    TLGen_Update_updateReadHistoryInbox update = new TLGen_Update_updateReadHistoryInbox();
                    update.peer = dialog.peer;
                    update.max_id = dialog.read_inbox_max_id;
                    update.still_unread_count = dialog.unread_count;
                    updates.add(update);
                }
            }
            MessagesController.getInstance(slot).processUpdateArray(updates, received.users, received.chats, false, 0);
        });
    }
}

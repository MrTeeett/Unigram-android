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
import org.telegram.tgnet.tl.TL_account;
import org.telegram.tgnet.tl.TL_stories;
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
    public static void bindReadPeer(int slot, TLObject request, long dialog) {
        try { READ_PEERS.put(request, new ReadPeer(UnigramSettingsTransfer.account(slot), dialogPeer(slot, dialog))); }
        catch (java.io.IOException unavailable) { }
    }

    private static boolean relevant(TLObject request) {
        return request instanceof TL_account.updateStatus || request instanceof TLRPC.TL_messages_setTyping
                || request instanceof TLRPC.TL_messages_setEncryptedTyping || request instanceof TL_stories.TL_stories_readStories
                || request instanceof TL_stories.TL_stories_incrementStoryViews || request instanceof TLRPC.TL_messages_getMessagesViews
                || request instanceof TLRPC.TL_messages_readHistory || request instanceof TLRPC.TL_messages_readMessageContents
                || request instanceof TLRPC.TL_messages_readDiscussion || request instanceof TLRPC.TL_messages_readEncryptedHistory
                || request instanceof TLRPC.TL_channels_readHistory || request instanceof TLRPC.TL_channels_readMessageContents
                || sentPeer(request) != null;
    }
    private static TLRPC.InputPeer sentPeer(TLObject request) {
        if (request instanceof TLRPC.TL_messages_sendMessage) {
            TLRPC.TL_messages_sendMessage send = (TLRPC.TL_messages_sendMessage)request;
            return (send.flags & TLObject.FLAG_10) == 0 ? send.peer : null;
        }
        if (request instanceof TLRPC.TL_messages_sendMedia) {
            TLRPC.TL_messages_sendMedia send = (TLRPC.TL_messages_sendMedia)request;
            return (send.flags & TLObject.FLAG_10) == 0 ? send.peer : null;
        }
        if (request instanceof TLRPC.TL_messages_sendMultiMedia) {
            TLRPC.TL_messages_sendMultiMedia send = (TLRPC.TL_messages_sendMultiMedia)request;
            return (send.flags & TLObject.FLAG_10) == 0 ? send.peer : null;
        }
        if (request instanceof TLRPC.TL_messages_sendInlineBotResult) {
            TLRPC.TL_messages_sendInlineBotResult send = (TLRPC.TL_messages_sendInlineBotResult)request;
            return (send.flags & TLObject.FLAG_10) == 0 ? send.peer : null;
        }
        return null;
    }

    public static String peer(TLRPC.InputPeer peer, long self) {
        if (peer == null) return "";
        if (peer instanceof TLRPC.TL_inputPeerSelf) return "user:" + self;
        return peer.user_id != 0 ? "user:" + peer.user_id : peer.chat_id != 0
                ? "chat:" + peer.chat_id : peer.channel_id != 0 ? "channel:" + peer.channel_id : "";
    }
    private static String channel(TLRPC.InputChannel peer) { return peer == null || peer.channel_id == 0 ? "" : "channel:" + peer.channel_id; }
    private static String secret(TLRPC.TL_inputEncryptedChat peer) { return peer == null ? "" : "secret:" + peer.chat_id; }

    public static String dialogPeer(int slot, long dialog) {
        if (DialogObject.isEncryptedDialog(dialog)) return "secret:" + DialogObject.getEncryptedChatId(dialog);
        if (dialog > 0) return "user:" + dialog;
        TLRPC.Chat chat = MessagesController.getInstance(slot).getChat(-dialog);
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
            TLRPC.User user = controller.getUser(id);
            if (user != null) return org.telegram.messenger.UserObject.getUserName(user);
        } else if (!peer.startsWith("secret:")) {
            TLRPC.Chat chat = controller.getChat(id);
            if (chat != null) return chat.title;
        }
        return UnigramGhostSettings.label("Чат ", "Chat ") + id;
    }

    public static TLObject prepare(UnigramGhostMode.Config config, TLObject request, long self, boolean authorized) {
        return prepare(config, request, self, authorized, "");
    }
    public static TLObject prepare(UnigramGhostMode.Config config, TLObject request, long self, boolean authorized, String readPeer) {
        String peer = readPeer;
        if (request instanceof TL_account.updateStatus) {
            if (config.hides(UnigramGhostMode.ONLINE)) ((TL_account.updateStatus)request).offline = true;
            return null;
        }
        if (request instanceof TLRPC.TL_messages_setTyping) peer = peer(((TLRPC.TL_messages_setTyping)request).peer, self);
        else if (request instanceof TLRPC.TL_messages_setEncryptedTyping) peer = secret(((TLRPC.TL_messages_setEncryptedTyping)request).peer);
        if (request instanceof TLRPC.TL_messages_setTyping || request instanceof TLRPC.TL_messages_setEncryptedTyping) {
            return config.blocksTyping(peer) ? new TLRPC.TL_boolTrue() : null;
        }
        if (request instanceof TL_stories.TL_stories_readStories) {
            peer = peer(((TL_stories.TL_stories_readStories)request).peer, self);
            return config.blocksStories(peer) ? new Vector<Vector.Int>(Vector.Int::TLDeserialize) : null;
        }
        if (request instanceof TL_stories.TL_stories_incrementStoryViews) {
            peer = peer(((TL_stories.TL_stories_incrementStoryViews)request).peer, self);
            return config.blocksStories(peer) ? new TLRPC.TL_boolTrue() : null;
        }
        if (request instanceof TLRPC.TL_messages_getMessagesViews) {
            TLRPC.TL_messages_getMessagesViews views = (TLRPC.TL_messages_getMessagesViews)request;
            if (config.blocksRead(peer(views.peer, self))) views.increment = false;
            return null;
        }
        if (authorized) return null;
        boolean affected = request instanceof TLRPC.TL_messages_readHistory || request instanceof TLRPC.TL_messages_readMessageContents;
        boolean read = affected || request instanceof TLRPC.TL_messages_readDiscussion
                || request instanceof TLRPC.TL_messages_readEncryptedHistory || request instanceof TLRPC.TL_channels_readHistory
                || request instanceof TLRPC.TL_channels_readMessageContents;
        if (!read) return null;
        if (request instanceof TLRPC.TL_messages_readHistory) peer = peer(((TLRPC.TL_messages_readHistory)request).peer, self);
        else if (request instanceof TLRPC.TL_messages_readDiscussion) peer = peer(((TLRPC.TL_messages_readDiscussion)request).peer, self);
        else if (request instanceof TLRPC.TL_messages_readEncryptedHistory) peer = secret(((TLRPC.TL_messages_readEncryptedHistory)request).peer);
        else if (request instanceof TLRPC.TL_channels_readHistory) peer = channel(((TLRPC.TL_channels_readHistory)request).channel);
        else if (request instanceof TLRPC.TL_channels_readMessageContents) peer = channel(((TLRPC.TL_channels_readMessageContents)request).channel);
        if (!config.blocksRead(peer)) return null;
        if (!affected) return new TLRPC.TL_boolTrue();
        TLRPC.TL_messages_affectedMessages response = new TLRPC.TL_messages_affectedMessages();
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
    public static Intercept intercept(int slot, TLObject request, RequestDelegate completion, RequestDelegateTimestamp timestamp) {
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
        TLRPC.InputPeer sentPeer = sentPeer(request);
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
            if (reply instanceof TLRPC.Updates) {
                KeepAliveJob.finishJob();
                MessagesController.getInstance(slot).processUpdates((TLRPC.Updates)reply, false);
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
            TL_account.updateStatus request = new TL_account.updateStatus();
            request.offline = ApplicationLoader.mainInterfacePaused || UnigramGhostSettings.get(slot).hides(UnigramGhostMode.ONLINE);
            ConnectionsManager.getInstance(slot).sendRequest(request, (response, error) -> { });
        });
    }
    private static void afterSend(int slot, UnigramSettingsFile.Account account, TLRPC.InputPeer input) {
        AndroidUtilities.runOnUIThread(() -> {
            if (!current(slot, account)) return;
            String peer = peer(input, account.userId);
            UnigramGhostMode.Config config = UnigramGhostSettings.get(slot);
            if (config.readsAfterSend(peer)) {
                long dialog = input instanceof TLRPC.TL_inputPeerSelf ? account.userId : input.user_id != 0
                        ? input.user_id : input.chat_id != 0 ? -input.chat_id : -input.channel_id;
                MessagesStorage.getInstance(slot).getDialogMaxMessageId(dialog, maxId -> {
                    if (maxId <= 0 || !current(slot, account) || !UnigramGhostSettings.get(slot).readsAfterSend(peer)) return;
                    TLObject request;
                    if (input.channel_id != 0) {
                        TLRPC.TL_channels_readHistory read = new TLRPC.TL_channels_readHistory();
                        read.channel = MessagesController.getInputChannel(input); read.max_id = maxId; request = read;
                    } else {
                        TLRPC.TL_messages_readHistory read = new TLRPC.TL_messages_readHistory();
                        read.peer = input; read.max_id = maxId; request = read;
                    }
                    AUTHORIZED_READS.put(request, account);
                    ConnectionsManager.getInstance(slot).sendRequest(request, (response, error) -> {
                        if (error != null || response == null || !current(slot, account)) return;
                        if (response instanceof TLRPC.TL_messages_affectedMessages) {
                            TLRPC.TL_messages_affectedMessages affected = (TLRPC.TL_messages_affectedMessages)response;
                            MessagesController.getInstance(slot).processNewDifferenceParams(-1, affected.pts, -1, affected.pts_count);
                        }
                        refreshReadReceipt(slot, account, input);
                    });
                });
            }
            if (config.offlineAfterSend(peer)) AndroidUtilities.runOnUIThread(() -> {
                if (!current(slot, account) || !UnigramGhostSettings.get(slot).offlineAfterSend(peer)) return;
                TL_account.updateStatus request = new TL_account.updateStatus(); request.offline = true;
                ConnectionsManager.getInstance(slot).sendRequest(request, (response, error) -> { });
            }, OFFLINE_DELAY_MS);
        });
    }
    private static void refreshReadReceipt(int slot, UnigramSettingsFile.Account account, TLRPC.InputPeer input) {
        if (!current(slot, account)) return;
        TLRPC.TL_messages_getPeerDialogs request = new TLRPC.TL_messages_getPeerDialogs();
        TLRPC.TL_inputDialogPeer target = new TLRPC.TL_inputDialogPeer();
        target.peer = input;
        request.peers.add(target);
        ConnectionsManager.getInstance(slot).sendRequest(request, (response, error) -> {
            if (error != null || !current(slot, account) || !(response instanceof TLRPC.TL_messages_peerDialogs)) return;
            TLRPC.TL_messages_peerDialogs received = (TLRPC.TL_messages_peerDialogs) response;
            java.util.ArrayList<TLRPC.Update> updates = new java.util.ArrayList<>();
            for (TLRPC.Dialog dialog : received.dialogs) {
                if (dialog.peer.channel_id != 0) {
                    org.telegram.tgnet.tl.TL_update.TL_updateReadChannelInbox update = new org.telegram.tgnet.tl.TL_update.TL_updateReadChannelInbox();
                    update.channel_id = dialog.peer.channel_id;
                    update.max_id = dialog.read_inbox_max_id;
                    update.still_unread_count = dialog.unread_count;
                    updates.add(update);
                } else {
                    org.telegram.tgnet.tl.TL_update.TL_updateReadHistoryInbox update = new org.telegram.tgnet.tl.TL_update.TL_updateReadHistoryInbox();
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

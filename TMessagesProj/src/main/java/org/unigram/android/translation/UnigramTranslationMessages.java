package org.unigram.android.translation;

import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import java.util.ArrayList;
import java.util.WeakHashMap;
import java.util.Arrays;

/** Loaded messages only; no persistent message-content cache. */
public final class UnigramTranslationMessages {
    private static final WeakHashMap<MessageObject, Boolean> messages = new WeakHashMap<>();

    public static void track(MessageObject message) {
        synchronized (messages) { messages.put(message, true); }
    }

    public static void invalidateAll() {
        final ArrayList<MessageObject> loaded;
        synchronized (messages) { loaded = new ArrayList<>(messages.keySet()); }
        for (MessageObject message : loaded) {
            if (message == null) continue;
            MessagesController.getInstance(message.currentAccount).getTranslateController().invalidateTranslation(message);
        }
    }

    public static void preservePoll(TLRPC.TL_messageMediaPoll media, TLGen_Poll poll) {
        if (media.poll == null) return;
        if (media.poll.question.text.equals(poll.question.text)) poll.translatedQuestion = media.poll.translatedQuestion;
        for (TLRPC.PollAnswer answer : poll.answers) {
            for (TLRPC.PollAnswer previous : media.poll.answers) {
                if (Arrays.equals(answer.option, previous.option) && answer.text.text.equals(previous.text.text)) {
                    answer.translatedText = previous.translatedText;
                    break;
                }
            }
        }
    }

    private UnigramTranslationMessages() { }
}

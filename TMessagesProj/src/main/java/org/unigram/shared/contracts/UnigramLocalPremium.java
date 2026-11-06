package org.unigram.shared.contracts;

public final class UnigramLocalPremium {
    public static final String FIELD_ID = "premium.State";
    public static final int BADGE = 1, STATUS = 2, COLORS = 4, ANIMATED_AVATARS = 8;
    public static final int EDITOR = 16, AI_EDITOR = 32, HIDE_SPONSORED = 64, AUTO_CONVERT = 128;
    public static final int ALL = 255, DEFAULT_FLAGS = 63, MAX_BYTES = 256;

    private UnigramLocalPremium() {}

    public static final class Config {
        public final boolean enabled;
        public final int flags, until, nameColor, profileColor;
        public final long emojiId, replyEmojiId, profileEmojiId;

        public Config(boolean enabled, int flags, long emojiId, int until,
                int nameColor, int profileColor, long replyEmojiId, long profileEmojiId) {
            if (flags < 0 || flags > ALL || emojiId < 0 || until < 0
                    || nameColor < -1 || nameColor > 63 || profileColor < -1 || profileColor > 63
                    || replyEmojiId < 0 || profileEmojiId < 0 || (emojiId == 0 && until != 0)) throw invalid();
            this.enabled = enabled;
            this.flags = flags;
            this.emojiId = emojiId;
            this.until = until;
            this.nameColor = nameColor;
            this.profileColor = profileColor;
            this.replyEmojiId = replyEmojiId;
            this.profileEmojiId = profileEmojiId;
        }

        public static Config defaults() { return new Config(false, DEFAULT_FLAGS, 0, 0, -1, -1, 0, 0); }
        public boolean has(int flag) { return (flags & flag) != 0 && ((flag & (EDITOR | AI_EDITOR | AUTO_CONVERT)) != 0 || enabled); }
        public boolean autoConvert(boolean premium) { return !premium && has(EDITOR) && has(AUTO_CONVERT); }
        public long status(long now) { return has(STATUS) && (until == 0 || until > now) ? emojiId : 0; }
        public Config enabled(boolean value) { return new Config(value, flags, emojiId, until, nameColor, profileColor, replyEmojiId, profileEmojiId); }
        public Config option(int flag, boolean value) {
            if (flag <= 0 || (flag & (flag - 1)) != 0 || (flag & ALL) == 0) throw invalid();
            return new Config(enabled, value ? flags | flag : flags & ~flag, emojiId, until, nameColor, profileColor, replyEmojiId, profileEmojiId);
        }
        public Config status(long document, int expires) { return new Config(enabled, flags, document, expires, nameColor, profileColor, replyEmojiId, profileEmojiId); }
        public Config colors(int name, int profile, long replyEmoji, long profileEmoji) {
            return new Config(enabled, flags, emojiId, until, name, profile, replyEmoji, profileEmoji);
        }
        public String serialize() {
            if (!enabled && flags == DEFAULT_FLAGS && emojiId == 0 && until == 0 && nameColor == -1
                    && profileColor == -1 && replyEmojiId == 0 && profileEmojiId == 0) return "";
            return "1|" + (enabled ? "1" : "0") + "|" + flags + "|" + emojiId + "|" + until
                    + "|" + nameColor + "|" + profileColor + "|" + replyEmojiId + "|" + profileEmojiId;
        }
    }

    public static Config parse(String value) {
        if (value == null || value.length() > MAX_BYTES) throw invalid();
        if (value.isEmpty()) return Config.defaults();
        String[] parts = value.split("\\|", -1);
        if (parts.length != 9 || !parts[0].equals("1") || !parts[1].matches("[01]")) throw invalid();
        try {
            Config result = new Config(parts[1].equals("1"), Integer.parseInt(parts[2]),
                    Long.parseLong(parts[3]), Integer.parseInt(parts[4]), Integer.parseInt(parts[5]),
                    Integer.parseInt(parts[6]), Long.parseLong(parts[7]), Long.parseLong(parts[8]));
            if (!result.serialize().equals(value)) throw invalid();
            return result;
        } catch (NumberFormatException malformed) { throw invalid(); }
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid local Premium state"); }
}

package org.unigram.shared.contracts;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

public final class UnigramGhostMode {
    public static final String FIELD_ID = "ghost.State";
    public static final int READ = 1, STORIES = 2, ONLINE = 4, TYPING = 8, AUTO_OFFLINE = 16;
    public static final int ALL = 31;
    public static final int MAX_EXCEPTIONS = 256, MAX_BYTES = 8192;
    public static final long MAX_PEER_ID = 0xffffffffffffL;

    private UnigramGhostMode() {}

    public static boolean validPeer(String peer) {
        if (peer == null || !peer.matches("(user|chat|channel|secret):[1-9][0-9]{0,18}")) return false;
        try { long id = Long.parseLong(peer.substring(peer.indexOf(':') + 1)); return id > 0 && id <= MAX_PEER_ID; }
        catch (NumberFormatException invalid) { return false; }
    }

    public static final class Config {
        public final int mask, locked;
        public final boolean readAfterSend;
        public final Map<String, Integer> exceptions;

        public Config(int mask, int locked, boolean readAfterSend, Map<String, Integer> exceptions) {
            if (mask < 0 || mask > ALL || locked < 0 || locked >= ALL
                    || exceptions == null || exceptions.size() > MAX_EXCEPTIONS) throw invalid();
            TreeMap<String, Integer> copy = new TreeMap<>();
            for (Map.Entry<String, Integer> entry : exceptions.entrySet()) {
                if (!validPeer(entry.getKey()) || entry.getValue() == null
                        || entry.getValue() < 1 || entry.getValue() > 3) throw invalid();
                copy.put(entry.getKey(), entry.getValue());
            }
            this.mask = mask;
            this.locked = locked;
            this.readAfterSend = readAfterSend;
            this.exceptions = Collections.unmodifiableMap(copy);
            if (serialize().length() > MAX_BYTES) throw invalid();
        }

        public static Config defaults() { return new Config(0, 0, true, Collections.emptyMap()); }
        public static Config hidden() { return new Config(ALL, 0, true, Collections.emptyMap()); }
        public boolean active() { return (mask | locked) == ALL; }
        public boolean hides(int flag) { return (mask & flag) != 0; }
        public boolean excludes(String peer, boolean typing) {
            return (exceptions.getOrDefault(peer, 0) & (typing ? 2 : 1)) != 0;
        }
        public boolean blocksRead(String peer) { return hides(READ) && !excludes(peer, false); }
        public boolean blocksStories(String peer) { return hides(STORIES) && !excludes(peer, false); }
        public boolean blocksTyping(String peer) { return hides(TYPING) && !excludes(peer, true); }
        public boolean offlineAfterSend(String peer) { return hides(AUTO_OFFLINE) && !excludes(peer, true); }
        public boolean readsAfterSend(String peer) { return readAfterSend && blocksRead(peer); }

        public Config toggle(boolean enabled) {
            return new Config((mask & locked) | (enabled ? ALL & ~locked : 0), locked, readAfterSend, exceptions);
        }
        public Config option(int flag, boolean enabled) {
            if (flag <= 0 || (flag & (flag - 1)) != 0 || (flag & ALL) == 0 || (flag & locked) != 0) throw invalid();
            return new Config(enabled ? mask | flag : mask & ~flag, locked, readAfterSend, exceptions);
        }
        public Config lock(int flag) {
            if (flag <= 0 || (flag & (flag - 1)) != 0 || (flag & ALL) == 0) throw invalid();
            return new Config(mask, locked ^ flag, readAfterSend, exceptions);
        }
        public Config readAfterSend(boolean enabled) { return new Config(mask, locked, enabled, exceptions); }
        public Config exception(String peer, boolean typing, boolean enabled) {
            if (!validPeer(peer)) throw invalid();
            TreeMap<String, Integer> values = new TreeMap<>(exceptions);
            int flag = typing ? 2 : 1, prior = values.getOrDefault(peer, 0);
            int value = enabled ? prior | flag : prior & ~flag;
            if (value == 0) values.remove(peer); else values.put(peer, value);
            return new Config(mask, locked, readAfterSend, values);
        }
        public Config removeException(String peer) {
            TreeMap<String, Integer> values = new TreeMap<>(exceptions);
            values.remove(peer);
            return new Config(mask, locked, readAfterSend, values);
        }
        public String serialize() {
            if (mask == 0 && locked == 0 && readAfterSend && exceptions.isEmpty()) return "";
            StringBuilder result = new StringBuilder("1|").append(mask).append('|').append(locked)
                    .append('|').append(readAfterSend ? '1' : '0').append('|');
            for (Map.Entry<String, Integer> entry : exceptions.entrySet()) {
                if (result.charAt(result.length() - 1) != '|') result.append(',');
                result.append(entry.getKey()).append('=').append(entry.getValue());
            }
            return result.toString();
        }
    }

    public static Config parse(String value) {
        if (value == null || value.length() > MAX_BYTES) throw invalid();
        if (value.isEmpty()) return Config.defaults();
        String[] parts = value.split("\\|", -1);
        if (parts.length != 5 || !parts[0].equals("1") || !parts[3].matches("[01]")) throw invalid();
        try {
            TreeMap<String, Integer> exceptions = new TreeMap<>();
            if (!parts[4].isEmpty()) {
                for (String entry : parts[4].split(",", -1)) {
                    String[] pair = entry.split("=", -1);
                    if (pair.length != 2 || exceptions.put(pair[0], Integer.parseInt(pair[1])) != null) throw invalid();
                }
            }
            Config result = new Config(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), parts[3].equals("1"), exceptions);
            if (!result.serialize().equals(value)) throw invalid();
            return result;
        } catch (NumberFormatException malformed) { throw invalid(); }
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid ghost mode state"); }
}

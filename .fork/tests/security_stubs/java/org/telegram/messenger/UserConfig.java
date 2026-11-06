package org.telegram.messenger;
public final class UserConfig {
 public static final int MAX_ACCOUNT_COUNT = 4;
 public static UserConfig getInstance(int account) { return new UserConfig(); }
 public long getClientUserId() { return 0; }
}

package org.unigram.android.translation;

/** Safe UI-facing error classes. They never contain response bodies or secrets. */
public enum UnigramTranslationError {
    CANCELLED,
    INVALID_REQUEST,
    PROVIDER_UNAVAILABLE,
    CREDENTIALS_MISSING,
    SECURE_STORE_UNAVAILABLE,
    POLICY_DENIED,
    NETWORK_ERROR,
    PROVIDER_ERROR,
    RESPONSE_TOO_LARGE,
    INVALID_RESPONSE
}

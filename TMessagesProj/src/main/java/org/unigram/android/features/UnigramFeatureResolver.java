package org.unigram.android.features;

import org.unigram.shared.contracts.UnigramCapabilityId;
import org.unigram.shared.contracts.UnigramCapabilityResolution;

/**
 * Resolves an Unigram capability without changing Telegram's server entitlement.
 *
 * <p>The {@code telegramServerEntitled} argument must come from the official
 * Telegram server/account state. It must never be persisted as an Unigram setting
 * or inferred from a local/alternative implementation.</p>
 */
public final class UnigramFeatureResolver {
    private enum Strategy {
        LOCAL,
        SERVER_ONLY,
        SERVER_OR_LOCAL,
        SERVER_OR_ALTERNATIVE
    }

    private UnigramFeatureResolver() {}

    public static UnigramCapabilityResolution resolve(
            String capabilityId,
            boolean telegramServerEntitled,
            boolean localImplemented,
            boolean alternativeImplemented) {
        Strategy strategy = strategyFor(capabilityId);
        if (strategy == null) {
            return UnigramCapabilityResolution.UNAVAILABLE;
        }

        switch (strategy) {
            case LOCAL:
                return localImplemented
                        ? UnigramCapabilityResolution.LOCAL
                        : UnigramCapabilityResolution.UNAVAILABLE;
            case SERVER_ONLY:
                return isTelegramServerAuthorized(capabilityId, telegramServerEntitled)
                        ? UnigramCapabilityResolution.SERVER
                        : UnigramCapabilityResolution.UNAVAILABLE;
            case SERVER_OR_LOCAL:
                if (isTelegramServerAuthorized(capabilityId, telegramServerEntitled)) {
                    return UnigramCapabilityResolution.SERVER;
                }
                return localImplemented
                        ? UnigramCapabilityResolution.LOCAL
                        : UnigramCapabilityResolution.UNAVAILABLE;
            case SERVER_OR_ALTERNATIVE:
                if (isTelegramServerAuthorized(capabilityId, telegramServerEntitled)) {
                    return UnigramCapabilityResolution.SERVER;
                }
                return alternativeImplemented
                        ? UnigramCapabilityResolution.ALTERNATIVE
                        : UnigramCapabilityResolution.UNAVAILABLE;
            default:
                return UnigramCapabilityResolution.UNAVAILABLE;
        }
    }

    /**
     * The single boundary for deciding whether an Unigram capability may use its
     * Telegram-hosted server implementation.
     */
    public static boolean isTelegramServerAuthorized(
            String capabilityId,
            boolean telegramServerEntitled) {
        if (!telegramServerEntitled) {
            return false;
        }
        Strategy strategy = strategyFor(capabilityId);
        return strategy == Strategy.SERVER_ONLY
                || strategy == Strategy.SERVER_OR_LOCAL
                || strategy == Strategy.SERVER_OR_ALTERNATIVE;
    }

    private static Strategy strategyFor(String capabilityId) {
        if (capabilityId == null) {
            return null;
        }
        switch (capabilityId) {
            case UnigramCapabilityId.PROVIDER_REGISTRY:
            case UnigramCapabilityId.LOCAL_WHISPER:
            case UnigramCapabilityId.CRASH_EXPORT:
            case UnigramCapabilityId.XRAY_PROXY:
            case UnigramCapabilityId.ENDPOINT_POLICY:
            case UnigramCapabilityId.CONNECTION_LEDGER:
            case UnigramCapabilityId.STRICT_PROXY_ONLY:
            case UnigramCapabilityId.PUSH_SELECTOR:
            case UnigramCapabilityId.PRIVACY_DISPLAY_PRESET:
            case UnigramCapabilityId.SECRET_STORAGE:
            case UnigramCapabilityId.VERSIONED_SETTINGS:
            case UnigramCapabilityId.FILE_EXPORT:
            case UnigramCapabilityId.SAVED_MESSAGES_SYNC:
                return Strategy.LOCAL;
            case UnigramCapabilityId.MESSAGE_TRANSLATION:
            case UnigramCapabilityId.CLOUD_TRANSCRIPTION:
            case UnigramCapabilityId.AI_COMPOSE:
                return Strategy.SERVER_OR_ALTERNATIVE;
            default:
                return null;
        }
    }
}

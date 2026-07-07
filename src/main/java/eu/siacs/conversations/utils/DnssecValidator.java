package eu.siacs.conversations.utils;

import android.util.Log;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import eu.siacs.conversations.Config;

import org.minidns.dnsmessage.Question;
import org.minidns.dnssec.DnssecClient;
import org.minidns.dnssec.DnssecQueryResult;

/**
 * On-device DNSSEC validator used as a fallback when the upstream resolver
 * does not return the AD ("Authenticated Data") bit on its responses. Wraps
 * minidns's {@link DnssecClient}, which walks the iterative chain of trust
 * starting from the hardcoded root key — so the result does not depend on
 * the local network's resolver behavior.
 *
 * <p>Iterative validation is slow (several round-trips to authoritative
 * servers), so results are cached for a short TTL.
 */
public final class DnssecValidator {

    private static final ListeningExecutorService EXECUTOR =
            MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor());

    private static final DnssecClient CLIENT = new DnssecClient();

    private static final Cache<Question, Boolean> CACHE =
            CacheBuilder.newBuilder()
                    .maximumSize(256)
                    .expireAfterWrite(5, TimeUnit.MINUTES)
                    .build();

    private DnssecValidator() {}

    /**
     * Returns true when minidns's DnssecClient can validate the DNSSEC chain
     * of trust for the given question on its own (no reliance on the upstream
     * resolver's AD bit). Failures and timeouts return false.
     */
    public static ListenableFuture<Boolean> isAuthenticated(final Question question) {
        final Boolean cached = CACHE.getIfPresent(question);
        if (cached != null) {
            return Futures.immediateFuture(cached);
        }
        return EXECUTOR.submit(
                () -> {
                    try {
                        final DnssecQueryResult result = CLIENT.queryDnssec(question);
                        final boolean authentic = result != null && result.isAuthenticData();
                        CACHE.put(question, authentic);
                        if (!authentic && result != null) {
                            Log.d(
                                    Config.LOGTAG,
                                    "DnssecValidator "
                                            + question
                                            + " unverified: "
                                            + result.getUnverifiedReasons());
                        }
                        return authentic;
                    } catch (final Throwable t) {
                        Log.d(Config.LOGTAG, "DnssecValidator failed for " + question, t);
                        return false;
                    }
                });
    }
}

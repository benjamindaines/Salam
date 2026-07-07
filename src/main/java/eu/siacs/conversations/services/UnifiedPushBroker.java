package eu.siacs.conversations.services;

import android.os.Messenger;
import com.google.common.base.Optional;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.persistance.UnifiedPushDatabase;
import eu.siacs.conversations.xmpp.Jid;
import im.conversations.android.xmpp.model.up.Push;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class UnifiedPushBroker {

    // some UnifiedPush rewrite proxy implementations like ejabberd and prosody use 24h expires.
    // This is too low (our reference implementation is 7 days) however they do exist, and we try to
    // find a middle ground between essentially renewing immediately and giving us plenty of time to
    // refresh our tokens after internet connectivity
    public static final Duration TIME_TO_RENEW = Duration.ofHours(18);

    public UnifiedPushBroker(final XmppConnectionService service) {}

    public void renewUnifiedPushEndpointsOnBind(final Account account) {}

    public void renewUnifiedPushEndpoints() {}

    public Optional<Transport> renewUnifiedPushEndpoints(
            final PushTargetMessenger pushTargetMessenger) {
        return Optional.absent();
    }

    public boolean reconfigurePushDistributor() {
        return false;
    }

    public void rebroadcastEndpoint(final Messenger messenger, final String instance, final Transport transport) {}

    public boolean processPushMessage(final Account account, final Jid transport, final Push push) {
        return false;
    }

    public void handlePushMessage(final Account account, final String pushTarget, final byte[] payload) {}

    public static class PushTargetMessenger {
        public final UnifiedPushDatabase.PushTarget pushTarget;
        public final Messenger messenger;

        public PushTargetMessenger(
                final UnifiedPushDatabase.PushTarget pushTarget, final Messenger messenger) {
            this.pushTarget = pushTarget;
            this.messenger = messenger;
        }
    }

    public static class Transport {
        public final Account account;
        public final Jid transport;

        public Transport(final Account account) {
            this.account = account;
            this.transport = null;
        }

        public Transport(final Account account, final Jid transport) {
            this.account = account;
            this.transport = transport;
        }
    }
}

package eu.siacs.conversations.services;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.telecom.CallAudioState;
import android.telecom.CallEndpoint;
import android.telecom.Connection;
import android.telecom.DisconnectCause;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import com.google.common.base.Strings;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.ui.util.MainThreadExecutor;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.jingle.Media;
import eu.siacs.conversations.xmpp.manager.JingleManager;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class CallIntegration extends Connection {

    /**
     * Samsung Galaxy Tab A claims to have FEATURE_CONNECTION_SERVICE but then throws
     * SecurityException when invoking placeCall(). Both Stock and LineageOS have this problem.
     *
     * <p>Lenovo Yoga Smart Tab YT-X705F claims to have FEATURE_CONNECTION_SERVICE but throws
     * SecurityException
     */
    private static final List<String> BROKEN_DEVICE_MODELS =
            Arrays.asList("gtaxlwifi", "a5y17lte", "YT-X705F", "HWAGS2");

    /**
     * all Realme devices at least up to and including Android 11 are broken
     *
     * <p>we are relatively sure that old Oppo devices are broken too. We get reports of 'number not
     * sent' from Oppo R15x (Android 10)
     *
     * <p>OnePlus 6 (Android 8.1-11) Device is buggy and always starts the OS call screen even
     * though we want to be self managed
     *
     * <p>a bunch of OnePlus devices are broken in other ways
     */
    private static final List<String> BROKEN_MANUFACTURES_UP_TO_11 =
            Arrays.asList("realme", "oppo", "oneplus");

    public static final int DEFAULT_TONE_VOLUME = 60;

    // Tracks CallIntegrations that have scheduled (but not yet executed) delayed
    // destruction so an outgoing placeCall can flush them before Telecom rejects
    // the new call as "another call already exists".
    private static final Set<CallIntegration> PENDING_DESTRUCTIONS =
            ConcurrentHashMap.newKeySet();

    private final Context context;

    // Captured ONCE at construction. The call must keep the audio-routing mode it
    // was created with for its whole lifetime — re-reading the live setting (the
    // user can toggle "Call integration" mid-call) flipped getSelectedAudioDevice
    // to the fallback AppRTCAudioManager path on a self-managed call that never
    // created one, crashing with "trying to access the fallback audio manager on a
    // modern device".
    private final boolean selfManagedCall;
    private final AppRTCAudioManager appRTCAudioManager;
    private AudioDevice initialAudioDevice = null;

    private boolean isAudioRoutingRequested = false;
    private boolean userSelectedAudioDevice = false;
    private final AtomicBoolean initialAudioDeviceConfigured = new AtomicBoolean(false);
    private final AtomicBoolean delayedDestructionInitiated = new AtomicBoolean(false);
    private final AtomicBoolean isDestroyed = new AtomicBoolean(false);
    // Set while accepted() forces a transient STATE_ACTIVE for the
    // answered-elsewhere case, so the connect tone isn't played on the other
    // devices that didn't actually answer.
    private final AtomicBoolean suppressActiveTone = new AtomicBoolean(false);
    private ScheduledFuture<?> scheduledDestruction = null;
    private DisconnectCause scheduledDisconnectCause = null;

    private List<CallEndpoint> availableEndpoints = Collections.emptyList();
    // Set when the user picks an endpoint that Telecom hasn't surfaced yet
    // (call-setup race, hardware-change race). Applied as soon as the matching
    // CallEndpoint appears in onAvailableCallEndpointsChanged.
    private AudioDevice pendingUserAudioDevice = null;
    // Set when we routed EARPIECE/SPEAKER via AudioManager because Telecom
    // didn't publish a matching CallEndpoint. Reflected by getSelectedAudioDevice
    // until Telecom emits a real onCallEndpointChanged that supersedes it.
    private AudioDevice audioManagerRouteOverride = null;
    private boolean isMicrophoneEnabled = true;

    private Callback callback = null;

    public CallIntegration(final Context context) {
        this.context = context.getApplicationContext();
        this.selfManagedCall = selfManaged(this.context);
        if (this.selfManagedCall) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setConnectionProperties(Connection.PROPERTY_SELF_MANAGED);
            } else {
                throw new AssertionError(
                        "Trying to set connection properties on unsupported version");
            }
            this.appRTCAudioManager = null;
        } else {
            this.appRTCAudioManager = new AppRTCAudioManager(context);
            this.appRTCAudioManager.setAudioManagerEvents(this::onAudioDeviceChanged);
        }
        setRingbackRequested(true);
        setConnectionCapabilities(CAPABILITY_MUTE | CAPABILITY_RESPOND_VIA_TEXT);
    }

    public void setCallback(final Callback callback) {
        this.callback = callback;
    }

    @Override
    public void onShowIncomingCallUi() {
        Log.d(Config.LOGTAG, "onShowIncomingCallUi");
        this.callback.onCallIntegrationShowIncomingCallUi();
    }

    @Override
    public void onAnswer() {
        this.callback.onCallIntegrationAnswer();
    }

    @Override
    public void onDisconnect() {
        Log.d(Config.LOGTAG, "onDisconnect()");
        this.callback.onCallIntegrationDisconnect();
    }

    @Override
    public void onReject() {
        this.callback.onCallIntegrationReject();
    }

    @Override
    public void onReject(final String replyMessage) {
        Log.d(Config.LOGTAG, "onReject(" + replyMessage + ")");
        this.callback.onCallIntegrationReject();
    }

    @RequiresApi(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    @Override
    public void onAvailableCallEndpointsChanged(@NonNull List<CallEndpoint> availableEndpoints) {
        Log.d(Config.LOGTAG, "onAvailableCallEndpointsChanged(" + availableEndpoints + ")");
        this.availableEndpoints = availableEndpoints;
        // Apply any user selection that was queued while the endpoint was unavailable.
        final AudioDevice pending = this.pendingUserAudioDevice;
        if (pending != null) {
            final var match = Iterables.tryFind(
                    availableEndpoints,
                    e -> getAudioDeviceUpsideDownCake(e) == pending);
            if (match.isPresent()) {
                this.pendingUserAudioDevice = null;
                Log.d(Config.LOGTAG, "applying queued audio device " + pending);
                requestEndpointChangeUpsideDownCake(match.get(), pending);
            }
        }
        this.onAudioDeviceChanged(
                getAudioDeviceUpsideDownCake(getCurrentCallEndpoint()),
                ImmutableSet.copyOf(
                        Lists.transform(
                                availableEndpoints,
                                CallIntegration::getAudioDeviceUpsideDownCake)));
    }

    @RequiresApi(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    @Override
    public void onCallEndpointChanged(@NonNull final CallEndpoint callEndpoint) {
        Log.d(Config.LOGTAG, "onCallEndpointChanged() endpoint="
                + callEndpoint + " mapped="
                + getAudioDeviceUpsideDownCake(callEndpoint));
        // Telecom is now authoritative — drop any AudioManager override.
        this.audioManagerRouteOverride = null;
        this.onAudioDeviceChanged(
                getAudioDeviceUpsideDownCake(callEndpoint),
                ImmutableSet.copyOf(
                        Lists.transform(
                                this.availableEndpoints,
                                CallIntegration::getAudioDeviceUpsideDownCake)));
    }

    @Override
    public void onCallAudioStateChanged(final CallAudioState state) {
        if (selfManaged() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Log.d(Config.LOGTAG, "ignoring onCallAudioStateChange() on Upside Down Cake");
            return;
        }
        setMicrophoneEnabled(!state.isMuted());
        Log.d(Config.LOGTAG, "onCallAudioStateChange(" + state + ")");
        this.onAudioDeviceChanged(getAudioDeviceOreo(state), getAudioDevicesOreo(state));
    }

    @Override
    public void onMuteStateChanged(final boolean isMuted) {
        Log.d(Config.LOGTAG, "onMuteStateChanged(" + isMuted + ")");
        setMicrophoneEnabled(!isMuted);
    }

    private void setMicrophoneEnabled(final boolean enabled) {
        this.isMicrophoneEnabled = enabled;
        this.callback.onCallIntegrationMicrophoneEnabled(enabled);
    }

    public boolean isMicrophoneEnabled() {
        return this.isMicrophoneEnabled;
    }

    public Set<AudioDevice> getAudioDevices() {
        if (!selfManaged()) {
            return getAudioDevicesFallback();
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return getAudioDevicesUpsideDownCake();
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return getAudioDevicesOreo();
        } else {
            throw new AssertionError("Trying to get audio devices on unsupported version");
        }
    }

    /**
     * The audio device to SHOW in the call UI. Returns the resolved route once
     * Telecom has published it, otherwise the intended initial device — so the
     * speaker/route glyph is correct from the first frame instead of flashing an
     * earpiece placeholder until the off-main audio routing resolves (~750ms in,
     * after we moved startAudioRouting off the main thread). Display-only: the
     * routing logic still uses the real getSelectedAudioDevice().
     */
    public AudioDevice getDisplayAudioDevice() {
        final AudioDevice selected = getSelectedAudioDevice();
        if (selected != null && selected != AudioDevice.NONE) {
            return selected;
        }
        return this.initialAudioDevice != null ? this.initialAudioDevice : AudioDevice.EARPIECE;
    }

    public AudioDevice getSelectedAudioDevice() {
        if (!selfManaged()) {
            return getAudioDeviceFallback();
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return getAudioDeviceUpsideDownCake();
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return getAudioDeviceOreo();
        } else {
            throw new AssertionError("Trying to get selected audio device on unsupported version");
        }
    }

    public void setAudioDeviceByUser(final AudioDevice audioDevice) {
        this.userSelectedAudioDevice = true;
        setAudioDevice(audioDevice);
    }

    public void setAudioDevice(final AudioDevice audioDevice) {
        if (!selfManaged()) {
            setAudioDeviceFallback(audioDevice);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            setAudioDeviceUpsideDownCake(audioDevice);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            setAudioDeviceOreo(audioDevice);
        } else {
            throw new AssertionError("Trying to set audio devices on unsupported version");
        }
    }

    public void setAudioDeviceWhenAvailable(final AudioDevice audioDevice) {
        final var available = getAudioDevices();
        if (available.contains(audioDevice) && !available.contains(AudioDevice.BLUETOOTH)) {
            this.setAudioDevice(audioDevice);
        } else {
            Log.d(
                    Config.LOGTAG,
                    "application requested to switch to "
                            + audioDevice
                            + " but we won't because available devices are "
                            + available);
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private Set<AudioDevice> getAudioDevicesUpsideDownCake() {
        final java.util.LinkedHashSet<AudioDevice> devices = new java.util.LinkedHashSet<>();
        if (this.availableEndpoints.isEmpty()) {
            // Telecom can deliver the initial onAvailableCallEndpointsChanged
            // BEFORE our ConnectionService finishes binding, in which case it's
            // dropped ("invoked while service is unbound") and this list stays
            // empty. Fall back to the legacy CallAudioState supported-route mask,
            // which the framework still reports — otherwise a plugged-in wired
            // headset / Bluetooth is missed and routing defaults to the earpiece.
            final var oreo = getAudioDevicesOreo();
            if (oreo.isEmpty()) {
                // Even CallAudioState is empty during early ringing — surface the
                // system's actual comms output so the headset is selectable/shown.
                final var system = getSystemCommunicationDevice();
                if (system != AudioDevice.NONE) {
                    devices.add(system);
                }
            } else {
                devices.addAll(oreo);
            }
        } else {
            for (final var endpoint : this.availableEndpoints) {
                devices.add(getAudioDeviceUpsideDownCake(endpoint));
            }
        }
        // Speaker is always a valid override.
        devices.add(AudioDevice.SPEAKER_PHONE);
        // Earpiece can't actually be selected while a wired headset is connected —
        // the OS keeps call audio on the headset — so don't offer it as a dead
        // option then. Otherwise it's a valid override.
        if (!devices.contains(AudioDevice.WIRED_HEADSET)) {
            devices.add(AudioDevice.EARPIECE);
        }
        return ImmutableSet.copyOf(devices);
    }

    @RequiresApi(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private AudioDevice getAudioDeviceUpsideDownCake() {
        final var override = this.audioManagerRouteOverride;
        if (override != null) {
            return override;
        }
        final var endpoint = getCurrentCallEndpoint();
        if (endpoint != null) {
            return getAudioDeviceUpsideDownCake(endpoint);
        }
        // No current endpoint — either Telecom never published one, or the
        // initial onCallEndpointChanged was dropped because it fired before our
        // ConnectionService bound. Use the legacy CallAudioState route (still
        // reported synchronously) so a wired-headset / Bluetooth call isn't
        // mis-shown as earpiece.
        final var legacy = getAudioDeviceOreo();
        if (legacy != AudioDevice.NONE) {
            return legacy;
        }
        // CallAudioState is also unavailable during the early/ringing phase of an
        // outgoing self-managed call. Ask the system AudioManager which output it
        // is actually routing comms to, so a plugged-in headset shows from the
        // first ring instead of defaulting to the earpiece glyph.
        final var system = getSystemCommunicationDevice();
        return system == AudioDevice.NONE ? AudioDevice.EARPIECE : system;
    }

    /**
     * The audio device the system AudioManager is currently routing communication
     * audio to, mapped to our {@link AudioDevice}, or {@link AudioDevice#NONE} if
     * unknown. Used as a last-resort source while Telecom's own endpoint /
     * CallAudioState aren't populated yet (early ringing of a self-managed call).
     */
    private AudioDevice getSystemCommunicationDevice() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return AudioDevice.NONE;
        }
        final var audioManager =
                (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audioManager == null) {
            return AudioDevice.NONE;
        }
        final var device = audioManager.getCommunicationDevice();
        if (device == null) {
            return AudioDevice.NONE;
        }
        return switch (device.getType()) {
            case android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    android.media.AudioDeviceInfo.TYPE_USB_HEADSET ->
                    AudioDevice.WIRED_HEADSET;
            case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    android.media.AudioDeviceInfo.TYPE_BLE_HEADSET ->
                    AudioDevice.BLUETOOTH;
            case android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioDevice.SPEAKER_PHONE;
            case android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioDevice.EARPIECE;
            default -> AudioDevice.NONE;
        };
    }

    @RequiresApi(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private static AudioDevice getAudioDeviceUpsideDownCake(final CallEndpoint callEndpoint) {
        if (callEndpoint == null) {
            return AudioDevice.NONE;
        }
        final var endpointType = callEndpoint.getEndpointType();
        return switch (endpointType) {
            case CallEndpoint.TYPE_BLUETOOTH -> AudioDevice.BLUETOOTH;
            case CallEndpoint.TYPE_EARPIECE -> AudioDevice.EARPIECE;
            case CallEndpoint.TYPE_SPEAKER -> AudioDevice.SPEAKER_PHONE;
            case CallEndpoint.TYPE_WIRED_HEADSET -> AudioDevice.WIRED_HEADSET;
            case CallEndpoint.TYPE_STREAMING -> AudioDevice.STREAMING;
            case CallEndpoint.TYPE_UNKNOWN -> AudioDevice.NONE;
            default -> throw new IllegalStateException("Unknown endpoint type " + endpointType);
        };
    }

    @RequiresApi(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private void setAudioDeviceUpsideDownCake(final AudioDevice audioDevice) {
        Log.d(Config.LOGTAG, "setAudioDeviceUpsideDownCake(" + audioDevice
                + ") current=" + getAudioDeviceUpsideDownCake(getCurrentCallEndpoint())
                + " currentEndpoint=" + getCurrentCallEndpoint()
                + " availableEndpoints=" + this.availableEndpoints);
        final var callEndpointOptional =
                Iterables.tryFind(
                        this.availableEndpoints,
                        e -> getAudioDeviceUpsideDownCake(e) == audioDevice);
        if (callEndpointOptional.isPresent()) {
            this.pendingUserAudioDevice = null;
            requestEndpointChangeUpsideDownCake(callEndpointOptional.get(), audioDevice);
            return;
        }
        // Pixel/AOSP Android 14+ self-managed Telecom doesn't surface the
        // built-in earpiece/speaker as CallEndpoints unless a Bluetooth/wired
        // route is also active. Queueing forever would never resolve, so for
        // these two we route via AudioManager.setCommunicationDevice and emit
        // the route change locally so the FAB stays in sync.
        if (audioDevice == AudioDevice.EARPIECE || audioDevice == AudioDevice.SPEAKER_PHONE) {
            Log.d(Config.LOGTAG, "no CallEndpoint for " + audioDevice
                    + " — trying AudioManager + legacy setAudioRoute");
            this.pendingUserAudioDevice = null;
            forceFlipBuiltinRoute(audioDevice);
            return;
        }
        // Endpoint not yet surfaced (call-setup race, hardware-change race).
        // Queue the selection — onAvailableCallEndpointsChanged will apply it
        // the moment the endpoint appears.
        Log.d(Config.LOGTAG, "queuing audio device " + audioDevice
                + " until matching CallEndpoint becomes available");
        this.pendingUserAudioDevice = audioDevice;
    }

    @RequiresApi(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private void forceFlipBuiltinRoute(final AudioDevice audioDevice) {
        // Try every routing API the framework offers, then verify the route
        // actually flipped before lying to the UI.
        applyCommunicationDeviceOverride(audioDevice);
        try {
            final int legacyRoute = audioDevice == AudioDevice.SPEAKER_PHONE
                    ? CallAudioState.ROUTE_SPEAKER
                    : CallAudioState.ROUTE_EARPIECE;
            Log.d(Config.LOGTAG, "setAudioRoute(" + legacyRoute + ") for " + audioDevice);
            setAudioRoute(legacyRoute);
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "legacy setAudioRoute failed", e);
        }
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            final boolean ok = verifyBuiltinRoute(audioDevice);
            if (ok) {
                Log.d(Config.LOGTAG, "forceFlipBuiltinRoute verified " + audioDevice);
                this.audioManagerRouteOverride = audioDevice;
                onAudioDeviceChanged(audioDevice, getAudioDevices());
            } else {
                Log.w(Config.LOGTAG, "forceFlipBuiltinRoute could not switch to "
                        + audioDevice + " — Telecom self-managed mode owns the route");
                this.audioManagerRouteOverride = null;
                onAudioDeviceChanged(getAudioDeviceUpsideDownCake(), getAudioDevices());
            }
        }, 400);
    }

    @RequiresApi(api = Build.VERSION_CODES.S)
    private boolean verifyBuiltinRoute(final AudioDevice audioDevice) {
        final int targetCommType = audioDevice == AudioDevice.SPEAKER_PHONE
                ? android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                : android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
        final int targetLegacyRoute = audioDevice == AudioDevice.SPEAKER_PHONE
                ? CallAudioState.ROUTE_SPEAKER
                : CallAudioState.ROUTE_EARPIECE;
        final var audioManager =
                (android.media.AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        final var commDevice = audioManager == null ? null : audioManager.getCommunicationDevice();
        final int commType = commDevice == null ? -1 : commDevice.getType();
        final var callAudioState = getCallAudioState();
        final int legacyRoute = callAudioState == null ? 0 : callAudioState.getRoute();
        Log.d(Config.LOGTAG, "verifyBuiltinRoute(" + audioDevice + "): commType=" + commType
                + " legacyRoute=" + legacyRoute);
        return commType == targetCommType || legacyRoute == targetLegacyRoute;
    }

    @RequiresApi(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private void requestEndpointChangeUpsideDownCake(
            final CallEndpoint endpoint, final AudioDevice audioDevice) {
        Log.d(Config.LOGTAG, "requestCallEndpointChange → " + audioDevice
                + " endpoint=" + endpoint);
        requestCallEndpointChange(
                endpoint,
                MainThreadExecutor.getInstance(),
                new android.os.OutcomeReceiver<Void, android.telecom.CallEndpointException>() {
                    @Override
                    public void onResult(final Void result) {
                        final var currentNow = getAudioDeviceUpsideDownCake(getCurrentCallEndpoint());
                        Log.d(Config.LOGTAG, "onResult: requested=" + audioDevice
                                + " currentEndpointAfter=" + currentNow);
                        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                            final var verifyEndpoint = getCurrentCallEndpoint();
                            final var verifyDevice = getAudioDeviceUpsideDownCake(verifyEndpoint);
                            if (verifyDevice != audioDevice) {
                                Log.w(Config.LOGTAG, "VERIFY 800ms: requested=" + audioDevice
                                        + " but current=" + verifyDevice
                                        + " endpoint=" + verifyEndpoint
                                        + " — Telecom claimed success but route did not stick");
                            } else {
                                Log.d(Config.LOGTAG, "VERIFY 800ms: route stuck on " + audioDevice);
                            }
                        }, 800);
                    }

                    @Override
                    public void onError(@NonNull final android.telecom.CallEndpointException e) {
                        Log.w(Config.LOGTAG, "endpoint change to " + audioDevice
                                + " rejected by Telecom (code=" + e.getCode() + ")", e);
                        // Snap the icon back to the actual current device so the
                        // UI doesn't show a route that didn't take effect.
                        onAudioDeviceChanged(
                                getAudioDeviceUpsideDownCake(getCurrentCallEndpoint()),
                                getAudioDevices());
                    }
                });
    }

    private Set<AudioDevice> getAudioDevicesOreo() {
        final var audioState = getCallAudioState();
        if (audioState == null) {
            Log.d(
                    Config.LOGTAG,
                    "no CallAudioState available. returning empty set for audio devices");
            return Collections.emptySet();
        }
        return getAudioDevicesOreo(audioState);
    }

    private static Set<AudioDevice> getAudioDevicesOreo(final CallAudioState callAudioState) {
        final ImmutableSet.Builder<AudioDevice> supportedAudioDevicesBuilder =
                new ImmutableSet.Builder<>();
        final var supportedRouteMask = callAudioState.getSupportedRouteMask();
        if ((supportedRouteMask & CallAudioState.ROUTE_BLUETOOTH)
                == CallAudioState.ROUTE_BLUETOOTH) {
            supportedAudioDevicesBuilder.add(AudioDevice.BLUETOOTH);
        }
        if ((supportedRouteMask & CallAudioState.ROUTE_EARPIECE) == CallAudioState.ROUTE_EARPIECE) {
            supportedAudioDevicesBuilder.add(AudioDevice.EARPIECE);
        }
        if ((supportedRouteMask & CallAudioState.ROUTE_SPEAKER) == CallAudioState.ROUTE_SPEAKER) {
            supportedAudioDevicesBuilder.add(AudioDevice.SPEAKER_PHONE);
        }
        final boolean wiredInserted = (supportedRouteMask & CallAudioState.ROUTE_WIRED_HEADSET)
                == CallAudioState.ROUTE_WIRED_HEADSET;
        if (wiredInserted) {
            supportedAudioDevicesBuilder.add(AudioDevice.WIRED_HEADSET);
            // Android's Telecom mask hides EARPIECE whenever a wired headset is
            // plugged in, leaving the user stuck on the headphones. Expose
            // SPEAKER_PHONE as an alternate so the UI can offer a toggle —
            // setAudioDeviceOreo uses AudioManager.setCommunicationDevice to
            // force the override past Telecom's routing decision.
            supportedAudioDevicesBuilder.add(AudioDevice.SPEAKER_PHONE);
        }
        return supportedAudioDevicesBuilder.build();
    }

    private AudioDevice getAudioDeviceOreo() {
        final var audioState = getCallAudioState();
        if (audioState == null) {
            Log.d(Config.LOGTAG, "no CallAudioState available. returning NONE as audio device");
            return AudioDevice.NONE;
        }
        return getAudioDeviceOreo(audioState);
    }

    private static AudioDevice getAudioDeviceOreo(final CallAudioState audioState) {
        // technically we get a mask here; maybe we should query the mask instead
        return switch (audioState.getRoute()) {
            case CallAudioState.ROUTE_BLUETOOTH -> AudioDevice.BLUETOOTH;
            case CallAudioState.ROUTE_EARPIECE -> AudioDevice.EARPIECE;
            case CallAudioState.ROUTE_SPEAKER -> AudioDevice.SPEAKER_PHONE;
            case CallAudioState.ROUTE_WIRED_HEADSET -> AudioDevice.WIRED_HEADSET;
            default -> AudioDevice.NONE;
        };
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private void setAudioDeviceOreo(final AudioDevice audioDevice) {
        // Layer multiple audio APIs to force the switch — Telecom's
        // setAudioRoute alone won't override wired-headset routing on many
        // devices; AudioManager.setSpeakerphoneOn is the most reliable for
        // the speaker toggle.
        final android.media.AudioManager am =
                (android.media.AudioManager) context.getSystemService(Context.AUDIO_SERVICE);

        // 1. Direct AudioManager control (works even when Telecom fights back)
        if (am != null) {
            if (audioDevice == AudioDevice.SPEAKER_PHONE) {
                am.setSpeakerphoneOn(true);
                am.setMode(android.media.AudioManager.MODE_IN_COMMUNICATION);
            } else {
                am.setSpeakerphoneOn(false);
            }
        }

        // 2. Android 12+ setCommunicationDevice for fine-grained override
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            applyCommunicationDeviceOverride(audioDevice);
        }

        // 3. Telecom route — only if the mask supports it
        final int route = switch (audioDevice) {
            case EARPIECE -> CallAudioState.ROUTE_EARPIECE;
            case BLUETOOTH -> CallAudioState.ROUTE_BLUETOOTH;
            case WIRED_HEADSET -> CallAudioState.ROUTE_WIRED_HEADSET;
            case SPEAKER_PHONE -> CallAudioState.ROUTE_SPEAKER;
            default -> 0;
        };
        final var audioState = getCallAudioState();
        if (route != 0 && audioState != null
                && (audioState.getSupportedRouteMask() & route) == route) {
            setAudioRoute(route);
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.S)
    private boolean applyCommunicationDeviceOverride(final AudioDevice audioDevice) {
        try {
            final android.media.AudioManager audioManager =
                    (android.media.AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (audioManager == null) return false;
            final int targetType;
            switch (audioDevice) {
                case SPEAKER_PHONE -> targetType = android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
                case EARPIECE -> targetType = android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
                case WIRED_HEADSET -> targetType = android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET;
                case BLUETOOTH -> targetType = android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO;
                default -> { return false; }
            }
            final var commDevices = audioManager.getAvailableCommunicationDevices();
            Log.d(Config.LOGTAG, "setCommunicationDevice: target=" + audioDevice
                    + " targetType=" + targetType + " available=" + commDevices.size());
            for (final android.media.AudioDeviceInfo info : commDevices) {
                Log.d(Config.LOGTAG, "  device: type=" + info.getType()
                        + " name=" + info.getProductName() + " id=" + info.getId());
                final int type = info.getType();
                final boolean matches = type == targetType
                        || (targetType == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET
                            && type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
                        || (targetType == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET
                            && type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET);
                if (matches) {
                    final boolean ok = audioManager.setCommunicationDevice(info);
                    final var current = audioManager.getCommunicationDevice();
                    final boolean verified = ok && current != null
                            && current.getType() == info.getType();
                    Log.d(Config.LOGTAG, "setCommunicationDevice(" + info.getProductName()
                            + " type=" + type + ") → returned=" + ok
                            + " verifiedType=" + (current == null ? "null" : current.getType())
                            + " verified=" + verified);
                    return verified;
                }
            }
            Log.w(Config.LOGTAG, "setCommunicationDevice: no matching device found for " + audioDevice);
            return false;
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "failed to set communication device", e);
            return false;
        }
    }

    private Set<AudioDevice> getAudioDevicesFallback() {
        return requireAppRtcAudioManager().getAudioDevices();
    }

    private AudioDevice getAudioDeviceFallback() {
        final var audioDevice = requireAppRtcAudioManager().getSelectedAudioDevice();
        return audioDevice == null ? AudioDevice.NONE : audioDevice;
    }

    private void setAudioDeviceFallback(final AudioDevice audioDevice) {
        final var audioManager = requireAppRtcAudioManager();
        audioManager.executeOnMain(
                () -> {
                    // AppRTC picks the built-in route from defaultAudioDevice;
                    // userSelectedAudioDevice only drives bluetooth/wired SCO
                    // start/stop. Set both so the speaker/earpiece toggle actually
                    // flips the route (and the video-call speaker default takes
                    // effect) while a bluetooth/wired headset can still be left.
                    if (audioDevice == AudioDevice.SPEAKER_PHONE
                            || audioDevice == AudioDevice.EARPIECE) {
                        audioManager.setDefaultAudioDevice(audioDevice);
                    }
                    audioManager.selectAudioDevice(audioDevice);
                });
    }

    @NonNull
    private AppRTCAudioManager requireAppRtcAudioManager() {
        if (this.appRTCAudioManager == null) {
            throw new IllegalStateException(
                    "You are trying to access the fallback audio manager on a modern device");
        }
        return this.appRTCAudioManager;
    }

    @Override
    public void onSilence() {
        this.callback.onCallIntegrationSilence();
    }

    @Override
    public void onStateChanged(final int state) {
        Log.d(Config.LOGTAG, "onStateChanged(" + state + ")");
        if (!selfManaged()) {
            if (state == STATE_DIALING) {
                requireAppRtcAudioManager().startRingBack();
            } else {
                requireAppRtcAudioManager().stopRingBack();
            }
        }
        if (state == STATE_ACTIVE) {
            // Don't play the connect tone for the transient STATE_ACTIVE that
            // accepted() forces when the call was answered on another device.
            if (!suppressActiveTone.get()) {
                startTone(DEFAULT_TONE_VOLUME, ToneGenerator.TONE_CDMA_ANSWER, 100);
            }
        } else if (state == STATE_DISCONNECTED) {
            final var audioManager = this.appRTCAudioManager;
            if (audioManager != null) {
                audioManager.executeOnMain(audioManager::stop);
            }
        }
    }

    public void success() {
        Log.d(Config.LOGTAG, "CallIntegration.success()");
        startTone(DEFAULT_TONE_VOLUME, ToneGenerator.TONE_CDMA_CONFIRM, 600);
        this.destroyWithDelay(new DisconnectCause(DisconnectCause.LOCAL, null), 600);
    }

    public void accepted() {
        Log.d(Config.LOGTAG, "CallIntegration.accepted()");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            // Telecom's IncomingCallNotifier sometimes leaves a stale
            // heads-up (title = app name, Answer/Decline buttons, opens
            // "Phone Calls") when a self-managed Connection takes the
            // RINGING → DISCONNECTED shortcut with ANSWERED_ELSEWHERE.
            // Reproduces intermittently when two installs of the same
            // app (e.g. release + debug build) share an XMPP account
            // on one device — both register PhoneAccounts, both have
            // RINGING entries, and when one answers locally the carbon
            // takes the other's Connection straight from RINGING to
            // DISCONNECTED. Forcing STATE_ACTIVE for one tick first
            // gives the notifier the transition it actually listens
            // on for retiring tracked-ringing state — the same shape
            // a real locally-answered call has — so the disconnect
            // that follows lands cleanly. Cheap on the happy path
            // (notifier would have cleared anyway) and indistinguishable
            // from a normal answer in terms of audio focus behaviour.
            if (this.getState() == Connection.STATE_RINGING) {
                // This device didn't answer — suppress the connect tone that the
                // forced STATE_ACTIVE would otherwise play.
                this.suppressActiveTone.set(true);
                setActive();
            }
            this.destroyWith(new DisconnectCause(DisconnectCause.ANSWERED_ELSEWHERE, null));
        } else {
            this.destroyWith(new DisconnectCause(DisconnectCause.CANCELED, null));
        }
    }

    public void error() {
        Log.d(Config.LOGTAG, "CallIntegration.error()");
        startTone(DEFAULT_TONE_VOLUME, ToneGenerator.TONE_CDMA_CONFIRM, 600);
        this.destroyWithDelay(new DisconnectCause(DisconnectCause.ERROR, null), 600);
    }

    public void retracted() {
        Log.d(Config.LOGTAG, "CallIntegration.retracted()");
        // an alternative cause would be LOCAL
        this.destroyWith(new DisconnectCause(DisconnectCause.CANCELED, null));
    }

    public void rejected() {
        Log.d(Config.LOGTAG, "CallIntegration.rejected()");
        this.destroyWith(new DisconnectCause(DisconnectCause.REJECTED, null));
    }

    public void busy() {
        Log.d(Config.LOGTAG, "CallIntegration.busy()");
        startTone(80, ToneGenerator.TONE_CDMA_NETWORK_BUSY, 2500);
        this.destroyWithDelay(new DisconnectCause(DisconnectCause.BUSY, null), 2500);
    }

    private void destroyWithDelay(final DisconnectCause disconnectCause, final int delay) {
        if (this.delayedDestructionInitiated.compareAndSet(false, true)) {
            this.scheduledDisconnectCause = disconnectCause;
            PENDING_DESTRUCTIONS.add(this);
            this.scheduledDestruction = JingleManager.SCHEDULED_EXECUTOR_SERVICE.schedule(
                    () -> {
                        PENDING_DESTRUCTIONS.remove(this);
                        this.setDisconnected(disconnectCause);
                        this.destroyCallIntegration();
                    },
                    delay,
                    TimeUnit.MILLISECONDS);
        } else {
            Log.w(Config.LOGTAG, "CallIntegration destruction has already been scheduled!");
        }
    }

    public static void flushPendingDestructions() {
        // Telecom rejects placeCall while any of our self-managed Connections
        // still exists, so cut short any tone-window destruction delays.
        for (final var integration : PENDING_DESTRUCTIONS) {
            integration.flushPendingDestruction();
        }
    }

    private void flushPendingDestruction() {
        final var future = this.scheduledDestruction;
        if (future != null && !future.isDone()) {
            future.cancel(false);
        }
        if (PENDING_DESTRUCTIONS.remove(this) && !this.isDestroyed.get()) {
            Log.d(Config.LOGTAG, "flushing pending CallIntegration destruction");
            final var cause = this.scheduledDisconnectCause != null
                    ? this.scheduledDisconnectCause
                    : new DisconnectCause(DisconnectCause.LOCAL, null);
            this.setDisconnected(cause);
            this.destroyCallIntegration();
        }
    }

    private void destroyWith(final DisconnectCause disconnectCause) {
        if (this.getState() == STATE_DISCONNECTED || this.delayedDestructionInitiated.get()) {
            Log.d(Config.LOGTAG, "CallIntegration has already been destroyed");
            return;
        }
        this.setDisconnected(disconnectCause);
        this.destroyCallIntegration();
        Log.d(Config.LOGTAG, "destroyed!");
    }

    private void startTone(final int volume, final int toneType, final int durationMs) {
        final ToneGenerator toneGenerator;
        try {
            toneGenerator = new ToneGenerator(AudioManager.STREAM_VOICE_CALL, volume);
        } catch (final RuntimeException e) {
            Log.e(Config.LOGTAG, "could not initialize tone generator", e);
            return;
        }
        toneGenerator.startTone(toneType, durationMs);
    }

    public static Uri address(final Jid contact) {
        return Uri.parse(String.format("xmpp:%s", contact.toString()));
    }

    public void verifyDisconnected() {
        if (this.getState() == STATE_DISCONNECTED || this.delayedDestructionInitiated.get()) {
            return;
        }
        throw new AssertionError("CallIntegration has not been disconnected");
    }

    private void onAudioDeviceChanged(
            final CallIntegration.AudioDevice selectedAudioDevice,
            final Set<CallIntegration.AudioDevice> availableAudioDevices) {
        if (isAudioRoutingRequested) {
            configureInitialAudioDevice(availableAudioDevices);
        }
        final var callback = this.callback;
        if (callback == null) {
            return;
        }
        callback.onAudioDeviceChanged(selectedAudioDevice, availableAudioDevices);
    }

    private void configureInitialAudioDevice(final Set<AudioDevice> availableAudioDevices) {
        if (this.initialAudioDevice == null) {
            Log.d(Config.LOGTAG, "skipping configureInitialAudioDevice()");
            return;
        }
        if (this.userSelectedAudioDevice) {
            // User has manually picked a device — don't override
            return;
        }
        final var target = this.initialAudioDevice == AudioDevice.SPEAKER_PHONE
                ? pickByPriorityVideo(availableAudioDevices, this.initialAudioDevice)
                : pickByPriority(availableAudioDevices, this.initialAudioDevice);
        final var current = getSelectedAudioDevice();
        if (target != current) {
            setAudioDevice(target);
            Log.d(Config.LOGTAG, "configured initial audio device: " + target
                    + " (was " + current + ")");
        }
        this.initialAudioDeviceConfigured.set(true);
    }

    private boolean selfManaged() {
        // The mode this call was created with — NOT the live setting, which the
        // user can flip mid-call (see selfManagedCall).
        return this.selfManagedCall;
    }

    public static boolean selfManagedAvailable(final Context context) {
        // NOTE: upstream excluded API 35 (Android 15) here over a self-managed
        // ConnectionService regression, which also hides the toggle there. We drop
        // that exclusion so the feature is available and the toggle is visible on
        // 15+, but default it OFF on 15+ (values-v35/defaults.xml) to match
        // upstream's effective behaviour — out of the box it stays on the legacy
        // AppRTC path, which routes Bluetooth fine. Android 14 and below default ON
        // (values/defaults.xml). Users on 15+ can opt in via Settings.
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && hasSystemFeature(context)
                && isDeviceModelSupported();
    }

    public static boolean selfManaged(final Context context) {
        return selfManagedAvailable(context) && new AppSettings(context).isCallIntegration();
    }

    public static boolean hasSystemFeature(final Context context) {
        final var packageManager = context.getPackageManager();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return packageManager.hasSystemFeature(PackageManager.FEATURE_TELECOM);
        } else {
            //noinspection deprecation
            return packageManager.hasSystemFeature(PackageManager.FEATURE_CONNECTION_SERVICE);
        }
    }

    private static boolean isDeviceModelSupported() {
        final var manufacturer = Strings.nullToEmpty(Build.MANUFACTURER).toLowerCase(Locale.ROOT);
        if (BROKEN_DEVICE_MODELS.contains(Build.DEVICE)) {
            return false;
        }
        if (BROKEN_MANUFACTURES_UP_TO_11.contains(manufacturer)
                && Build.VERSION.SDK_INT <= Build.VERSION_CODES.R) {
            return false;
        }
        // we only know of one Umidigi device (BISON_GT2_5G) that doesn't work (audio is not being
        // routed properly) However with those devices being extremely rare it's impossible to gauge
        // how many might be effected and no Naomi Wu around to clarify with the company directly
        if ("umidigi".equals(manufacturer) && Build.VERSION.SDK_INT <= Build.VERSION_CODES.S) {
            return false;
        }
        // SailfishOS's AppSupport do not support Call Integration
        return !Build.MODEL.endsWith("(AppSupport)");
    }

    public static boolean notSelfManaged(final Context context) {
        return !selfManaged(context);
    }

    public void setInitialAudioDevice(final AudioDevice audioDevice) {
        Log.d(Config.LOGTAG, "setInitialAudioDevice(" + audioDevice + ")");
        this.initialAudioDevice = audioDevice;
    }

    public void startAudioRouting() {
        this.isAudioRoutingRequested = true;
        if (selfManaged()) {
            // NOTE: must run on the main thread. configureInitialAudioDevice routes
            // via the Telecom CallEndpoint API and shares mutable state
            // (availableEndpoints / pendingUserAudioDevice) with the main-thread
            // endpoint callbacks. Running it off-main raced them — the glyph showed
            // Bluetooth but the audio never actually switched to the headset until
            // the user manually re-selected it.
            final var devices = getAudioDevices();
            if (devices.isEmpty()) {
                return;
            }
            configureInitialAudioDevice(devices);
            // Push the real current route to the UI now. If the initial Telecom
            // endpoint callback was dropped (delivered before our service bound),
            // no onCallEndpointChanged ever refreshes the glyph, so without this it
            // would stay on the earpiece guess while audio is on the headset/BT.
            onAudioDeviceChanged(getSelectedAudioDevice(), devices);
            return;
        }
        final var audioManager = requireAppRtcAudioManager();
        audioManager.executeOnMain(
                () -> {
                    audioManager.start();
                    this.onAudioDeviceChanged(
                            audioManager.getSelectedAudioDevice(), audioManager.getAudioDevices());
                });
    }

    private void destroyCallIntegration() {
        super.destroy();
        this.isDestroyed.set(true);
    }

    public boolean isDestroyed() {
        return this.isDestroyed.get();
    }

    public enum AudioDevice {
        NONE,
        SPEAKER_PHONE,
        WIRED_HEADSET,
        EARPIECE,
        BLUETOOTH,
        STREAMING
    }

    public static AudioDevice initialAudioDevice(final Set<Media> media) {
        if (Media.audioOnly(media)) {
            // For audio calls, earpiece is the default (headset/bluetooth handled at routing time)
            return AudioDevice.EARPIECE;
        } else {
            return AudioDevice.SPEAKER_PHONE;
        }
    }

    /**
     * Pick the best audio device from the available set based on priority:
     * Audio calls: 1. Wired headset, 2. Bluetooth, 3. Earpiece, 4. Speaker
     */
    public static AudioDevice pickByPriority(
            final Set<AudioDevice> available, final AudioDevice fallback) {
        if (available.contains(AudioDevice.WIRED_HEADSET)) return AudioDevice.WIRED_HEADSET;
        if (available.contains(AudioDevice.BLUETOOTH)) return AudioDevice.BLUETOOTH;
        if (available.contains(AudioDevice.EARPIECE)) return AudioDevice.EARPIECE;
        if (available.contains(AudioDevice.SPEAKER_PHONE)) return AudioDevice.SPEAKER_PHONE;
        return fallback;
    }

    /**
     * Pick the best audio device for video calls:
     * 1. Wired headset, 2. Bluetooth, 3. Speaker, 4. Earpiece
     */
    public static AudioDevice pickByPriorityVideo(
            final Set<AudioDevice> available, final AudioDevice fallback) {
        if (available.contains(AudioDevice.WIRED_HEADSET)) return AudioDevice.WIRED_HEADSET;
        if (available.contains(AudioDevice.BLUETOOTH)) return AudioDevice.BLUETOOTH;
        if (available.contains(AudioDevice.SPEAKER_PHONE)) return AudioDevice.SPEAKER_PHONE;
        if (available.contains(AudioDevice.EARPIECE)) return AudioDevice.EARPIECE;
        return fallback;
    }

    public interface Callback {
        void onCallIntegrationShowIncomingCallUi();

        void onCallIntegrationDisconnect();

        void onAudioDeviceChanged(
                CallIntegration.AudioDevice selectedAudioDevice,
                Set<CallIntegration.AudioDevice> availableAudioDevices);

        void onCallIntegrationReject();

        void onCallIntegrationAnswer();

        void onCallIntegrationSilence();

        void onCallIntegrationMicrophoneEnabled(boolean enabled);
    }
}

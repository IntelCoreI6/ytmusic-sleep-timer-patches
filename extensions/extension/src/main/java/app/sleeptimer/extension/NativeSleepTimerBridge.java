package app.sleeptimer.extension;

import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Bridge into YouTube Music's built-in sleep timer controller (resolved structurally at patch time
 * without hardcoded obfuscated names).
 */
@SuppressWarnings("unused")
public final class NativeSleepTimerBridge {
    private static final String TAG = "AutoSleepTimer";

    static final int STATE_UNKNOWN = -1;
    static final int STATE_INACTIVE = 0;
    static final int STATE_ACTIVE_TIMER = 1;
    static final int STATE_ACTIVE_END_OF_TRACK = 2;

    private static volatile boolean configured;
    private static volatile WeakReference<Object> controllerRef;

    private static volatile String controllerClassName;
    private static volatile String startMethodName;
    private static volatile String cancelMethodName;
    private static volatile String remainingMethodName;
    private static volatile String stateMethodName;

    private static volatile String playerProviderFieldName;
    private static volatile String providerGetMethodName;
    private static volatile String playerGetStateMethodName;
    private static volatile String stateGetResponseMethodName;
    private static volatile String isPodcastHelperClassName;
    private static volatile String isPodcastHelperMethodName;

    private static volatile Method cachedStartMethod;
    private static volatile Method cachedCancelMethod;
    private static volatile Method cachedRemainingMethod;
    private static volatile Method cachedStateMethod;
    private static volatile Method cachedDurationOfMillis;
    private static volatile Method cachedDurationToMillis;

    private static volatile Field cachedPlayerProviderField;
    private static volatile Method cachedProviderGetMethod;
    private static volatile Method cachedPlayerGetStateMethod;
    private static volatile Method cachedStateGetResponseMethod;
    private static volatile Method cachedIsPodcastMethod;

    private NativeSleepTimerBridge() {}

    /**
     * Called at patch time with pipe-delimited obfuscated symbols resolved structurally for the
     * target APK: controller|start|cancel|remaining|state|providerField|providerGet|playerGetState|
     * stateGetResponse|isPodcastClass|isPodcastMethod.
     */
    public static void configurePacked(String packed) {
        if (packed == null || packed.isEmpty()) return;
        String[] parts = packed.split("\\|", -1);
        if (parts.length < 5) return;
        configure(
            emptyToNull(parts[0]),
            emptyToNull(parts[1]),
            emptyToNull(parts[2]),
            emptyToNull(parts[3]),
            emptyToNull(parts[4]),
            parts.length > 5 ? emptyToNull(parts[5]) : null,
            parts.length > 6 ? emptyToNull(parts[6]) : null,
            parts.length > 7 ? emptyToNull(parts[7]) : null,
            parts.length > 8 ? emptyToNull(parts[8]) : null,
            parts.length > 9 ? emptyToNull(parts[9]) : null,
            parts.length > 10 ? emptyToNull(parts[10]) : null
        );
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    /**
     * Called at patch time with the resolved obfuscated symbols for the target APK.
     */
    public static void configure(
        String controllerClass,
        String startMethod,
        String cancelMethod,
        String remainingMethod,
        String stateMethod,
        String playerProviderField,
        String providerGetMethod,
        String playerGetStateMethod,
        String stateGetResponseMethod,
        String isPodcastHelperClass,
        String isPodcastHelperMethod
    ) {
        controllerClassName = controllerClass;
        startMethodName = startMethod;
        cancelMethodName = cancelMethod;
        remainingMethodName = remainingMethod;
        stateMethodName = stateMethod;
        playerProviderFieldName = playerProviderField;
        providerGetMethodName = providerGetMethod;
        playerGetStateMethodName = playerGetStateMethod;
        stateGetResponseMethodName = stateGetResponseMethod;
        isPodcastHelperClassName = isPodcastHelperClass;
        isPodcastHelperMethodName = isPodcastHelperMethod;
        configured = true;
        resolveReflection();
    }

    /**
     * Injected at the end of YouTube Music's sleep timer controller constructor.
     */
    public static void setController(Object controller) {
        if (controller == null) return;
        controllerRef = new WeakReference<>(controller);
        if (configured && cachedStartMethod == null) {
            resolveReflection();
        }
        AutoSleepTimerPatch.onNativeControllerReady();
    }

    static boolean isAvailable() {
        Object ctrl = getController();
        return configured && ctrl != null && cachedStartMethod != null
            && cachedCancelMethod != null && cachedStateMethod != null
            && cachedRemainingMethod != null && cachedDurationOfMillis != null
            && cachedDurationToMillis != null;
    }

    static boolean hasController() {
        return getController() != null;
    }

    static boolean isConfigured() {
        return configured;
    }

    static int getState() {
        Object ctrl = getController();
        Method stateMethod = cachedStateMethod;
        if (ctrl == null || stateMethod == null) return STATE_UNKNOWN;
        try {
            Object stateObj = stateMethod.invoke(ctrl);
            if (!(stateObj instanceof Enum<?>)) return STATE_UNKNOWN;
            String name = ((Enum<?>) stateObj).name();
            if ("INACTIVE".equals(name)) return STATE_INACTIVE;
            if ("ACTIVE_TIMER".equals(name)) return STATE_ACTIVE_TIMER;
            if ("ACTIVE_END_OF_TRACK".equals(name)) return STATE_ACTIVE_END_OF_TRACK;
            return STATE_UNKNOWN;
        } catch (Throwable t) {
            Log.w(TAG, "Native getState failed", t);
            return STATE_UNKNOWN;
        }
    }

    static long getRemainingMillis() {
        Object ctrl = getController();
        Method remainingMethod = cachedRemainingMethod;
        Method toMillis = cachedDurationToMillis;
        if (ctrl == null || remainingMethod == null || toMillis == null) return -1L;
        try {
            Object duration = remainingMethod.invoke(ctrl);
            if (duration == null) return 0L;
            Object millis = toMillis.invoke(duration);
            return millis instanceof Long ? Math.max(0L, (Long) millis) : -1L;
        } catch (Throwable t) {
            Log.w(TAG, "Native getRemainingMillis failed", t);
            return -1L;
        }
    }

    static boolean startTimerMillis(long durationMs) {
        Object ctrl = getController();
        Method startMethod = cachedStartMethod;
        Method ofMillis = cachedDurationOfMillis;
        if (ctrl == null || startMethod == null || ofMillis == null) return false;
        try {
            long safeMs = Math.max(1_000L, durationMs);
            Object duration = ofMillis.invoke(null, safeMs);
            if (duration == null) return false;
            startMethod.invoke(ctrl, duration);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Native startTimerMillis failed", t);
            return false;
        }
    }

    static boolean cancelTimer() {
        Object ctrl = getController();
        Method cancelMethod = cachedCancelMethod;
        if (ctrl == null || cancelMethod == null) return false;
        try {
            cancelMethod.invoke(ctrl);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Native cancelTimer failed", t);
            return false;
        }
    }

    /**
     * Queries YouTube Music's own MUSIC_VIDEO_TYPE_PODCAST_EPISODE check on the active
     * PlayerResponse, returning null if unavailable or not yet loaded.
     */
    static Boolean isCurrentItemPodcast() {
        Object ctrl = getController();
        Field providerField = cachedPlayerProviderField;
        Method providerGet = cachedProviderGetMethod;
        Method isPodcast = cachedIsPodcastMethod;
        if (ctrl == null || providerField == null || providerGet == null || isPodcast == null) {
            return null;
        }
        try {
            Object provider = providerField.get(ctrl);
            if (provider == null) return null;
            Object player = providerGet.invoke(provider);
            if (player == null) return null;

            Method playerGetState = cachedPlayerGetStateMethod;
            if (playerGetState == null) {
                playerGetState = player.getClass().getMethod(playerGetStateMethodName);
                cachedPlayerGetStateMethod = playerGetState;
            }
            Object playbackState = playerGetState.invoke(player);
            if (playbackState == null) return null;

            Method stateGetResp = cachedStateGetResponseMethod;
            if (stateGetResp == null) {
                stateGetResp = playbackState.getClass().getMethod(stateGetResponseMethodName);
                cachedStateGetResponseMethod = stateGetResp;
            }
            Object playerResponse = stateGetResp.invoke(playbackState);
            if (playerResponse == null) return null;

            Object result = isPodcast.invoke(null, playerResponse);
            return result instanceof Boolean ? (Boolean) result : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object getController() {
        WeakReference<Object> ref = controllerRef;
        return ref == null ? null : ref.get();
    }

    private static synchronized void resolveReflection() {
        if (!configured) return;
        try {
            Class<?> durationClass = Class.forName("j$.time.Duration");
            cachedDurationOfMillis = durationClass.getMethod("ofMillis", long.class);
            cachedDurationToMillis = durationClass.getMethod("toMillis");

            Class<?> ctrlClass = Class.forName(controllerClassName);
            Method start = ctrlClass.getDeclaredMethod(startMethodName, durationClass);
            start.setAccessible(true);
            Method cancel = ctrlClass.getDeclaredMethod(cancelMethodName);
            cancel.setAccessible(true);
            Method remaining = ctrlClass.getDeclaredMethod(remainingMethodName);
            remaining.setAccessible(true);
            Method state = ctrlClass.getDeclaredMethod(stateMethodName);
            state.setAccessible(true);

            cachedStartMethod = start;
            cachedCancelMethod = cancel;
            cachedRemainingMethod = remaining;
            cachedStateMethod = state;
        } catch (Throwable t) {
            Log.w(TAG, "Failed resolving native sleep timer controller methods", t);
            return;
        }

        // Optional: native MUSIC_VIDEO_TYPE_PODCAST_EPISODE lookup.
        if (playerProviderFieldName != null && providerGetMethodName != null
            && playerGetStateMethodName != null && stateGetResponseMethodName != null
            && isPodcastHelperClassName != null && isPodcastHelperMethodName != null) {
            try {
                Class<?> ctrlClass = Class.forName(controllerClassName);
                Field providerField = ctrlClass.getDeclaredField(playerProviderFieldName);
                providerField.setAccessible(true);
                Method providerGet = providerField.getType().getMethod(providerGetMethodName);
                Class<?> helperClass = Class.forName(isPodcastHelperClassName);
                Method helperMethod = null;
                for (Method m : helperClass.getDeclaredMethods()) {
                    if (m.getName().equals(isPodcastHelperMethodName)
                        && m.getParameterTypes().length == 1
                        && m.getReturnType() == boolean.class) {
                        m.setAccessible(true);
                        helperMethod = m;
                        break;
                    }
                }
                if (helperMethod != null) {
                    cachedPlayerProviderField = providerField;
                    cachedProviderGetMethod = providerGet;
                    cachedIsPodcastMethod = helperMethod;
                    // Resolve playerGetState / stateGetResponse lazily against the actual player object if needed.
                    Object ctrl = getController();
                    if (ctrl != null) {
                        Object provider = providerField.get(ctrl);
                        Object player = provider == null ? null : providerGet.invoke(provider);
                        if (player != null) {
                            Method pgs = player.getClass().getMethod(playerGetStateMethodName);
                            cachedPlayerGetStateMethod = pgs;
                            Object pbState = pgs.invoke(player);
                            if (pbState != null) {
                                cachedStateGetResponseMethod = pbState.getClass().getMethod(stateGetResponseMethodName);
                            }
                        }
                    }
                    // Fallback: also try resolving via class metadata when no instance exists yet.
                    if (cachedPlayerGetStateMethod == null || cachedStateGetResponseMethod == null) {
                        resolvePlayerResponseMethods(helperMethod.getParameterTypes()[0]);
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "Optional native podcast detector unavailable", t);
            }
        }
    }

    private static void resolvePlayerResponseMethods(Class<?> responseClass) {
        try {
            // Find the method returning PlaybackState on the player object via return type of providerGet if concrete.
            Class<?> playerClass = cachedProviderGetMethod == null ? null : cachedProviderGetMethod.getReturnType();
            if (playerClass != null && playerClass != Object.class && cachedPlayerGetStateMethod == null) {
                for (Method m : playerClass.getMethods()) {
                    if (m.getName().equals(playerGetStateMethodName) && m.getParameterTypes().length == 0) {
                        cachedPlayerGetStateMethod = m;
                        break;
                    }
                }
            }
            if (cachedPlayerGetStateMethod != null && cachedStateGetResponseMethod == null) {
                Class<?> stateClass = cachedPlayerGetStateMethod.getReturnType();
                for (Method m : stateClass.getMethods()) {
                    if (m.getName().equals(stateGetResponseMethodName)
                        && m.getParameterTypes().length == 0
                        && m.getReturnType().isAssignableFrom(responseClass)) {
                        cachedStateGetResponseMethod = m;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Will retry lazily once a live player instance exists.
        }
    }
}

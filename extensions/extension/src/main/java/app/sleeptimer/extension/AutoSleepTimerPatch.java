package app.sleeptimer.extension;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Calendar;
import java.util.Locale;

/** Runtime logic for the Automatic podcast sleep timer Morphe patch. */
@SuppressWarnings("unused")
public final class AutoSleepTimerPatch {
    private static final String TAG = "AutoSleepTimer";

    private static final int FLAG_PODCASTS_ONLY = 1;
    private static final int FLAG_PAUSE_RESETS_TIMER = 1 << 1;
    private static final int FLAG_DEBUG_LOGGING = 1 << 2;
    private static final int FLAG_USE_NATIVE_TIMER = 1 << 3;

    /** Short cooldown after auto-pausing to ignore synchronous STATE_PLAYING callbacks. */
    private static final long AUTO_PAUSE_COOLDOWN_MS = 5_000L;
    /** Brief recheck after metadata changes in case PlayerResponse updates slightly later. */
    private static final long PODCAST_RECHECK_DELAY_MS = 600L;

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();

    private static Context appContext;
    private static boolean prefsLoaded;

    private static WeakReference<MediaSession> sessionRef;
    private static MediaSession.Token sessionToken;
    private static MediaMetadata metadata;

    // Patch-time defaults (never overwritten by in-app edits).
    private static boolean defaultPodcastsOnly = true;
    private static boolean defaultPauseResetsTimer = false;
    private static boolean defaultDebugLogging;
    private static boolean defaultUseNativeTimer = true;
    private static int defaultStartMinuteOfDay = 22 * 60;
    private static int defaultEndMinuteOfDay = 6 * 60;
    private static int defaultDurationMinutes = 30;
    private static int defaultMinDurationMinutes;

    // Effective runtime settings (defaults overlaid with SharedPreferences overrides).
    private static boolean enabled = true;
    private static boolean podcastsOnly = true;
    private static boolean pauseResetsTimer = false;
    private static boolean debugLogging;
    private static boolean useNativeTimer = true;
    private static int startMinuteOfDay = 22 * 60;
    private static int endMinuteOfDay = 6 * 60;
    private static int durationMinutes = 30;
    private static int minDurationMinutes;

    private static Runnable cutoffRunnable;
    private static Runnable pauseRunnable;
    private static Runnable recheckRunnable;
    private static long pauseAtElapsedMs;
    private static long pausedRemainingMs;
    private static long lastAutoPauseElapsedMs;
    private static String activeShowKey;
    private static boolean timerRunning;
    private static boolean nativeAutoArmed;
    private static boolean nativeStartPending;
    private static boolean userDismissedForCurrentShow;

    static final class Snapshot {
        final boolean enabled;
        final boolean podcastsOnly;
        final boolean pauseResetsTimer;
        final boolean debugLogging;
        final boolean useNativeTimer;
        final boolean nativeAvailable;
        final int startMinuteOfDay;
        final int endMinuteOfDay;
        final int durationMinutes;
        final int minDurationMinutes;
        final String statusText;

        Snapshot(
            boolean enabled,
            boolean podcastsOnly,
            boolean pauseResetsTimer,
            boolean debugLogging,
            boolean useNativeTimer,
            boolean nativeAvailable,
            int startMinuteOfDay,
            int endMinuteOfDay,
            int durationMinutes,
            int minDurationMinutes,
            String statusText
        ) {
            this.enabled = enabled;
            this.podcastsOnly = podcastsOnly;
            this.pauseResetsTimer = pauseResetsTimer;
            this.debugLogging = debugLogging;
            this.useNativeTimer = useNativeTimer;
            this.nativeAvailable = nativeAvailable;
            this.startMinuteOfDay = startMinuteOfDay;
            this.endMinuteOfDay = endMinuteOfDay;
            this.durationMinutes = durationMinutes;
            this.minDurationMinutes = minDurationMinutes;
            this.statusText = statusText;
        }
    }

    private AutoSleepTimerPatch() {}

    /**
     * Called with values baked in at patch time from Morphe Manager.
     * Updates defaults only; any in-app overrides in SharedPreferences remain intact.
     */
    public static void configure(int startMinute, int endMinute, int duration, int minDuration, int flags) {
        synchronized (LOCK) {
            defaultStartMinuteOfDay = clamp(startMinute, 0, 1439);
            defaultEndMinuteOfDay = clamp(endMinute, 0, 1439);
            defaultDurationMinutes = clamp(duration, 1, 180);
            defaultMinDurationMinutes = clamp(minDuration, 0, 300);
            defaultPodcastsOnly = (flags & FLAG_PODCASTS_ONLY) != 0;
            defaultPauseResetsTimer = (flags & FLAG_PAUSE_RESETS_TIMER) != 0;
            defaultDebugLogging = (flags & FLAG_DEBUG_LOGGING) != 0;
            defaultUseNativeTimer = (flags & FLAG_USE_NATIVE_TIMER) != 0;

            if (!prefsLoaded) {
                applyDefaultsLocked();
                loadOverridesLocked(tryResolveContextLocked());
            }
        }
    }

    static void onNativeControllerReady() {
        final MediaSession sessionToEvaluate;
        synchronized (LOCK) {
            sessionToEvaluate = sessionRef == null ? null : sessionRef.get();
        }
        if (sessionToEvaluate != null) {
            runOnMain(() -> evaluate(sessionToEvaluate, null));
        }
    }

    static void attachContext(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            if (appContext == null) {
                appContext = app != null ? app : context;
            }
            if (!prefsLoaded) {
                loadOverridesLocked(appContext);
            }
        }
    }

    static Snapshot getSnapshot(Context context) {
        attachContext(context);
        synchronized (LOCK) {
            return new Snapshot(
                enabled,
                podcastsOnly,
                pauseResetsTimer,
                debugLogging,
                useNativeTimer,
                NativeSleepTimerBridge.isAvailable(),
                startMinuteOfDay,
                endMinuteOfDay,
                durationMinutes,
                minDurationMinutes,
                buildStatusTextLocked()
            );
        }
    }

    static void updateBoolean(Context context, String key, boolean value) {
        attachContext(context);
        try {
            SharedPreferences prefs = AutoSleepTimerSettings.openPrefs(appContext);
            if (prefs != null) {
                prefs.edit().putBoolean(key, value).apply();
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed saving preference " + key, t);
        }

        MediaSession sessionToEvaluate = null;
        synchronized (LOCK) {
            switch (key) {
                case AutoSleepTimerSettings.KEY_ENABLED:
                    enabled = value;
                    if (!value) {
                        cancelPendingLocked("disabled in settings", true);
                    }
                    break;
                case AutoSleepTimerSettings.KEY_PODCASTS_ONLY:
                    podcastsOnly = value;
                    break;
                case AutoSleepTimerSettings.KEY_PAUSE_RESETS_TIMER:
                    pauseResetsTimer = value;
                    if (value && !timerRunning) {
                        pausedRemainingMs = 0L;
                    }
                    break;
                case AutoSleepTimerSettings.KEY_DEBUG_LOGGING:
                    debugLogging = value;
                    break;
                case AutoSleepTimerSettings.KEY_USE_NATIVE_TIMER:
                    if (useNativeTimer != value) {
                        cancelPendingLocked("timer mode changed in settings", false);
                        userDismissedForCurrentShow = false;
                        useNativeTimer = value;
                    }
                    break;
                default:
                    return;
            }
            sessionToEvaluate = sessionRef == null ? null : sessionRef.get();
        }
        if (enabled && sessionToEvaluate != null) {
            evaluate(sessionToEvaluate, null);
        }
    }

    static void updateInt(Context context, String key, int value) {
        attachContext(context);
        int clamped;
        MediaSession sessionToEvaluate = null;
        synchronized (LOCK) {
            switch (key) {
                case AutoSleepTimerSettings.KEY_START_MINUTE:
                    clamped = clamp(value, 0, 1439);
                    startMinuteOfDay = clamped;
                    cancelCutoffLocked();
                    break;
                case AutoSleepTimerSettings.KEY_END_MINUTE:
                    clamped = clamp(value, 0, 1439);
                    endMinuteOfDay = clamped;
                    cancelCutoffLocked();
                    break;
                case AutoSleepTimerSettings.KEY_DURATION_MINUTES:
                    clamped = clamp(value, 1, 180);
                    durationMinutes = clamped;
                    // Re-arm immediately with the newly selected duration.
                    cancelTimerLocked("duration changed in settings", false);
                    break;
                case AutoSleepTimerSettings.KEY_MIN_DURATION_MINUTES:
                    clamped = clamp(value, 0, 300);
                    minDurationMinutes = clamped;
                    break;
                default:
                    return;
            }
            sessionToEvaluate = sessionRef == null ? null : sessionRef.get();
        }

        try {
            SharedPreferences prefs = AutoSleepTimerSettings.openPrefs(appContext);
            if (prefs != null) {
                prefs.edit().putInt(key, clamped).apply();
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed saving preference " + key, t);
        }

        if (sessionToEvaluate != null) {
            evaluate(sessionToEvaluate, null);
        }
    }

    static void resetOverrides(Context context) {
        attachContext(context);
        try {
            SharedPreferences prefs = AutoSleepTimerSettings.openPrefs(appContext);
            if (prefs != null) {
                prefs.edit().clear().apply();
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed clearing preferences", t);
        }

        MediaSession sessionToEvaluate = null;
        synchronized (LOCK) {
            applyDefaultsLocked();
            userDismissedForCurrentShow = false;
            cancelPendingLocked("settings reset to defaults", false);
            sessionToEvaluate = sessionRef == null ? null : sessionRef.get();
        }
        if (sessionToEvaluate != null) {
            evaluate(sessionToEvaluate, null);
        }
    }

    private static void applyDefaultsLocked() {
        enabled = true;
        podcastsOnly = defaultPodcastsOnly;
        pauseResetsTimer = defaultPauseResetsTimer;
        debugLogging = defaultDebugLogging;
        useNativeTimer = defaultUseNativeTimer;
        startMinuteOfDay = defaultStartMinuteOfDay;
        endMinuteOfDay = defaultEndMinuteOfDay;
        durationMinutes = defaultDurationMinutes;
        minDurationMinutes = defaultMinDurationMinutes;
    }

    private static void loadOverridesLocked(Context context) {
        if (context == null) return;
        SharedPreferences prefs = AutoSleepTimerSettings.openPrefs(context);
        if (prefs == null) return;
        prefsLoaded = true;
        enabled = safeGetBoolean(prefs, AutoSleepTimerSettings.KEY_ENABLED, true);
        podcastsOnly = safeGetBoolean(prefs, AutoSleepTimerSettings.KEY_PODCASTS_ONLY, defaultPodcastsOnly);
        pauseResetsTimer = safeGetBoolean(prefs, AutoSleepTimerSettings.KEY_PAUSE_RESETS_TIMER, defaultPauseResetsTimer);
        debugLogging = safeGetBoolean(prefs, AutoSleepTimerSettings.KEY_DEBUG_LOGGING, defaultDebugLogging);
        useNativeTimer = safeGetBoolean(prefs, AutoSleepTimerSettings.KEY_USE_NATIVE_TIMER, defaultUseNativeTimer);
        startMinuteOfDay = clamp(safeGetInt(prefs, AutoSleepTimerSettings.KEY_START_MINUTE, defaultStartMinuteOfDay), 0, 1439);
        endMinuteOfDay = clamp(safeGetInt(prefs, AutoSleepTimerSettings.KEY_END_MINUTE, defaultEndMinuteOfDay), 0, 1439);
        durationMinutes = clamp(safeGetInt(prefs, AutoSleepTimerSettings.KEY_DURATION_MINUTES, defaultDurationMinutes), 1, 180);
        minDurationMinutes = clamp(safeGetInt(prefs, AutoSleepTimerSettings.KEY_MIN_DURATION_MINUTES, defaultMinDurationMinutes), 0, 300);
    }

    private static Context tryResolveContextLocked() {
        if (appContext != null) return appContext;
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Method currentApplication = activityThread.getMethod("currentApplication");
            Object app = currentApplication.invoke(null);
            if (app instanceof Context) {
                appContext = ((Context) app).getApplicationContext();
                if (appContext == null) {
                    appContext = (Context) app;
                }
            }
        } catch (Throwable ignored) {
            // Will retry when settings screen opens or on a later metadata update.
        }
        return appContext;
    }

    private static String buildStatusTextLocked() {
        if (!enabled) return "Disabled";
        if (useNativeTimer && NativeSleepTimerBridge.isAvailable()) {
            int nativeState = NativeSleepTimerBridge.getState();
            if (nativeState == NativeSleepTimerBridge.STATE_ACTIVE_TIMER) {
                long remMs = NativeSleepTimerBridge.getRemainingMillis();
                if (remMs >= 0L) {
                    return "Active (built-in): " + formatRemaining(remMs / 1000L) + " remaining";
                }
                return "Active (built-in timer)";
            }
            if (nativeState == NativeSleepTimerBridge.STATE_ACTIVE_END_OF_TRACK) {
                return "Active (built-in: End of track)";
            }
            if (pausedRemainingMs > 0L) {
                return "Paused: " + formatRemaining(pausedRemainingMs / 1000L) + " remaining";
            }
            if (userDismissedForCurrentShow) {
                return "Cancelled manually for this show";
            }
            long waitMs = millisUntilWindowStartLocked();
            if (waitMs > 0L) {
                return "Waiting until " + AutoSleepTimerSettings.formatMinute(startMinuteOfDay);
            }
            return "Ready (" + durationMinutes + " min • built-in)";
        }
        if (timerRunning) {
            long secs = Math.max(0L, (pauseAtElapsedMs - SystemClock.elapsedRealtime()) / 1000L);
            return "Active (fallback): " + formatRemaining(secs) + " remaining";
        }
        if (pausedRemainingMs > 0L) {
            return "Paused: " + formatRemaining(pausedRemainingMs / 1000L) + " remaining";
        }
        long waitMs = millisUntilWindowStartLocked();
        if (waitMs > 0L) {
            return "Waiting until " + AutoSleepTimerSettings.formatMinute(startMinuteOfDay);
        }
        return "Ready (" + durationMinutes + " min • fallback)";
    }

    private static String formatRemaining(long totalSeconds) {
        long minutes = totalSeconds / 60L;
        long seconds = totalSeconds % 60L;
        if (minutes > 0L) {
            return minutes + "m " + seconds + "s";
        }
        return seconds + "s";
    }

    /** Called immediately before YouTube Music publishes metadata to Android's MediaSession. */
    public static void onSetMetadata(MediaSession mediaSession, MediaMetadata currentMetadata) {
        if (mediaSession == null) return;
        MediaSession.Token incomingToken = safeGetToken(mediaSession);
        if (incomingToken == null) return;

        boolean isPodcastItem;
        synchronized (LOCK) {
            if (!prefsLoaded) {
                loadOverridesLocked(tryResolveContextLocked());
            }

            if (sessionToken == null || !sessionToken.equals(incomingToken)) {
                cancelPendingLocked("session changed", true);
                sessionRef = new WeakReference<>(mediaSession);
                sessionToken = incomingToken;
            } else {
                sessionRef = new WeakReference<>(mediaSession);
            }

            metadata = currentMetadata;
            if (currentMetadata == null) {
                cancelCutoffLocked();
                pauseOrCancelTimerLocked("metadata cleared");
                return;
            }

            if (debugLogging) {
                logMetadataLocked(currentMetadata);
            }
            if (!enabled) {
                cancelPendingLocked("disabled in settings", true);
                return;
            }

            isPodcastItem = isPodcastLocked(currentMetadata);
            if (!podcastsOnly || isPodcastItem) {
                String newShowKey = extractShowKey(currentMetadata);
                if (newShowKey != null) {
                    if (activeShowKey != null && !activeShowKey.equals(newShowKey)) {
                        userDismissedForCurrentShow = false;
                        cancelPendingLocked("new show (" + activeShowKey + " -> " + newShowKey + ")", true);
                    }
                    activeShowKey = newShowKey;
                }
            } else {
                // PlayerResponse may lag behind MediaSession metadata; recheck shortly.
                schedulePodcastRecheckLocked();
            }
        }

        if (debugLogging) {
            log("onSetMetadata: isPodcast=" + isPodcastItem + ", showKey=" + activeShowKey
                + ", nativeAvailable=" + NativeSleepTimerBridge.isAvailable());
        }
        evaluate(mediaSession, null);
    }

    /** Called immediately before YouTube Music publishes a playback state update. */
    public static void onPlaybackState(MediaSession mediaSession, PlaybackState state) {
        if (mediaSession == null) return;
        evaluate(mediaSession, state);
    }

    private static void evaluate(MediaSession callerSession, PlaybackState suppliedState) {
        final MediaSession activeSession;
        final MediaMetadata currentMetadata;
        final boolean onlyPodcasts;
        final boolean podcastMatch;

        synchronized (LOCK) {
            if (!prefsLoaded) {
                loadOverridesLocked(tryResolveContextLocked());
            }
            if (!enabled) {
                cancelPendingLocked("disabled in settings", true);
                return;
            }

            MediaSession storedSession = sessionRef == null ? null : sessionRef.get();
            MediaSession.Token callerToken = callerSession == null ? null : safeGetToken(callerSession);

            if (callerSession != null && callerToken != null) {
                if (sessionToken != null && !sessionToken.equals(callerToken)) {
                    // Ignore state updates from unrelated/secondary MediaSessions (e.g. Cast).
                    return;
                }
                activeSession = callerSession;
                if (storedSession == null) {
                    sessionRef = new WeakReference<>(callerSession);
                    sessionToken = callerToken;
                }
            } else {
                activeSession = storedSession;
            }

            currentMetadata = metadata;
            if (activeSession == null || currentMetadata == null) {
                return;
            }

            onlyPodcasts = podcastsOnly;
            podcastMatch = !onlyPodcasts || isPodcastLocked(currentMetadata);
            if (!podcastMatch) {
                cancelPendingLocked("non-podcast item", true);
                return;
            }
        }

        PlaybackState state = suppliedState;
        if (state == null) {
            try {
                state = activeSession.getController().getPlaybackState();
            } catch (RuntimeException ignored) {
                return;
            }
        }
        if (state == null) return;

        int playbackState = state.getState();
        if (isPausedOrStopped(playbackState)) {
            synchronized (LOCK) {
                cancelCutoffLocked();
                pauseOrCancelTimerLocked("playback paused/stopped (state=" + playbackState + ")");
            }
            return;
        }

        if (playbackState != PlaybackState.STATE_PLAYING) {
            // Keep existing timers intact during buffering, connecting, seeking, or track skips.
            return;
        }

        long nowElapsed = SystemClock.elapsedRealtime();
        final boolean useNative;
        final long durationToArmMs;
        final boolean resumed;
        synchronized (LOCK) {
            if (!enabled) {
                cancelPendingLocked("disabled in settings", true);
                return;
            }
            if (lastAutoPauseElapsedMs != 0L && nowElapsed - lastAutoPauseElapsedMs < AUTO_PAUSE_COOLDOWN_MS) {
                return;
            }

            long delayUntilWindowStart = millisUntilWindowStartLocked();
            if (delayUntilWindowStart > 0L) {
                // Outside the active window: wait until window start (clear any stale auto sleep timer).
                cancelTimerLocked("outside active window", true);
                scheduleCutoffLocked(delayUntilWindowStart);
                return;
            }

            cancelCutoffLocked();

            useNative = useNativeTimer && NativeSleepTimerBridge.isAvailable();
            if (useNative) {
                if (userDismissedForCurrentShow) {
                    return;
                }
                int nativeState = NativeSleepTimerBridge.getState();
                if (nativeState == NativeSleepTimerBridge.STATE_ACTIVE_TIMER
                    || nativeState == NativeSleepTimerBridge.STATE_ACTIVE_END_OF_TRACK) {
                    // Already running (either armed by us or manually configured by the user): leave it alone.
                    return;
                }
                if (nativeStartPending) {
                    return;
                }
                if (nativeAutoArmed) {
                    // Was armed by us and is now INACTIVE while still playing this show:
                    // the user manually cancelled it inside YouTube Music.
                    nativeAutoArmed = false;
                    pausedRemainingMs = 0L;
                    userDismissedForCurrentShow = true;
                    if (debugLogging) {
                        log("Built-in timer was cancelled manually; skipping re-arm for this show");
                    }
                    return;
                }
                durationToArmMs = pausedRemainingMs > 0L ? pausedRemainingMs : durationMinutes * 60_000L;
                resumed = pausedRemainingMs > 0L;
                pausedRemainingMs = 0L;
                nativeAutoArmed = true;
                nativeStartPending = true;
                final long armMs = durationToArmMs;
                final boolean wasResumed = resumed;
                final String show = activeShowKey;
                runOnMain(() -> {
                    synchronized (LOCK) {
                        if (!enabled || !nativeAutoArmed || userDismissedForCurrentShow) {
                            nativeStartPending = false;
                            return;
                        }
                    }
                    boolean ok = NativeSleepTimerBridge.startTimerMillis(armMs);
                    synchronized (LOCK) {
                        nativeStartPending = false;
                        if (!ok) {
                            nativeAutoArmed = false;
                        }
                    }
                    if (ok && debugLogging) {
                        log((wasResumed ? "Built-in timer resumed with " : "Built-in timer started for ")
                            + (armMs / 1000L) + "s" + (show != null ? " (show=" + show + ")" : ""));
                    }
                });
                return;
            }

            if (timerRunning) {
                if (nowElapsed >= pauseAtElapsedMs) {
                    // Catch up immediately if Doze delayed the Handler callback past the deadline.
                    triggerPauseLocked(activeSession, "caught up past deadline");
                }
                return;
            }

            durationToArmMs = pausedRemainingMs > 0L ? pausedRemainingMs : durationMinutes * 60_000L;
            resumed = pausedRemainingMs > 0L;
            pausedRemainingMs = 0L;
            pauseAtElapsedMs = nowElapsed + durationToArmMs;
            timerRunning = true;
            final long scheduledDeadline = pauseAtElapsedMs;
            final MediaSession.Token expectedToken = sessionToken;

            Runnable task = new Runnable() {
                @Override
                public void run() {
                    handlePauseTick(expectedToken, scheduledDeadline, this);
                }
            };
            pauseRunnable = task;
            HANDLER.postDelayed(task, durationToArmMs);
            if (debugLogging) {
                log((resumed ? "Fallback timer resumed with " : "Fallback timer armed for ")
                    + (durationToArmMs / 1000L) + "s" + (activeShowKey != null ? " (show=" + activeShowKey + ")" : ""));
            }
        }
    }

    private static void handlePauseTick(MediaSession.Token expectedToken, long deadlineElapsedMs, Runnable self) {
        MediaSession sessionToPause = null;
        synchronized (LOCK) {
            if (pauseRunnable != self) return;
            if (!enabled) {
                cancelTimerLocked("disabled in settings", true);
                return;
            }
            if (expectedToken == null || !expectedToken.equals(sessionToken)) {
                cancelTimerLocked("token changed before pause", true);
                return;
            }

            long remaining = deadlineElapsedMs - SystemClock.elapsedRealtime();
            if (remaining > 500L) {
                // Reschedule if the callback arrived early.
                HANDLER.postDelayed(self, remaining);
                return;
            }

            MediaSession active = sessionRef == null ? null : sessionRef.get();
            pauseRunnable = null;
            timerRunning = false;
            pauseAtElapsedMs = 0L;
            pausedRemainingMs = 0L;

            if (active == null) {
                if (debugLogging) log("Session released before pause");
                return;
            }

            if (podcastsOnly && (metadata == null || !isPodcastLocked(metadata))) {
                if (debugLogging) log("Skipping pause: current item is no longer a podcast");
                return;
            }

            if (millisUntilWindowStartLocked() > 0L) {
                if (debugLogging) log("Skipping pause: left active window");
                return;
            }

            sessionToPause = active;
        }

        // Check playback state outside LOCK to avoid calling into binder code while holding the monitor.
        try {
            PlaybackState state = sessionToPause.getController().getPlaybackState();
            if (state != null && isPausedOrStopped(state.getState())) {
                if (debugLogging) log("Skipping pause: playback already paused/stopped");
                return;
            }
            synchronized (LOCK) {
                lastAutoPauseElapsedMs = SystemClock.elapsedRealtime();
            }
            sessionToPause.getController().getTransportControls().pause();
            if (debugLogging) log("Playback paused by automatic sleep timer");
        } catch (RuntimeException e) {
            if (debugLogging) log("Failed to pause session: " + e.getMessage());
        }
    }

    private static void triggerPauseLocked(MediaSession activeSession, String reason) {
        cancelTimerLocked(reason, false);
        pausedRemainingMs = 0L;
        final MediaSession target = activeSession;
        final MediaSession.Token expectedToken = sessionToken;
        lastAutoPauseElapsedMs = SystemClock.elapsedRealtime();
        HANDLER.post(() -> {
            synchronized (LOCK) {
                if (!enabled || expectedToken == null || !expectedToken.equals(sessionToken)) return;
            }
            try {
                target.getController().getTransportControls().pause();
                if (debugLogging) log("Playback paused (" + reason + ")");
            } catch (RuntimeException e) {
                if (debugLogging) log("Failed to pause session: " + e.getMessage());
            }
        });
    }

    private static void scheduleCutoffLocked(long delayMs) {
        cancelCutoffLocked();
        final MediaSession.Token expectedToken = sessionToken;
        Runnable task = new Runnable() {
            @Override
            public void run() {
                MediaSession session;
                synchronized (LOCK) {
                    if (cutoffRunnable != this) return;
                    cutoffRunnable = null;
                    if (!enabled || expectedToken == null || !expectedToken.equals(sessionToken)) return;
                    long remaining = millisUntilWindowStartLocked();
                    if (remaining > 500L) {
                        cutoffRunnable = this;
                        HANDLER.postDelayed(this, remaining);
                        return;
                    }
                    session = sessionRef == null ? null : sessionRef.get();
                }
                if (session != null) {
                    evaluate(session, null);
                }
            }
        };
        cutoffRunnable = task;
        HANDLER.postDelayed(task, delayMs);
        if (debugLogging) {
            log("Waiting " + (delayMs / 1000L) + "s until active window start");
        }
    }

    /**
     * Returns 0 when inside the configured local-time window, otherwise milliseconds until the
     * next window start. Properly handles overnight windows (e.g. 22:00–06:00).
     */
    private static long millisUntilWindowStartLocked() {
        if (startMinuteOfDay == endMinuteOfDay) return 0L;

        Calendar now = Calendar.getInstance();
        int currentMinute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);

        boolean inWindow;
        if (startMinuteOfDay < endMinuteOfDay) {
            inWindow = currentMinute >= startMinuteOfDay && currentMinute < endMinuteOfDay;
        } else {
            // Cross-midnight window (e.g. 22:00 -> 06:00)
            inWindow = currentMinute >= startMinuteOfDay || currentMinute < endMinuteOfDay;
        }
        if (inWindow) return 0L;

        Calendar target = (Calendar) now.clone();
        target.set(Calendar.HOUR_OF_DAY, startMinuteOfDay / 60);
        target.set(Calendar.MINUTE, startMinuteOfDay % 60);
        target.set(Calendar.SECOND, 0);
        target.set(Calendar.MILLISECOND, 0);
        if (target.getTimeInMillis() <= now.getTimeInMillis()) {
            target.add(Calendar.DAY_OF_YEAR, 1);
        }
        return Math.max(0L, target.getTimeInMillis() - now.getTimeInMillis());
    }

    private static boolean isPausedOrStopped(int state) {
        return state == PlaybackState.STATE_PAUSED
            || state == PlaybackState.STATE_STOPPED
            || state == PlaybackState.STATE_NONE
            || state == PlaybackState.STATE_ERROR;
    }

    /**
     * Detects podcasts using YouTube Music's own MUSIC_VIDEO_TYPE_PODCAST_EPISODE check first,
     * then explicit MediaMetadata markers, and finally the optional minimum-duration fallback.
     */
    private static boolean isPodcastLocked(MediaMetadata value) {
        if (value == null) return false;

        Boolean nativeResult = NativeSleepTimerBridge.isCurrentItemPodcast();
        if (nativeResult != null && nativeResult) return true;

        String genre = safeGetString(value, MediaMetadata.METADATA_KEY_GENRE);
        if (containsPodcastWord(genre)) return true;

        String mediaId = safeGetString(value, MediaMetadata.METADATA_KEY_MEDIA_ID);
        if (mediaId != null && mediaId.toUpperCase(Locale.ROOT).startsWith("MPSP")) return true;

        String mediaUri = safeGetString(value, MediaMetadata.METADATA_KEY_MEDIA_URI);
        if (mediaUri != null) {
            String uri = mediaUri.toLowerCase(Locale.ROOT);
            if (uri.contains("/podcast/") || uri.contains("list=mpsp")) return true;
        }

        Bundle extras = null;
        try {
            MediaDescription description = value.getDescription();
            if (description != null) extras = description.getExtras();
        } catch (RuntimeException ignored) {
            // Fall through to duration check.
        }

        if (extras != null) {
            for (String key : extras.keySet()) {
                if (key == null) continue;
                String normalizedKey = key.toLowerCase(Locale.ROOT);
                Object item;
                try {
                    item = extras.get(key);
                } catch (RuntimeException ignored) {
                    continue;
                }
                if (normalizedKey.contains("podcast") && isTruthy(item)) return true;
                if ((normalizedKey.contains("type") || normalizedKey.contains("category")
                    || normalizedKey.contains("content")) && containsPodcastWord(String.valueOf(item))) {
                    return true;
                }
            }
        }

        if (minDurationMinutes > 0) {
            long durationMs = safeGetLong(value, MediaMetadata.METADATA_KEY_DURATION);
            if (durationMs >= minDurationMinutes * 60_000L) {
                return true;
            }
        }
        return false;
    }

    private static void schedulePodcastRecheckLocked() {
        cancelRecheckLocked();
        final MediaSession.Token expectedToken = sessionToken;
        Runnable task = new Runnable() {
            @Override
            public void run() {
                MediaSession session;
                synchronized (LOCK) {
                    if (recheckRunnable != this) return;
                    recheckRunnable = null;
                    if (!enabled || expectedToken == null || !expectedToken.equals(sessionToken)) return;
                    session = sessionRef == null ? null : sessionRef.get();
                }
                if (session != null) {
                    evaluate(session, null);
                }
            }
        };
        recheckRunnable = task;
        HANDLER.postDelayed(task, PODCAST_RECHECK_DELAY_MS);
    }

    private static void cancelRecheckLocked() {
        if (recheckRunnable != null) {
            HANDLER.removeCallbacks(recheckRunnable);
            recheckRunnable = null;
        }
    }

    private static void runOnMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            HANDLER.post(action);
        }
    }

    private static boolean isTruthy(Object value) {
        if (value == null) return false;
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof Number) {
            double d = ((Number) value).doubleValue();
            return !Double.isNaN(d) && d != 0.0;
        }
        if (value instanceof String) {
            String s = ((String) value).trim().toLowerCase(Locale.ROOT);
            return !s.isEmpty() && !"false".equals(s) && !"0".equals(s) && !"no".equals(s);
        }
        return true;
    }

    private static boolean containsPodcastWord(String value) {
        if (value == null) return false;
        String lower = value.toLowerCase(Locale.ROOT);
        return lower.contains("podcast") || lower.contains("episode");
    }

    private static void logMetadataLocked(MediaMetadata value) {
        StringBuilder sb = new StringBuilder("Metadata: ");
        sb.append("genre=").append(safeGetString(value, MediaMetadata.METADATA_KEY_GENRE));
        sb.append(", mediaId=").append(safeGetString(value, MediaMetadata.METADATA_KEY_MEDIA_ID));
        sb.append(", mediaUri=").append(safeGetString(value, MediaMetadata.METADATA_KEY_MEDIA_URI));
        sb.append(", durationMs=").append(safeGetLong(value, MediaMetadata.METADATA_KEY_DURATION));
        try {
            sb.append(", metadataKeys=").append(value.keySet());
        } catch (RuntimeException ignored) {
            sb.append(", metadataKeys=<error>");
        }
        try {
            MediaDescription description = value.getDescription();
            Bundle extras = description == null ? null : description.getExtras();
            if (extras != null && !extras.isEmpty()) {
                sb.append(", extras={");
                boolean first = true;
                for (String key : extras.keySet()) {
                    if (!first) sb.append(", ");
                    first = false;
                    Object item;
                    try {
                        item = extras.get(key);
                    } catch (RuntimeException ignored) {
                        item = "<unreadable>";
                    }
                    sb.append(key).append('=').append(item);
                }
                sb.append('}');
            }
        } catch (RuntimeException ignored) {
            sb.append(", extras=<error>");
        }
        log(sb.toString());
    }

    /**
     * Derives a stable identifier for the current podcast show so switching episodes within
     * the same show preserves the timer while starting a different show resets it.
     */
    private static String extractShowKey(MediaMetadata value) {
        if (value == null) return null;

        String mediaUri = safeGetString(value, MediaMetadata.METADATA_KEY_MEDIA_URI);
        if (mediaUri != null) {
            String lower = mediaUri.toLowerCase(Locale.ROOT);
            int listIdx = lower.indexOf("list=");
            if (listIdx >= 0) {
                String tail = lower.substring(listIdx + 5);
                int ampIdx = tail.indexOf('&');
                String listId = (ampIdx >= 0 ? tail.substring(0, ampIdx) : tail).trim();
                if (!listId.isEmpty()) return "list:" + listId;
            }
            int podcastIdx = lower.indexOf("/podcast/");
            if (podcastIdx >= 0) {
                String tail = lower.substring(podcastIdx + 9);
                int endIdx = tail.length();
                int slashIdx = tail.indexOf('/');
                int queryIdx = tail.indexOf('?');
                if (slashIdx >= 0) endIdx = Math.min(endIdx, slashIdx);
                if (queryIdx >= 0) endIdx = Math.min(endIdx, queryIdx);
                String podcastId = tail.substring(0, endIdx).trim();
                if (!podcastId.isEmpty()) return "podcast:" + podcastId;
            }
        }

        String mediaId = safeGetString(value, MediaMetadata.METADATA_KEY_MEDIA_ID);
        if (mediaId != null && mediaId.toUpperCase(Locale.ROOT).startsWith("MPSP")) {
            return "mpsp:" + mediaId.trim().toLowerCase(Locale.ROOT);
        }

        String album = safeGetString(value, MediaMetadata.METADATA_KEY_ALBUM);
        if (album != null && !album.trim().isEmpty()) {
            return "album:" + album.trim().toLowerCase(Locale.ROOT);
        }

        String albumArtist = safeGetString(value, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        if (albumArtist != null && !albumArtist.trim().isEmpty()) {
            return "albumArtist:" + albumArtist.trim().toLowerCase(Locale.ROOT);
        }

        String artist = safeGetString(value, MediaMetadata.METADATA_KEY_ARTIST);
        if (artist != null && !artist.trim().isEmpty()) {
            return "artist:" + artist.trim().toLowerCase(Locale.ROOT);
        }

        return null;
    }

    private static void cancelCutoffLocked() {
        if (cutoffRunnable != null) {
            HANDLER.removeCallbacks(cutoffRunnable);
            cutoffRunnable = null;
        }
    }

    private static void pauseOrCancelTimerLocked(String reason) {
        if (nativeAutoArmed && NativeSleepTimerBridge.isAvailable()) {
            nativeStartPending = false;
            int nativeState = NativeSleepTimerBridge.getState();
            if (nativeState == NativeSleepTimerBridge.STATE_ACTIVE_TIMER) {
                if (pauseResetsTimer) {
                    pausedRemainingMs = 0L;
                    nativeAutoArmed = false;
                    runOnMain(NativeSleepTimerBridge::cancelTimer);
                    if (debugLogging) log("Built-in timer cancelled on pause (" + reason + ")");
                } else {
                    long remaining = NativeSleepTimerBridge.getRemainingMillis();
                    pausedRemainingMs = remaining > 1_000L ? remaining : 0L;
                    nativeAutoArmed = false;
                    runOnMain(NativeSleepTimerBridge::cancelTimer);
                    if (debugLogging) {
                        log("Built-in timer paused with " + (pausedRemainingMs / 1000L) + "s remaining (" + reason + ")");
                    }
                }
                return;
            }
            if (nativeState == NativeSleepTimerBridge.STATE_INACTIVE) {
                nativeAutoArmed = false;
            }
        }

        if (!timerRunning) return;
        if (pauseResetsTimer) {
            cancelTimerLocked(reason, false);
            pausedRemainingMs = 0L;
            return;
        }
        long remaining = Math.max(0L, pauseAtElapsedMs - SystemClock.elapsedRealtime());
        pausedRemainingMs = remaining > 1_000L ? remaining : 0L;
        if (pauseRunnable != null) {
            HANDLER.removeCallbacks(pauseRunnable);
            pauseRunnable = null;
        }
        pauseAtElapsedMs = 0L;
        timerRunning = false;
        if (debugLogging) {
            log("Fallback timer paused with " + (pausedRemainingMs / 1000L) + "s remaining (" + reason + ")");
        }
    }

    private static void cancelTimerLocked(String reason, boolean resetShow) {
        nativeStartPending = false;
        if (nativeAutoArmed) {
            nativeAutoArmed = false;
            runOnMain(NativeSleepTimerBridge::cancelTimer);
            if (debugLogging) {
                log("Built-in timer cancelled: " + reason);
            }
        }
        if (pauseRunnable != null) {
            HANDLER.removeCallbacks(pauseRunnable);
            pauseRunnable = null;
            if (debugLogging) {
                log("Fallback timer cancelled: " + reason);
            }
        }
        pauseAtElapsedMs = 0L;
        pausedRemainingMs = 0L;
        timerRunning = false;
        if (resetShow) {
            activeShowKey = null;
        }
    }

    private static void cancelPendingLocked(String reason, boolean resetShow) {
        cancelCutoffLocked();
        cancelRecheckLocked();
        cancelTimerLocked(reason, resetShow);
    }

    private static boolean safeGetBoolean(SharedPreferences prefs, String key, boolean fallback) {
        try {
            return prefs.getBoolean(key, fallback);
        } catch (ClassCastException ignored) {
            return fallback;
        }
    }

    private static int safeGetInt(SharedPreferences prefs, String key, int fallback) {
        try {
            return prefs.getInt(key, fallback);
        } catch (ClassCastException ignored) {
            return fallback;
        }
    }

    private static MediaSession.Token safeGetToken(MediaSession mediaSession) {
        try {
            return mediaSession.getSessionToken();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String safeGetString(MediaMetadata value, String key) {
        try {
            return value.getString(key);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static long safeGetLong(MediaMetadata value, String key) {
        try {
            return value.getLong(key);
        } catch (RuntimeException ignored) {
            return -1L;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void log(String message) {
        Log.d(TAG, message);
    }
}

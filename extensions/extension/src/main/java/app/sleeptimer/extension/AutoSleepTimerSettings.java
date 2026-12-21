package app.sleeptimer.extension;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.preference.Preference;
import android.preference.PreferenceCategory;
import android.preference.PreferenceFragment;
import android.preference.PreferenceManager;
import android.preference.PreferenceScreen;
import android.preference.SwitchPreference;
import android.text.InputType;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.util.Locale;

/**
 * Dynamically adds a "Podcast sleep timer" sub-screen inside Morphe's YouTube Music
 * settings panel without requiring any XML resources or touching Morphe's SharedPreferences.
 */
@SuppressWarnings({"unused", "deprecation"})
public final class AutoSleepTimerSettings {
    private static final String TAG = "AutoSleepTimer";

    static final String PREFS_NAME = "auto_sleep_timer_prefs";

    static final String KEY_ENABLED = "enabled";
    static final String KEY_PODCASTS_ONLY = "podcasts_only";
    static final String KEY_START_MINUTE = "start_minute";
    static final String KEY_END_MINUTE = "end_minute";
    static final String KEY_DURATION_MINUTES = "duration_minutes";
    static final String KEY_PAUSE_RESETS_TIMER = "pause_resets_timer";
    static final String KEY_MIN_DURATION_MINUTES = "min_duration_minutes";
    static final String KEY_DEBUG_LOGGING = "debug_logging";
    static final String KEY_USE_NATIVE_TIMER = "use_native_timer";

    private static final String PREF_SCREEN_KEY = "auto_sleep_timer_screen";
    private static final String PREF_STATUS_KEY = "auto_sleep_timer_status";
    private static final String PREF_RESET_KEY = "auto_sleep_timer_reset";

    /** Explicit dark dialog theme because YouTube Music's Activity theme leaves legacy dialogs transparent. */
    private static final int DIALOG_THEME = android.R.style.Theme_DeviceDefault_Dialog_Alert;

    private AutoSleepTimerSettings() {}

    /**
     * Called from MusicPreferenceFragment.initialize() when Morphe Patches is present.
     * Fully guarded so a failure here can never break Morphe's settings screen.
     */
    public static void injectPreferences(PreferenceFragment fragment) {
        if (fragment == null) return;
        try {
            Activity activity = fragment.getActivity();
            PreferenceManager manager = fragment.getPreferenceManager();
            PreferenceScreen root = fragment.getPreferenceScreen();
            if (activity == null || manager == null || root == null) return;
            if (isActivityDead(activity)) return;
            if (root.findPreference(PREF_SCREEN_KEY) != null) return;

            Context appContext = activity.getApplicationContext();
            AutoSleepTimerPatch.attachContext(appContext);

            PreferenceScreen subScreen = manager.createPreferenceScreen(activity);
            subScreen.setKey(PREF_SCREEN_KEY);
            subScreen.setTitle("Podcast sleep timer");
            subScreen.setSummary("Automatic local-time sleep timer for podcasts");
            subScreen.setPersistent(false);

            Preference statusPref = new Preference(activity);
            statusPref.setKey(PREF_STATUS_KEY);
            statusPref.setTitle("Status");
            statusPref.setSelectable(false);
            statusPref.setPersistent(false);
            subScreen.addPreference(statusPref);

            PreferenceCategory generalCat = new PreferenceCategory(activity);
            generalCat.setKey("auto_sleep_timer_cat_general");
            generalCat.setTitle("General");
            generalCat.setPersistent(false);
            subScreen.addPreference(generalCat);

            SwitchPreference enabledPref = new SwitchPreference(activity);
            enabledPref.setKey("auto_sleep_timer_enabled");
            enabledPref.setTitle("Enable automatic sleep timer");
            enabledPref.setSummary("Turn the timer on or off without repatching");
            enabledPref.setPersistent(false);
            generalCat.addPreference(enabledPref);

            SwitchPreference useNativePref = new SwitchPreference(activity);
            useNativePref.setKey("auto_sleep_timer_use_native");
            useNativePref.setTitle("Use built-in sleep timer");
            useNativePref.setSummary("Shows YouTube Music's real sleep timer icon and countdown");
            useNativePref.setPersistent(false);
            generalCat.addPreference(useNativePref);

            SwitchPreference podcastsOnlyPref = new SwitchPreference(activity);
            podcastsOnlyPref.setKey("auto_sleep_timer_podcasts_only");
            podcastsOnlyPref.setTitle("Podcasts only");
            podcastsOnlyPref.setSummary("Only start the timer for podcast episodes");
            podcastsOnlyPref.setPersistent(false);
            generalCat.addPreference(podcastsOnlyPref);

            SwitchPreference pauseResetsPref = new SwitchPreference(activity);
            pauseResetsPref.setKey("auto_sleep_timer_pause_resets");
            pauseResetsPref.setTitle("Reset timer when paused");
            pauseResetsPref.setSummary("Off: keep remaining time on pause and reset only on a new show");
            pauseResetsPref.setPersistent(false);
            generalCat.addPreference(pauseResetsPref);

            PreferenceCategory scheduleCat = new PreferenceCategory(activity);
            scheduleCat.setKey("auto_sleep_timer_cat_schedule");
            scheduleCat.setTitle("Schedule & duration");
            scheduleCat.setPersistent(false);
            subScreen.addPreference(scheduleCat);

            Preference startTimePref = new Preference(activity);
            startTimePref.setKey("auto_sleep_timer_start_time");
            startTimePref.setTitle("Window start (24-hour)");
            startTimePref.setPersistent(false);
            scheduleCat.addPreference(startTimePref);

            Preference endTimePref = new Preference(activity);
            endTimePref.setKey("auto_sleep_timer_end_time");
            endTimePref.setTitle("Window end (24-hour)");
            endTimePref.setPersistent(false);
            scheduleCat.addPreference(endTimePref);

            Preference durationPref = new Preference(activity);
            durationPref.setKey("auto_sleep_timer_duration");
            durationPref.setTitle("Timer duration (minutes)");
            durationPref.setPersistent(false);
            scheduleCat.addPreference(durationPref);

            PreferenceCategory detectionCat = new PreferenceCategory(activity);
            detectionCat.setKey("auto_sleep_timer_cat_detection");
            detectionCat.setTitle("Detection & debugging");
            detectionCat.setPersistent(false);
            subScreen.addPreference(detectionCat);

            Preference minDurationPref = new Preference(activity);
            minDurationPref.setKey("auto_sleep_timer_min_duration");
            minDurationPref.setTitle("Minimum duration fallback (minutes)");
            minDurationPref.setPersistent(false);
            detectionCat.addPreference(minDurationPref);

            SwitchPreference debugPref = new SwitchPreference(activity);
            debugPref.setKey("auto_sleep_timer_debug");
            debugPref.setTitle("Debug logging");
            debugPref.setSummary("Log metadata keys and timer events under tag AutoSleepTimer");
            debugPref.setPersistent(false);
            detectionCat.addPreference(debugPref);

            Preference resetPref = new Preference(activity);
            resetPref.setKey(PREF_RESET_KEY);
            resetPref.setTitle("Reset to patch defaults");
            resetPref.setSummary("Clear in-app changes and restore values chosen when patching");
            resetPref.setPersistent(false);
            detectionCat.addPreference(resetPref);

            Runnable refreshUi = () -> safeRun(() -> {
                AutoSleepTimerPatch.Snapshot snap = AutoSleepTimerPatch.getSnapshot(appContext);
                enabledPref.setChecked(snap.enabled);
                useNativePref.setChecked(snap.useNativeTimer);
                useNativePref.setSummary(snap.nativeAvailable
                    ? "Connected to YouTube Music's built-in sleep timer"
                    : "Built-in controller unavailable; using fallback timer");
                podcastsOnlyPref.setChecked(snap.podcastsOnly);
                pauseResetsPref.setChecked(snap.pauseResetsTimer);
                debugPref.setChecked(snap.debugLogging);

                boolean allDay = snap.startMinuteOfDay == snap.endMinuteOfDay;
                startTimePref.setSummary(formatMinute(snap.startMinuteOfDay)
                    + (allDay ? " (same as end = active all day)" : ""));
                endTimePref.setSummary(formatMinute(snap.endMinuteOfDay)
                    + (allDay ? " (same as start = active all day)" : ""));
                durationPref.setSummary(snap.durationMinutes + " min (1–180)");
                minDurationPref.setSummary(snap.minDurationMinutes == 0
                    ? "Disabled (0–300)"
                    : "Items >= " + snap.minDurationMinutes + " min count as podcasts (0–300)");
                statusPref.setSummary(snap.statusText);
            });

            enabledPref.setOnPreferenceChangeListener((pref, newValue) -> {
                if (!(newValue instanceof Boolean)) return false;
                AutoSleepTimerPatch.updateBoolean(appContext, KEY_ENABLED, (Boolean) newValue);
                refreshUi.run();
                return true;
            });

            useNativePref.setOnPreferenceChangeListener((pref, newValue) -> {
                if (!(newValue instanceof Boolean)) return false;
                AutoSleepTimerPatch.updateBoolean(appContext, KEY_USE_NATIVE_TIMER, (Boolean) newValue);
                refreshUi.run();
                return true;
            });

            podcastsOnlyPref.setOnPreferenceChangeListener((pref, newValue) -> {
                if (!(newValue instanceof Boolean)) return false;
                AutoSleepTimerPatch.updateBoolean(appContext, KEY_PODCASTS_ONLY, (Boolean) newValue);
                refreshUi.run();
                return true;
            });

            pauseResetsPref.setOnPreferenceChangeListener((pref, newValue) -> {
                if (!(newValue instanceof Boolean)) return false;
                AutoSleepTimerPatch.updateBoolean(appContext, KEY_PAUSE_RESETS_TIMER, (Boolean) newValue);
                refreshUi.run();
                return true;
            });

            debugPref.setOnPreferenceChangeListener((pref, newValue) -> {
                if (!(newValue instanceof Boolean)) return false;
                AutoSleepTimerPatch.updateBoolean(appContext, KEY_DEBUG_LOGGING, (Boolean) newValue);
                refreshUi.run();
                return true;
            });

            startTimePref.setOnPreferenceClickListener(pref -> {
                safeRun(() -> showTimePicker(activity, appContext, true, refreshUi));
                return true;
            });

            endTimePref.setOnPreferenceClickListener(pref -> {
                safeRun(() -> showTimePicker(activity, appContext, false, refreshUi));
                return true;
            });

            durationPref.setOnPreferenceClickListener(pref -> {
                safeRun(() -> showIntPicker(
                    activity,
                    appContext,
                    "Timer duration (minutes)",
                    KEY_DURATION_MINUTES,
                    1,
                    180,
                    refreshUi
                ));
                return true;
            });

            minDurationPref.setOnPreferenceClickListener(pref -> {
                safeRun(() -> showIntPicker(
                    activity,
                    appContext,
                    "Minimum duration fallback (minutes)",
                    KEY_MIN_DURATION_MINUTES,
                    0,
                    300,
                    refreshUi
                ));
                return true;
            });

            resetPref.setOnPreferenceClickListener(pref -> {
                safeRun(() -> {
                    if (isActivityDead(activity)) return;
                    new AlertDialog.Builder(activity, DIALOG_THEME)
                        .setTitle("Reset sleep timer settings?")
                        .setMessage("This clears your in-app edits and restores the defaults chosen when patching.")
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton("Reset", (dialog, which) -> {
                            AutoSleepTimerPatch.resetOverrides(appContext);
                            refreshUi.run();
                            toast(activity, "Restored patch defaults");
                        })
                        .show();
                });
                return true;
            });

            refreshUi.run();
            root.addPreference(subScreen);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to inject sleep timer settings into Morphe screen", t);
        }
    }

    private static void showIntPicker(
        Activity activity,
        Context appContext,
        String title,
        String key,
        int min,
        int max,
        Runnable refreshUi
    ) {
        if (isActivityDead(activity)) return;
        AutoSleepTimerPatch.Snapshot snap = AutoSleepTimerPatch.getSnapshot(appContext);
        int current = KEY_DURATION_MINUTES.equals(key) ? snap.durationMinutes : snap.minDurationMinutes;

        Context themed = new ContextThemeWrapper(activity, DIALOG_THEME);
        EditText input = new EditText(themed);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        input.setText(String.valueOf(current));
        input.setSelection(input.getText().length());

        int padH = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        int padV = Math.round(8 * activity.getResources().getDisplayMetrics().density);
        FrameLayout container = new FrameLayout(themed);
        container.setPadding(padH, padV, padH, padV);
        container.addView(input);

        new AlertDialog.Builder(themed)
            .setTitle(title + " (" + min + "–" + max + ")")
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                Integer parsed = parseBoundedInt(input.getText(), min, max);
                if (parsed == null) {
                    toast(activity, "Enter a whole number between " + min + " and " + max);
                    return;
                }
                AutoSleepTimerPatch.updateInt(appContext, key, parsed);
                refreshUi.run();
            })
            .show();
    }

    private static void showTimePicker(
        Activity activity,
        Context appContext,
        boolean isStart,
        Runnable refreshUi
    ) {
        if (isActivityDead(activity)) return;
        AutoSleepTimerPatch.Snapshot snap = AutoSleepTimerPatch.getSnapshot(appContext);
        int current = isStart ? snap.startMinuteOfDay : snap.endMinuteOfDay;
        TimePickerDialog dialog = new TimePickerDialog(
            activity,
            DIALOG_THEME,
            (view, hourOfDay, minute) -> {
                int minuteOfDay = Math.max(0, Math.min(1439, hourOfDay * 60 + minute));
                AutoSleepTimerPatch.updateInt(
                    appContext,
                    isStart ? KEY_START_MINUTE : KEY_END_MINUTE,
                    minuteOfDay
                );
                refreshUi.run();
            },
            current / 60,
            current % 60,
            true
        );
        dialog.setTitle(isStart ? "Window start (24-hour)" : "Window end (24-hour)");
        dialog.show();
    }

    static SharedPreferences openPrefs(Context context) {
        if (context == null) return null;
        try {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Integer parseBoundedInt(Object raw, int min, int max) {
        if (raw == null) return null;
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) return null;
        try {
            int value = Integer.parseInt(text);
            return value >= min && value <= max ? value : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static String formatMinute(int minuteOfDay) {
        int clamped = Math.max(0, Math.min(1439, minuteOfDay));
        return String.format(Locale.US, "%02d:%02d", clamped / 60, clamped % 60);
    }

    private static boolean isActivityDead(Activity activity) {
        return activity == null
            || activity.isFinishing()
            || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed());
    }

    private static void toast(Context context, String message) {
        try {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
            // Non-fatal.
        }
    }

    private static void safeRun(Runnable action) {
        try {
            action.run();
        } catch (Throwable t) {
            Log.w(TAG, "Sleep timer settings UI action failed", t);
        }
    }
}

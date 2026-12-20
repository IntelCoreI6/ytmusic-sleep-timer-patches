package app.sleeptimer.extension;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.preference.EditTextPreference;
import android.preference.Preference;
import android.preference.PreferenceCategory;
import android.preference.PreferenceFragment;
import android.preference.PreferenceManager;
import android.preference.PreferenceScreen;
import android.preference.SwitchPreference;
import android.text.InputType;
import android.util.Log;
import android.widget.EditText;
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

    private static final String PREF_SCREEN_KEY = "auto_sleep_timer_screen";
    private static final String PREF_STATUS_KEY = "auto_sleep_timer_status";
    private static final String PREF_RESET_KEY = "auto_sleep_timer_reset";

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

            EditTextPreference durationPref = createIntPreference(
                activity,
                "auto_sleep_timer_duration",
                "Timer duration (minutes)",
                1,
                180
            );
            scheduleCat.addPreference(durationPref);

            PreferenceCategory detectionCat = new PreferenceCategory(activity);
            detectionCat.setKey("auto_sleep_timer_cat_detection");
            detectionCat.setTitle("Detection & debugging");
            detectionCat.setPersistent(false);
            subScreen.addPreference(detectionCat);

            EditTextPreference minDurationPref = createIntPreference(
                activity,
                "auto_sleep_timer_min_duration",
                "Minimum duration fallback (minutes)",
                0,
                300
            );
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
                podcastsOnlyPref.setChecked(snap.podcastsOnly);
                pauseResetsPref.setChecked(snap.pauseResetsTimer);
                debugPref.setChecked(snap.debugLogging);

                boolean allDay = snap.startMinuteOfDay == snap.endMinuteOfDay;
                startTimePref.setSummary(formatMinute(snap.startMinuteOfDay)
                    + (allDay ? " (same as end = active all day)" : ""));
                endTimePref.setSummary(formatMinute(snap.endMinuteOfDay)
                    + (allDay ? " (same as start = active all day)" : ""));
                durationPref.setText(String.valueOf(snap.durationMinutes));
                durationPref.setSummary(snap.durationMinutes + " min (1–180)");
                minDurationPref.setText(String.valueOf(snap.minDurationMinutes));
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
                safeRun(() -> {
                    AutoSleepTimerPatch.Snapshot snap = AutoSleepTimerPatch.getSnapshot(appContext);
                    durationPref.setText(String.valueOf(snap.durationMinutes));
                });
                return false;
            });
            durationPref.setOnPreferenceChangeListener((pref, newValue) -> {
                Integer parsed = parseBoundedInt(newValue, 1, 180);
                if (parsed == null) {
                    toast(activity, "Enter a whole number between 1 and 180");
                    return false;
                }
                AutoSleepTimerPatch.updateInt(appContext, KEY_DURATION_MINUTES, parsed);
                refreshUi.run();
                return true;
            });

            minDurationPref.setOnPreferenceClickListener(pref -> {
                safeRun(() -> {
                    AutoSleepTimerPatch.Snapshot snap = AutoSleepTimerPatch.getSnapshot(appContext);
                    minDurationPref.setText(String.valueOf(snap.minDurationMinutes));
                });
                return false;
            });
            minDurationPref.setOnPreferenceChangeListener((pref, newValue) -> {
                Integer parsed = parseBoundedInt(newValue, 0, 300);
                if (parsed == null) {
                    toast(activity, "Enter a whole number between 0 and 300");
                    return false;
                }
                AutoSleepTimerPatch.updateInt(appContext, KEY_MIN_DURATION_MINUTES, parsed);
                refreshUi.run();
                return true;
            });

            resetPref.setOnPreferenceClickListener(pref -> {
                safeRun(() -> {
                    if (isActivityDead(activity)) return;
                    new AlertDialog.Builder(activity)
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

    private static EditTextPreference createIntPreference(
        Activity activity,
        String key,
        String title,
        int min,
        int max
    ) {
        EditTextPreference pref = new EditTextPreference(activity);
        pref.setKey(key);
        pref.setTitle(title);
        pref.setDialogTitle(title + " (" + min + "–" + max + ")");
        pref.setPersistent(false);
        EditText editText = pref.getEditText();
        if (editText != null) {
            editText.setInputType(InputType.TYPE_CLASS_NUMBER);
            editText.setSingleLine(true);
        }
        return pref;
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

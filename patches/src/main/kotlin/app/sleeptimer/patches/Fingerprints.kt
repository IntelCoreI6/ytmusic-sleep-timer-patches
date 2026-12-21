package app.sleeptimer.patches

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.methodCall

internal const val MEDIA_SESSION_CLASS = "Landroid/media/session/MediaSession;"
internal const val SET_METADATA_NAME = "setMetadata"
internal const val SET_METADATA_PARAM = "Landroid/media/MediaMetadata;"
internal const val SET_PLAYBACK_STATE_NAME = "setPlaybackState"
internal const val SET_PLAYBACK_STATE_PARAM = "Landroid/media/session/PlaybackState;"

/** Matches methods that publish metadata to Android's MediaSession. */
internal object MediaSessionSetMetadataFingerprint : Fingerprint(
    filters = listOf(
        methodCall(
            definingClass = MEDIA_SESSION_CLASS,
            name = SET_METADATA_NAME,
            parameters = listOf(SET_METADATA_PARAM)
        )
    )
)

/** Matches methods that publish playback state updates to Android's MediaSession. */
internal object MediaSessionSetPlaybackStateFingerprint : Fingerprint(
    filters = listOf(
        methodCall(
            definingClass = MEDIA_SESSION_CLASS,
            name = SET_PLAYBACK_STATE_NAME,
            parameters = listOf(SET_PLAYBACK_STATE_PARAM)
        )
    )
)

/**
 * Optionally matches Morphe's YouTube Music settings fragment initializer when both
 * Morphe Patches and this patch are applied together.
 */
internal object MorpheMusicPreferenceInitializeFingerprint : Fingerprint(
    definingClass = "Lapp/morphe/extension/music/settings/preference/MusicPreferenceFragment;",
    name = "initialize",
    parameters = listOf(),
    returnType = "V"
)

/**
 * Matches YouTube Music's SleepTimerState enum class initializer (INACTIVE, ACTIVE_TIMER,
 * ACTIVE_END_OF_TRACK).
 */
internal object SleepTimerStateEnumFingerprint : Fingerprint(
    name = "<clinit>",
    strings = listOf("INACTIVE", "ACTIVE_TIMER", "ACTIVE_END_OF_TRACK")
)

/**
 * Matches YouTube Music's SleepTimerMenu bottom sheet fragment lookup method to resolve the
 * native MUSIC_VIDEO_TYPE_PODCAST_EPISODE check without hardcoding obfuscated names.
 */
internal object SleepTimerMenuFingerprint : Fingerprint(
    strings = listOf("SLEEP_TIMER_MENU_BOTTOM_SHEET_FRAGMENT")
)

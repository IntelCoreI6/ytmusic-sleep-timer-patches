package app.sleeptimer.patches

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.booleanOption
import app.morphe.patcher.patch.intOption
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.stringOption
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.sleeptimer.patches.shared.Constants.COMPATIBILITY_YOUTUBE_MUSIC
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val EXTENSION_CLASS = "Lapp/sleeptimer/extension/AutoSleepTimerPatch;"
private const val SETTINGS_EXTENSION_CLASS = "Lapp/sleeptimer/extension/AutoSleepTimerSettings;"
private const val FLAG_PODCASTS_ONLY = 1 shl 0
private const val FLAG_PAUSE_RESETS_TIMER = 1 shl 1
private const val FLAG_DEBUG_LOGGING = 1 shl 2

private val TIME_REGEX = Regex("(?:[01]\\d|2[0-3]):[0-5]\\d")

private fun parseMinuteOfDay(value: String?, fallback: String): Int {
    val safe = value?.takeIf { TIME_REGEX.matches(it) } ?: fallback
    val (hour, minute) = safe.split(":").map(String::toInt)
    return hour * 60 + minute
}

private fun isMediaSessionCall(instruction: Instruction, name: String, paramType: String): Boolean {
    val ref = (instruction as? ReferenceInstruction)?.reference as? MethodReference ?: return false
    return ref.definingClass == MEDIA_SESSION_CLASS &&
        ref.name == name &&
        ref.returnType == "V" &&
        ref.parameterTypes.size == 1 &&
        ref.parameterTypes[0].toString() == paramType
}

private fun extractTwoArgRegisters(instruction: Instruction): Pair<Int, Int>? = when (instruction) {
    is FiveRegisterInstruction -> if (instruction.registerCount >= 2) {
        instruction.registerC to instruction.registerD
    } else {
        null
    }

    is RegisterRangeInstruction -> if (instruction.registerCount >= 2) {
        instruction.startRegister to (instruction.startRegister + 1)
    } else {
        null
    }

    else -> null
}

@Suppress("unused")
val automaticPodcastSleepTimerPatch = patch(
    name = "Automatic podcast sleep timer",
    description = "Automatically pauses playback after a chosen duration when a podcast is playing " +
        "during a selected local-time window.",
    default = true
) {
    compatibleWith(COMPATIBILITY_YOUTUBE_MUSIC)
    extendWith("extensions/extension.mpe")

    val podcastsOnly by booleanOption(
        key = "podcastsOnly",
        default = true,
        title = "Podcasts only",
        description = "Only start the timer for podcast episodes."
    )
    val startTime by stringOption(
        key = "startTime",
        default = "22:00",
        title = "Window start (24-hour local time)",
        description = "Use HH:mm, for example 22:00. If equal to Window end, the timer is active all day."
    ) { value -> value == null || TIME_REGEX.matches(value) }
    val endTime by stringOption(
        key = "endTime",
        default = "06:00",
        title = "Window end (24-hour local time)",
        description = "Use HH:mm, for example 06:00. Cross-midnight windows like 22:00–06:00 work after midnight."
    ) { value -> value == null || TIME_REGEX.matches(value) }
    val durationMinutes by intOption(
        key = "durationMinutes",
        default = 30,
        title = "Timer duration (minutes)",
        description = "How long to play before pausing (1–180 minutes)."
    ) { value -> value == null || value in 1..180 }
    val pauseResetsTimer by booleanOption(
        key = "pauseResetsTimer",
        default = false,
        title = "Reset timer when paused",
        description = "When off (default), pausing keeps the remaining countdown and only starting a new show resets it. " +
            "When on, pausing cancels the countdown so resuming starts a fresh timer."
    )
    val minDurationMinutes by intOption(
        key = "minDurationMinutes",
        default = 0,
        title = "Minimum duration fallback (minutes)",
        description = "Optional fallback when podcast metadata is missing (0 = disabled). " +
            "Items at least this long are treated as podcasts."
    ) { value -> value == null || value in 0..300 }
    val debugLogging by booleanOption(
        key = "debugLogging",
        default = false,
        title = "Debug logging",
        description = "Log MediaMetadata fields and timer events to logcat under tag AutoSleepTimer."
    )

    execute {
        val startMinuteOfDay = parseMinuteOfDay(startTime, "22:00")
        val endMinuteOfDay = parseMinuteOfDay(endTime, "06:00")
        val duration = (durationMinutes ?: 30).coerceIn(1, 180)
        val minDuration = (minDurationMinutes ?: 0).coerceIn(0, 300)

        var flags = 0
        if (podcastsOnly != false) flags = flags or FLAG_PODCASTS_ONLY
        if (pauseResetsTimer == true) flags = flags or FLAG_PAUSE_RESETS_TIMER
        if (debugLogging == true) flags = flags or FLAG_DEBUG_LOGGING

        val metadataMethods = MediaSessionSetMetadataFingerprint.matchAllOrNull().orEmpty()
        val playbackMethods = MediaSessionSetPlaybackStateFingerprint.matchAllOrNull().orEmpty()

        // Deduplicate by method signature so a method calling both APIs is scanned once in reverse order.
        val methodsByKey = linkedMapOf<String, MutableMethod>()
        val metadataMethodKeys = hashSetOf<String>()
        for (match in metadataMethods) {
            val method = match.method
            val key = method.toString()
            methodsByKey[key] = method
            metadataMethodKeys += key
        }
        for (match in playbackMethods) {
            val method = match.method
            methodsByKey.putIfAbsent(method.toString(), method)
        }

        var metadataHooks = 0
        var playbackHooks = 0

        for ((key, method) in methodsByKey) {
            val instructions = method.implementation?.instructions ?: continue
            var hookedMetadataInMethod = false

            // Walk in reverse so injecting instructions never shifts earlier indices.
            for (index in instructions.indices.reversed()) {
                val instruction = instructions[index]
                when {
                    isMediaSessionCall(instruction, SET_METADATA_NAME, SET_METADATA_PARAM) -> {
                        val (sessionReg, metadataReg) = extractTwoArgRegisters(instruction)
                            ?: throw PatchException("Unexpected registers on MediaSession.setMetadata in $method")
                        method.addInstructions(
                            index,
                            "invoke-static { v$sessionReg, v$metadataReg }, " +
                                "$EXTENSION_CLASS->onSetMetadata($MEDIA_SESSION_CLASS$SET_METADATA_PARAM)V"
                        )
                        hookedMetadataInMethod = true
                        metadataHooks++
                    }

                    isMediaSessionCall(instruction, SET_PLAYBACK_STATE_NAME, SET_PLAYBACK_STATE_PARAM) -> {
                        val (sessionReg, stateReg) = extractTwoArgRegisters(instruction)
                            ?: throw PatchException("Unexpected registers on MediaSession.setPlaybackState in $method")
                        method.addInstructions(
                            index,
                            "invoke-static { v$sessionReg, v$stateReg }, " +
                                "$EXTENSION_CLASS->onPlaybackState($MEDIA_SESSION_CLASS$SET_PLAYBACK_STATE_PARAM)V"
                        )
                        playbackHooks++
                    }
                }
            }

            if (hookedMetadataInMethod && key in metadataMethodKeys) {
                // Use addInstructions (plural) because temporary registers (t0..t4) are invalid in addInstruction.
                // Inserting at index 0 after the reverse-order loop keeps all call-site indices valid.
                method.addInstructions(
                    0,
                    """
                        const/16 t0, 0x${startMinuteOfDay.toString(16)}
                        const/16 t1, 0x${endMinuteOfDay.toString(16)}
                        const/16 t2, 0x${duration.toString(16)}
                        const/16 t3, 0x${minDuration.toString(16)}
                        const/16 t4, 0x${flags.toString(16)}
                        invoke-static { t0, t1, t2, t3, t4 }, $EXTENSION_CLASS->configure(IIIII)V
                    """.trimIndent()
                )
            }
        }

        if (metadataHooks == 0) {
            throw PatchException("Could not find any MediaSession.setMetadata call sites to hook.")
        }
        if (playbackHooks == 0) {
            throw PatchException("Could not find any MediaSession.setPlaybackState call sites to hook.")
        }

        // Optional: add an in-app "Podcast sleep timer" screen inside Morphe Settings when
        // Morphe Patches is also included in the patched APK (skipped cleanly if standalone).
        val settingsMethod = MorpheMusicPreferenceInitializeFingerprint.matchOrNull()?.method
        if (settingsMethod != null) {
            val instructions = settingsMethod.implementation?.instructions
            if (instructions != null && instructions.isNotEmpty()) {
                val toolbarCallIndex = instructions.indexOfFirst { instruction ->
                    val ref = (instruction as? ReferenceInstruction)?.reference as? MethodReference
                    ref?.name == "setPreferenceScreenToolbar" &&
                        ref.returnType == "V" &&
                        ref.parameterTypes.size == 1 &&
                        ref.parameterTypes[0].toString() == "Landroid/preference/PreferenceGroup;"
                }
                val returnIndex = instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID }
                val insertIndex = when {
                    toolbarCallIndex >= 0 -> toolbarCallIndex
                    returnIndex >= 0 -> returnIndex
                    else -> -1
                }
                if (insertIndex >= 0) {
                    settingsMethod.addInstructions(
                        insertIndex,
                        "invoke-static { p0 }, $SETTINGS_EXTENSION_CLASS->injectPreferences(Landroid/preference/PreferenceFragment;)V"
                    )
                }
            }
        }
    }
}

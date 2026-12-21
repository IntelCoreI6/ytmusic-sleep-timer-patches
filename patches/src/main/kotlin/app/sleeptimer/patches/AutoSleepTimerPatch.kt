package app.sleeptimer.patches

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.booleanOption
import app.morphe.patcher.patch.intOption
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.stringOption
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.sleeptimer.patches.shared.Constants.COMPATIBILITY_YOUTUBE_MUSIC
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val EXTENSION_CLASS = "Lapp/sleeptimer/extension/AutoSleepTimerPatch;"
private const val NATIVE_BRIDGE_CLASS = "Lapp/sleeptimer/extension/NativeSleepTimerBridge;"
private const val SETTINGS_EXTENSION_CLASS = "Lapp/sleeptimer/extension/AutoSleepTimerSettings;"
private const val DURATION_TYPE = "Lj$/time/Duration;"
private const val FLAG_PODCASTS_ONLY = 1 shl 0
private const val FLAG_PAUSE_RESETS_TIMER = 1 shl 1
private const val FLAG_DEBUG_LOGGING = 1 shl 2
private const val FLAG_USE_NATIVE_TIMER = 1 shl 3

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

private fun descriptorToClassName(descriptor: String): String =
    descriptor.removePrefix("L").removeSuffix(";").replace('/', '.')

private fun isConditionalBranch(opcode: Opcode): Boolean = when (opcode) {
    Opcode.IF_EQ, Opcode.IF_NE, Opcode.IF_LT, Opcode.IF_GE, Opcode.IF_GT, Opcode.IF_LE,
    Opcode.IF_EQZ, Opcode.IF_NEZ, Opcode.IF_LTZ, Opcode.IF_GEZ, Opcode.IF_GTZ, Opcode.IF_LEZ -> true
    else -> false
}

private data class NativeControllerSymbols(
    val startMethod: Method,
    val cancelMethod: Method,
    val remainingMethod: Method,
    val stateMethod: Method,
    val playerProviderField: String?,
    val providerGetMethod: String?
)

private data class NativePodcastSymbols(
    val playerGetStateMethod: String,
    val stateGetResponseMethod: String,
    val isPodcastClass: String,
    val isPodcastMethod: String
)

private fun findNativeControllerSymbols(classDef: ClassDef, stateEnumType: String): NativeControllerSymbols? {
    val start = classDef.methods.firstOrNull {
        it.returnType == "V" && it.parameterTypes.size == 1 && it.parameterTypes[0].toString() == DURATION_TYPE
    } ?: return null
    val remaining = classDef.methods.firstOrNull {
        it.returnType == DURATION_TYPE && it.parameterTypes.isEmpty()
    } ?: return null
    val state = classDef.methods.firstOrNull {
        it.returnType == stateEnumType && it.parameterTypes.isEmpty()
    } ?: return null
    val setState = classDef.methods.firstOrNull {
        it.returnType == "V" && it.parameterTypes.size == 1 && it.parameterTypes[0].toString() == stateEnumType
    } ?: return null

    // Distinguish cancel() (calls setState(INACTIVE) unconditionally) from end-of-track-only clear().
    val cancel = classDef.methods.firstOrNull { m ->
        if (m.returnType != "V" || m.parameterTypes.isNotEmpty()) return@firstOrNull false
        val insns = m.implementation?.instructions?.toList() ?: return@firstOrNull false
        if (insns.any { isConditionalBranch(it.opcode) }) return@firstOrNull false
        insns.any { insn ->
            val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
            ref?.definingClass == classDef.type &&
                ref.name == setState.name &&
                ref.returnType == "V" &&
                ref.parameterTypes.size == 1 &&
                ref.parameterTypes[0].toString() == stateEnumType
        }
    } ?: return null

    // Resolve player provider field (e.g. hyj.a: Lavlu;) + zero-arg Object getter (hK) from remaining().
    var providerFieldName: String? = null
    var providerGetName: String? = null
    val remInsns = remaining.implementation?.instructions?.toList().orEmpty()
    for (i in remInsns.indices) {
        val insn = remInsns[i]
        if (insn.opcode != Opcode.IGET_OBJECT) continue
        val fRef = (insn as? ReferenceInstruction)?.reference as? FieldReference ?: continue
        if (fRef.definingClass != classDef.type) continue
        if (fRef.type.startsWith("Lj$/") || fRef.type.startsWith("Ljava/") || fRef.type == stateEnumType) continue
        val lookAheadEnd = minOf(remInsns.size, i + 4)
        for (j in (i + 1) until lookAheadEnd) {
            val mRef = (remInsns[j] as? ReferenceInstruction)?.reference as? MethodReference ?: continue
            if (mRef.definingClass == fRef.type && mRef.parameterTypes.isEmpty() && mRef.returnType == "Ljava/lang/Object;") {
                providerFieldName = fRef.name
                providerGetName = mRef.name
                break
            }
        }
        if (providerFieldName != null) break
    }

    return NativeControllerSymbols(
        startMethod = start,
        cancelMethod = cancel,
        remainingMethod = remaining,
        stateMethod = state,
        playerProviderField = providerFieldName,
        providerGetMethod = providerGetName
    )
}

private fun findNativePodcastSymbols(menuClass: ClassDef): NativePodcastSymbols? {
    for (method in menuClass.methods) {
        val insns = method.implementation?.instructions?.toList() ?: continue
        for (i in insns.indices) {
            val insn = insns[i]
            if (insn.opcode != Opcode.INVOKE_STATIC) continue
            val helperRef = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
            if (helperRef.returnType != "Z" || helperRef.parameterTypes.size != 1) continue
            val respType = helperRef.parameterTypes[0].toString()
            if (!respType.startsWith("L") || respType.startsWith("Ljava/") || respType.startsWith("Landroid/")) continue

            // Look backwards for state.getResponse() -> respType, then player.getState() -> stateType.
            var stateGetResp: MethodReference? = null
            var stateGetRespIdx = -1
            for (j in (i - 1) downTo maxOf(0, i - 10)) {
                val ref = (insns[j] as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                if (ref.parameterTypes.isEmpty() && ref.returnType == respType) {
                    stateGetResp = ref
                    stateGetRespIdx = j
                    break
                }
            }
            if (stateGetResp == null) continue

            val stateType = stateGetResp.definingClass
            var playerGetState: MethodReference? = null
            for (j in (stateGetRespIdx - 1) downTo maxOf(0, stateGetRespIdx - 10)) {
                val ref = (insns[j] as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                if (ref.parameterTypes.isEmpty() && ref.returnType == stateType) {
                    playerGetState = ref
                    break
                }
            }
            if (playerGetState != null) {
                return NativePodcastSymbols(
                    playerGetStateMethod = playerGetState.name,
                    stateGetResponseMethod = stateGetResp.name,
                    isPodcastClass = descriptorToClassName(helperRef.definingClass),
                    isPodcastMethod = helperRef.name
                )
            }
        }
    }
    return null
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
    val useNativeSleepTimer by booleanOption(
        key = "useNativeSleepTimer",
        default = true,
        title = "Use built-in sleep timer",
        description = "Control YouTube Music's real sleep timer so its icon and countdown stay visible."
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
        if (useNativeSleepTimer != false) flags = flags or FLAG_USE_NATIVE_TIMER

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

        // Hook YouTube Music's built-in sleep timer controller (resolved structurally without
        // hardcoded obfuscated class names). Falls back to MediaSession timer if not found.
        val stateEnumMatch = SleepTimerStateEnumFingerprint.matchOrNull()
        if (stateEnumMatch != null) {
            val stateEnumType = stateEnumMatch.classDef.type
            val controllerFingerprint = Fingerprint(
                name = "<init>",
                custom = { _, classDef -> findNativeControllerSymbols(classDef, stateEnumType) != null }
            )
            val controllerMatch = controllerFingerprint.matchOrNull()
            if (controllerMatch != null) {
                val controllerClass = controllerMatch.classDef
                val symbols = findNativeControllerSymbols(controllerClass, stateEnumType)
                val ctor = controllerMatch.method
                val ctorInsns = ctor.implementation?.instructions
                val returnIndex = ctorInsns?.indexOfLast { it.opcode == Opcode.RETURN_VOID } ?: -1
                if (symbols != null && returnIndex >= 0) {
                    val podcastSymbols = SleepTimerMenuFingerprint.matchOrNull()
                        ?.let { findNativePodcastSymbols(it.classDef) }

                    val packed = listOf(
                        descriptorToClassName(controllerClass.type),
                        symbols.startMethod.name,
                        symbols.cancelMethod.name,
                        symbols.remainingMethod.name,
                        symbols.stateMethod.name,
                        symbols.playerProviderField.orEmpty(),
                        symbols.providerGetMethod.orEmpty(),
                        podcastSymbols?.playerGetStateMethod.orEmpty(),
                        podcastSymbols?.stateGetResponseMethod.orEmpty(),
                        podcastSymbols?.isPodcastClass.orEmpty(),
                        podcastSymbols?.isPodcastMethod.orEmpty()
                    ).joinToString("|")

                    ctor.addInstructions(
                        returnIndex,
                        """
                            const-string t0, "$packed"
                            invoke-static { t0 }, $NATIVE_BRIDGE_CLASS->configurePacked(Ljava/lang/String;)V
                            invoke-static { p0 }, $NATIVE_BRIDGE_CLASS->setController(Ljava/lang/Object;)V
                        """.trimIndent()
                    )
                }
            }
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

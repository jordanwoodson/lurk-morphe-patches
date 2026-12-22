package io.github.jordanwoodson.patches.kick.player

import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel
import io.github.jordanwoodson.patches.kick.settings.kickMatch
import io.github.jordanwoodson.patches.kick.settings.kickSettings
import io.github.jordanwoodson.patches.kick.settings.kickSettingsPatch
import io.github.jordanwoodson.patches.kick.shared.Constants.COMPATIBILITY_KICK
import io.github.jordanwoodson.patches.shared.addInstructionsWithLabels
import io.github.jordanwoodson.patches.shared.argumentRegister
import io.github.jordanwoodson.patches.shared.invokeStatic
import io.github.jordanwoodson.patches.shared.settings.ChoiceSetting
import io.github.jordanwoodson.patches.shared.settings.Section
import io.github.jordanwoodson.patches.shared.settings.requireLocals
import io.github.jordanwoodson.patches.shared.thisRegister

private const val FOCUS_LISTENER = "Landroid/media/AudioManager\$OnAudioFocusChangeListener;"

@Suppress("unused")
val audioInterruptionsPatch = bytecodePatch(
    name = "Audio interruptions",
    description = "Sets when other apps can pause playback. Phone calls still pause it.",
) {
    compatibleWith(COMPATIBILITY_KICK)
    dependsOn(kickSettingsPatch)

    execute {
        // Kick's focus manager is Android's focus listener itself: it pauses its players on a loss, and asks for the
        // focus again at the next play.
        AudioFocusChangeFingerprint.kickMatch("player audio focus listener").method.apply {
            requireLocals(1)
            addInstructionsWithLabels(
                0,
                """
                    ${invokeStatic("$KICK_PLAYER->ignoreFocusLoss(${FOCUS_LISTENER}I)Z", thisRegister(), argumentRegister(0, "I"))}
                    move-result v0
                    if-eqz v0, :original
                    return-void
                """,
                ExternalLabel("original", getInstruction(0)),
            )
        }

        kickSettings.add(
            ChoiceSetting(
                "audio_focus",
                "Audio interruptions",
                "What Kick does when another app plays sound. Calls always pause.",
                Section.PLAYBACK,
                default = "0",
                choices = listOf(
                    "Pause (Kick's default)" to "0",
                    "Keep playing during short sounds" to "1",
                    "Keep playing" to "2",
                ),
            ),
        )
    }
}

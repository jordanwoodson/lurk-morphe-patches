package io.github.jordanwoodson.patches.twitch.lists

import app.morphe.patcher.patch.bytecodePatch
import io.github.jordanwoodson.patches.shared.apps.STREAM_FILTER_DESCRIPTION
import io.github.jordanwoodson.patches.shared.apps.STREAM_FILTER_NAME
import io.github.jordanwoodson.patches.shared.apps.streamFilterSettings
import io.github.jordanwoodson.patches.twitch.settings.twitchSettings
import io.github.jordanwoodson.patches.twitch.settings.twitchSettingsPatch
import io.github.jordanwoodson.patches.twitch.shared.Constants.COMPATIBILITY_TWITCH

@Suppress("unused")
val hideStreamsPatch = bytecodePatch(name = STREAM_FILTER_NAME, description = STREAM_FILTER_DESCRIPTION) {
    compatibleWith(COMPATIBILITY_TWITCH)
    dependsOn(twitchSettingsPatch, twitchListAnswersPatch)

    execute {
        twitchSettings.add(*streamFilterSettings(
            "Covers Home, Browse and search from the next time a list loads. Following stays as it is."))
    }
}

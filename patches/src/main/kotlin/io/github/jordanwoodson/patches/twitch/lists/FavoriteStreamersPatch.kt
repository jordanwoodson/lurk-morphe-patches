package io.github.jordanwoodson.patches.twitch.lists

import app.morphe.patcher.patch.bytecodePatch
import io.github.jordanwoodson.patches.shared.apps.TWITCH
import io.github.jordanwoodson.patches.shared.apps.matchIn
import io.github.jordanwoodson.patches.shared.argumentRegister
import io.github.jordanwoodson.patches.shared.invokeStatic
import io.github.jordanwoodson.patches.shared.parameterRegister
import io.github.jordanwoodson.patches.shared.settings.Section
import io.github.jordanwoodson.patches.shared.settings.SwitchSetting
import io.github.jordanwoodson.patches.shared.settings.TextSetting
import io.github.jordanwoodson.patches.twitch.settings.twitchSettings
import io.github.jordanwoodson.patches.twitch.settings.twitchSettingsPatch
import io.github.jordanwoodson.patches.twitch.shared.Constants.COMPATIBILITY_TWITCH
import io.github.jordanwoodson.patches.twitch.shared.addInstructions
import io.github.jordanwoodson.patches.twitch.shared.twitchMatch

private const val FAVORITES = "Lio/github/jordanwoodson/extension/shared/twitch/TwitchFavorites;"

/**
 * The order comes from the answer Following is filled from (twitchListAnswersPatch). The stars go on React Native's
 * rows, which the extension knows by the test ID React Native gives each view.
 */
@Suppress("unused")
val favoriteStreamersPatch = bytecodePatch(
    name = "Favorite streamers",
    description = "Adds a star to every channel in Following. The ones you tap are at the top whenever they are live.",
) {
    compatibleWith(COMPATIBILITY_TWITCH)
    dependsOn(twitchSettingsPatch, twitchListAnswersPatch)

    execute {
        ViewTestIdFingerprint.twitchMatch("a view's test ID").method.apply {
            addInstructions(0, invokeStatic("$FAVORITES->labeled(Landroid/view/View;Ljava/lang/String;)V",
                argumentRegister(0, "Landroid/view/View;"), argumentRegister(1, "Ljava/lang/String;")))
        }
        TWITCH.applicationOnCreate.matchIn(TWITCH, "${TWITCH.applicationName}.onCreate").method.apply {
            addInstructions(0, invokeStatic("$FAVORITES->init(Landroid/content/Context;)V", parameterRegister(0)))
        }
        twitchSettings.add(
            SwitchSetting("favorites", "Favorite streamers",
                "A star on every channel in Following. The ones you tap are at the top whenever they are live.",
                Section.INTERFACE, default = false),
            TextSetting("favorite_channels", "Favorites",
                "Channel names, separated by commas. The stars in Following change this list too.",
                Section.INTERFACE, parent = "favorites"),
        )
    }
}

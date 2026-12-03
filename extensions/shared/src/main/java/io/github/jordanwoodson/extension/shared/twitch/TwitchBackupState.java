package io.github.jordanwoodson.extension.shared.twitch;

/**
 * Whether a live stream's player is on its picture-by-picture stream, for the two patches that act on a stitched ad
 * break: Avoid stitched ads moves the player there and says so here, and Mute live ads asks before it mutes for an
 * ad cue. A cue the player meets on the picture-by-picture stream is one it read before it was moved, for an ad it
 * never plays. Neither patch needs the other, so this names neither of them and no Android type.
 */
final class TwitchBackupState {
    /** A player polls its playlist every few seconds: a backup served this recently is the one it plays. */
    private static final long SERVING_MS = 10_000;
    /** When a picture-by-picture playlist was last served, by [now]; 0 when no break is being avoided. */
    private static volatile long served;
    private static volatile Runnable listener;

    private TwitchBackupState() {
    }

    static long now() {
        return System.nanoTime() / 1_000_000;
    }

    /** Whether a player is on a picture-by-picture stream right now. */
    static boolean serving() {
        long last = served;
        return last != 0 && now() - last < SERVING_MS;
    }

    /** Another picture-by-picture playlist went to the player. */
    static void servedBackup() {
        if (served != 0) served = now();
    }

    /** The stream moved to its picture-by-picture stream, or off it. Either way no ad plays at this moment. */
    static void changed(boolean toBackup) {
        served = toBackup ? now() : 0;
        Runnable told = listener;
        if (told != null) told.run();
    }

    /** Mute live ads, to end what it did for the side the stream left. */
    static void listen(Runnable onChange) {
        listener = onChange;
    }
}

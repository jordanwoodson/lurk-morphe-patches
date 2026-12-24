package io.github.jordanwoodson.extension.shared.twitch;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.jordanwoodson.extension.shared.ChatFilter;
import io.github.jordanwoodson.extension.shared.Logger;
import io.github.jordanwoodson.extension.shared.Strings;
import io.github.jordanwoodson.extension.shared.settings.Settings;

/**
 * Favorite streamers: a star on every channel in Following, and the live channels with a filled one before the others.
 *
 * <p>The order is made in the answer the list is filled from ({@link TwitchLists}). The stars are drawn over React
 * Native's own rows, which carry the channel's name in their test ID ("following-row-name" live, "following-offline-name"
 * not), so nothing is added to a layout React Native manages. A tap on one is read where touches enter the window.
 */
@SuppressWarnings("unused")
public final class TwitchFavorites implements Application.ActivityLifecycleCallbacks {
    static final String KEY = "favorites";
    static final String CHANNELS = "favorite_channels";
    private static final String LIVE = "following-row-";
    private static final String OFFLINE = "following-offline-";
    /** Below React Native's long press, which opens the channel's menu. */
    private static final long TAP_MS = 400;

    private static volatile Names names;
    /** The rows on screen or kept by React Native for later. Main thread only. */
    private static final Map<View, Star> STARS = new WeakHashMap<>();
    private static WeakReference<Toast> shown = new WeakReference<>(null);

    private final Map<Activity, Boolean> watched = new WeakHashMap<>();

    private TwitchFavorites() {
    }

    // region The channels

    private static final class Names {
        final Set<String> logins = new HashSet<>();
        final long changes;

        Names(long changes) {
            this.changes = changes;
            for (String entry : ChatFilter.entries(Settings.getText(CHANNELS))) {
                String login = login(entry);
                if (!login.isEmpty()) logins.add(login);
            }
        }
    }

    /** A typed name as Twitch writes it in addresses: also "@name", or the channel's address. */
    static String login(String typed) {
        String name = typed.trim().toLowerCase(Locale.ROOT);
        int host = name.indexOf("twitch.tv/");
        if (host >= 0) name = name.substring(host + "twitch.tv/".length());
        int start = 0;
        while (start < name.length() && name.charAt(start) == '@') start++;
        int end = start;
        while (end < name.length() && name.charAt(end) != '/' && name.charAt(end) != '?' && name.charAt(end) != '#') end++;
        return name.substring(start, end).trim();
    }

    private static Set<String> logins() {
        long changes = Settings.changes();
        Names current = names;
        if (current == null || changes < 0 || current.changes != changes) {
            current = new Names(changes);
            names = current;
        }
        return current.logins;
    }

    /** Whether there is an order to make. Cheap enough to ask for every answer. */
    static boolean active() {
        return Settings.isEnabled(KEY) && !logins().isEmpty();
    }

    /** Adds the channel to the list in the settings, or takes it out. Other entries stay as they were typed. */
    static boolean toggle(String login) {
        boolean add = !logins().contains(login);
        List<String> kept = new ArrayList<>();
        for (String entry : ChatFilter.entries(Settings.getText(CHANNELS))) {
            if (!login(entry).equals(login)) kept.add(entry);
        }
        if (add) kept.add(login);
        StringBuilder text = new StringBuilder();
        for (String entry : kept) text.append(text.length() == 0 ? "" : ", ").append(entry);
        Settings.setText(CHANNELS, text.toString());
        return add;
    }

    // endregion
    // region The order

    /** Puts the live favorites first in an answer's list of followed channels. Whether anything moved. */
    static boolean order(JSONObject data) throws JSONException {
        boolean moved = false;
        // React Native asks for "user", the native lists for "currentUser".
        for (String name : new String[]{"user", "currentUser"}) {
            JSONObject user = data.optJSONObject(name);
            JSONObject live = user == null ? null : user.optJSONObject("followedLiveUsers");
            if (live != null) moved |= edges(live);
        }
        JSONArray sections = data.optJSONArray("personalSections");
        for (int i = 0; sections != null && i < sections.length(); i++) {
            JSONObject section = sections.optJSONObject(i);
            JSONArray items = section == null || !section.optString("type").contains("FOLLOWED") ? null : section.optJSONArray("items");
            JSONArray ordered = items == null ? null : favoritesFirst(items);
            if (ordered == null) continue;
            section.put("items", ordered);
            moved = true;
        }
        return moved;
    }

    private static boolean edges(JSONObject list) throws JSONException {
        JSONArray edges = list.optJSONArray("edges");
        JSONArray ordered = edges == null ? null : favoritesFirst(edges);
        if (ordered == null) return false;
        // The next page starts after the last edge's cursor, so the cursors stay in their places.
        List<Object> cursors = new ArrayList<>();
        for (int i = 0; i < edges.length(); i++) {
            JSONObject edge = edges.optJSONObject(i);
            cursors.add(edge == null ? null : edge.opt("cursor"));
        }
        for (int i = 0; i < ordered.length(); i++) {
            JSONObject edge = ordered.optJSONObject(i);
            if (edge != null && edge.has("cursor") && cursors.get(i) != null) edge.put("cursor", cursors.get(i));
        }
        list.put("edges", ordered);
        return true;
    }

    /** The favorites, then the others, both in the order they came. Null when that is how they came. */
    private static JSONArray favoritesFirst(JSONArray items) {
        Set<String> logins = logins();
        List<Object> first = new ArrayList<>();
        List<Object> others = new ArrayList<>();
        boolean moved = false;
        for (int i = 0; i < items.length(); i++) {
            String login = channel(items.optJSONObject(i));
            if (login != null && logins.contains(login.toLowerCase(Locale.ROOT))) {
                moved |= !others.isEmpty();
                first.add(items.opt(i));
            } else {
                others.add(items.opt(i));
            }
        }
        if (!moved) return null;
        first.addAll(others);
        JSONArray ordered = new JSONArray();
        for (Object item : first) ordered.put(item);
        return ordered;
    }

    private static String channel(JSONObject item) {
        if (item == null) return null;
        JSONObject node = item.optJSONObject("node");
        if (node == null) node = item.optJSONObject("user");
        if (node == null) return null;
        if (node.opt("login") instanceof String) return (String) node.opt("login");
        JSONObject stream = node.optJSONObject("stream");
        for (String name : new String[]{"broadcaster", "streamBroadcaster"}) {
            JSONObject channel = stream == null ? null : stream.optJSONObject(name);
            if (channel != null && channel.opt("login") instanceof String) return (String) channel.opt("login");
        }
        return null;
    }

    // endregion
    // region The stars

    /** Injection point: React Native gives a view its test ID, on the main thread. */
    public static void labeled(View view, String id) {
        if (view == null || Looper.myLooper() != Looper.getMainLooper()) return;
        try {
            boolean live = id != null && id.startsWith(LIVE);
            String login = live ? id.substring(LIVE.length())
                    : id != null && id.startsWith(OFFLINE) ? id.substring(OFFLINE.length()) : "";
            Star star = STARS.get(view);
            // The parts of a row have its ID and what they are: "following-row-name-title".
            if (login.isEmpty() || !isLogin(login)) {
                if (star != null) {
                    view.getOverlay().remove(star);
                    STARS.remove(view);
                }
                return;
            }
            if (star == null) {
                star = new Star(view);
                STARS.put(view, star);
                view.getOverlay().add(star);
            }
            star.become(id, login.toLowerCase(Locale.ROOT), live);
        } catch (RuntimeException e) {
            Logger.w("favorites: " + e.getClass().getSimpleName());
        }
    }

    private static boolean isLogin(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_')) return false;
        }
        return true;
    }

    /** The star of one row, in the row's overlay. Its place is worked out when it draws, as rows change size. */
    private static final class Star extends Drawable {
        private static final int PURPLE = 0xFFA970FF;
        private static final int BEHIND = 0xA6000000;

        /** Weak: {@link #STARS} holds this object, and the row is its key. */
        private final WeakReference<View> row;
        private final float density;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private final Rect place = new Rect();
        private WeakReference<View> picture = new WeakReference<>(null);
        private String id = "";
        private String login = "";
        private boolean live;
        private float x;
        private float y;

        Star(View row) {
            this.row = new WeakReference<>(row);
            density = row.getResources().getDisplayMetrics().density;
            float radius = 8 * density;
            for (int i = 0; i < 10; i++) {
                double angle = Math.PI * i / 5 - Math.PI / 2;
                float reach = i % 2 == 0 ? radius : radius * 0.46f;
                float px = (float) Math.cos(angle) * reach;
                float py = (float) Math.sin(angle) * reach;
                if (i == 0) shape.moveTo(px, py);
                else shape.lineTo(px, py);
            }
            shape.close();
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void become(String id, String login, boolean live) {
            if (id.equals(this.id)) return;
            this.id = id;
            this.login = login;
            this.live = live;
            picture = new WeakReference<>(null);
            changed();
        }

        void changed() {
            View view = row.get();
            if (view != null) view.invalidate();
        }

        /** Finds the star's middle in the row. False while the row has no size, or is another view by now. */
        private boolean locate() {
            View view = row.get();
            if (view == null || view.getWidth() == 0 || view.getHeight() == 0) return false;
            // React Native keeps a view it is done with for later and takes its label off.
            if (!id.equals(view.getTag())) return false;
            if (!live) {
                boolean mirrored = view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                x = mirrored ? 14 * density : view.getWidth() - 14 * density;
                y = view.getHeight() / 2f;
                return true;
            }
            View thumb = picture.get();
            if (thumb == null || !within(thumb, view)) {
                thumb = thumb(view, id, 0);
                picture = new WeakReference<>(thumb);
            }
            // No picture yet: the row is still loading.
            if (thumb == null || thumb.getWidth() == 0 || !(view instanceof ViewGroup)) return false;
            place.set(0, 0, thumb.getWidth(), thumb.getHeight());
            ((ViewGroup) view).offsetDescendantRectToMyCoords(thumb, place);
            x = place.right - 16 * density;
            y = place.top + 16 * density;
            return true;
        }

        private static boolean within(View child, View parent) {
            for (ViewParent up = child.getParent(); up != null; up = up.getParent()) if (up == parent) return true;
            return false;
        }

        /** The stream's picture. A vertical stream has a blurred one that fills the place, and its own in the middle. */
        private static View thumb(View view, String id, int depth) {
            Object tag = view.getTag();
            if (tag instanceof String && (tag.equals(id + "-flat-thumb") || tag.equals(id + "-vertical-blur"))) return view;
            if (!(view instanceof ViewGroup) || depth > 12) return null;
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = thumb(group.getChildAt(i), id, depth + 1);
                if (found != null) return found;
            }
            return null;
        }

        boolean at(float windowX, float windowY) {
            View view = row.get();
            if (view == null || !view.isAttachedToWindow() || !view.isShown() || !locate()) return false;
            if (!view.getGlobalVisibleRect(place) || !place.contains(Math.round(windowX), Math.round(windowY))) return false;
            int[] corner = new int[2];
            view.getLocationInWindow(corner);
            float reach = 20 * density;
            return Math.abs(windowX - corner[0] - x) <= reach && Math.abs(windowY - corner[1] - y) <= reach
                    && !covered(view, Math.round(windowX), Math.round(windowY));
        }

        @Override
        public void draw(Canvas canvas) {
            if (!Settings.isEnabled(KEY) || !locate()) return;
            boolean favorite = logins().contains(login);
            canvas.save();
            canvas.translate(x, y);
            if (live) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(BEHIND);
                canvas.drawCircle(0, 0, 12 * density, paint);
            }
            paint.setStrokeWidth(1.4f * density);
            paint.setStyle(favorite ? Paint.Style.FILL_AND_STROKE : Paint.Style.STROKE);
            paint.setColor(favorite ? PURPLE : live ? 0xE6FFFFFF : 0xFF8A8A94);
            canvas.drawPath(shape, paint);
            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Whether something drawn over the row is at this place, such as the mini player or the bar with the tabs. */
    private static boolean covered(View row, int x, int y) {
        View child = row;
        for (ViewParent up = row.getParent(); up instanceof ViewGroup; up = up.getParent()) {
            ViewGroup group = (ViewGroup) up;
            for (int i = group.indexOfChild(child) + 1; i < group.getChildCount(); i++) {
                if (draws(group.getChildAt(i), x, y, 0)) return true;
            }
            child = group;
        }
        return false;
    }

    private static boolean draws(View view, int x, int y, int depth) {
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() < 0.05f || depth > 40) return false;
        Rect place = new Rect();
        if (!view.getGlobalVisibleRect(place) || !place.contains(x, y)) return false;
        Drawable background = view.getBackground();
        if (background != null && background.getOpacity() != PixelFormat.TRANSPARENT) return true;
        // A plain view without a background shows nothing, although it does not say so.
        if (!(view instanceof ViewGroup)) return view.getClass() != View.class && !view.willNotDraw();
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) if (draws(group.getChildAt(i), x, y, depth + 1)) return true;
        return false;
    }

    // endregion
    // region The taps

    /** Injection point: the start of Application.onCreate. */
    public static void init(Context application) {
        if (!(application instanceof Application)) return;
        ((Application) application).registerActivityLifecycleCallbacks(new TwitchFavorites());
        // Names typed in the settings, and the switch, show on the rows behind the screen.
        Settings.onChange(() -> {
            if (Looper.myLooper() == Looper.getMainLooper()) redraw();
        });
    }

    private static void redraw() {
        for (Star star : new ArrayList<>(STARS.values())) star.changed();
    }

    @Override
    public void onActivityResumed(Activity activity) {
        if (watched.containsKey(activity) || !activity.getClass().getName().startsWith("tv.twitch.")) return;
        Window window = activity.getWindow();
        Window.Callback app = window == null ? null : window.getCallback();
        if (app == null) return;
        watched.put(activity, true);
        window.setCallback(watch(window, app));
    }

    /** The window's own callback, with the touches looked at first. */
    static Window.Callback watch(Window window, Window.Callback app) {
        Taps taps = new Taps(window);
        return (Window.Callback) Proxy.newProxyInstance(TwitchFavorites.class.getClassLoader(),
                new Class<?>[]{Window.Callback.class}, (proxy, method, values) -> {
                    if (values != null && values.length == 1 && values[0] instanceof MotionEvent
                            && method.getName().equals("dispatchTouchEvent") && taps.take((MotionEvent) values[0])) {
                        return true;
                    }
                    try {
                        return method.invoke(app, values);
                    } catch (InvocationTargetException e) {
                        // What the app threw, not a wrapper around it.
                        throw e.getCause();
                    }
                });
    }

    /**
     * The app sees a touch on a star like any other, so the list scrolls when it moves and a long press opens the menu.
     * Only when it ends as a tap does the app get a cancel instead of the end, which would have opened the channel.
     */
    private static final class Taps {
        /** Weak: the window holds this through its callback. */
        private final WeakReference<Window> window;
        private WeakReference<Star> touched = new WeakReference<>(null);
        private float downX;
        private float downY;

        Taps(Window window) {
            this.window = new WeakReference<>(window);
        }

        boolean take(MotionEvent event) {
            try {
                return read(event);
            } catch (RuntimeException e) {
                Logger.w("favorites: " + e.getClass().getSimpleName());
                touched.clear();
                return false;
            }
        }

        private boolean read(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                touched.clear();
                if (STARS.isEmpty() || !Settings.isEnabled(KEY)) return false;
                downX = event.getX();
                downY = event.getY();
                for (Star star : STARS.values()) {
                    if (!star.at(downX, downY)) continue;
                    touched = new WeakReference<>(star);
                    break;
                }
                return false;
            }
            Star star = touched.get();
            Window owner = window.get();
            if (star == null || owner == null) return false;
            float slop = ViewConfiguration.get(owner.getContext()).getScaledTouchSlop();
            if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN
                    || Math.hypot(event.getX() - downX, event.getY() - downY) > slop) {
                touched.clear();
                return false;
            }
            if (action != MotionEvent.ACTION_UP) return false;
            touched.clear();
            // The row may have moved on or gone while the finger was down.
            if (event.getEventTime() - event.getDownTime() > TAP_MS || !star.at(downX, downY)) return false;
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            owner.superDispatchTouchEvent(cancel);
            cancel.recycle();
            tapped(star);
            return true;
        }
    }

    private static void tapped(Star star) {
        boolean added = toggle(star.login);
        redraw();
        View view = star.row.get();
        if (view == null) return;
        try {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            Toast last = shown.get();
            if (last != null) last.cancel();
            Toast toast = Toast.makeText(view.getContext(), added
                    ? Strings.format("%s is a favorite. Pull down to move them to the top.", star.login)
                    : Strings.format("%s isn't a favorite anymore.", star.login), Toast.LENGTH_SHORT);
            shown = new WeakReference<>(toast);
            toast.show();
        } catch (RuntimeException e) {
            // The star itself has changed.
            Logger.d("favorites: no message: " + e.getClass().getSimpleName());
        }
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle state) {
    }

    @Override
    public void onActivityStarted(Activity activity) {
    }

    @Override
    public void onActivityPaused(Activity activity) {
    }

    @Override
    public void onActivityStopped(Activity activity) {
    }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle state) {
    }

    @Override
    public void onActivityDestroyed(Activity activity) {
        watched.remove(activity);
    }

    // endregion
}

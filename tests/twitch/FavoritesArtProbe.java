import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.HardwareRenderer;
import android.graphics.PixelFormat;
import android.graphics.RenderNode;
import android.graphics.Typeface;
import android.graphics.fonts.FontFamily;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Favorite streamers on ART: the order in answers shaped like Twitch's, then the stars on rows labeled by React Native's
 * own setTestId, in a window in memory that gets touches the way Android sends them. It leaves two pictures, live.png and
 * offline.png, beside the APK. Usage: ProbeRunner FavoritesArtProbe &lt;patched.apk&gt;; bin/test-twitch-favorites runs it.
 */
public final class FavoritesArtProbe {
    private static final String SHARED = "io.github.jordanwoodson.extension.shared.";
    private static final Map<String, Object> stored = new HashMap<>();
    private static final Set<SharedPreferences.OnSharedPreferenceChangeListener> listeners = new LinkedHashSet<>();
    private static SharedPreferences preferences;
    private static Method labeled;
    private static Object manager;
    private static int opened;
    private static int menus;

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        System.out.println("  ok: " + message);
    }

    private static Object editor(Map<String, Object> changes) {
        return Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.Editor.class},
            (proxy, method, values) -> {
                if (method.getName().startsWith("put")) {
                    changes.put((String) values[0], values[1]);
                    return proxy;
                }
                if (!method.getName().equals("apply")) throw new UnsupportedOperationException(method.getName());
                stored.putAll(changes);
                for (String key : changes.keySet()) for (var listener : listeners) listener.onSharedPreferenceChanged(preferences, key);
                return null;
            });
    }

    /** The system context of this process, under the name of the app it runs as, or Android refuses it settings and windows. */
    private static Context shell(Context system) throws Exception {
        Context shell = system.createPackageContext("com.android.shell", 0);
        for (Field field : shell.getClass().getDeclaredFields()) {
            field.setAccessible(true);
            if (field.getName().equals("mOpPackageName")) field.set(shell, "com.android.shell");
            if (field.getType() == AttributionSource.class) {
                field.set(shell, new AttributionSource.Builder(2000).setPackageName("com.android.shell").build());
            }
        }
        // Not an app Android knows, so it can't ask for the system's settings either: every one is its default.
        Class<?> provider = Class.forName("android.content.IContentProvider");
        Object empty = Proxy.newProxyInstance(FavoritesArtProbe.class.getClassLoader(), new Class<?>[]{provider},
            (proxy, method, values) -> method.getName().equals("call") ? new Bundle() : null);
        for (String table : new String[]{"Global", "Secure", "System"}) {
            Field holder = Class.forName("android.provider.Settings$" + table).getDeclaredField("sProviderHolder");
            holder.setAccessible(true);
            Field given = holder.getType().getDeclaredField("mContentProvider");
            given.setAccessible(true);
            given.set(holder.get(null), empty);
        }
        // What Android gives every app when it starts, from Android 16 on.
        try {
            Class<?> memory = Class.forName("com.android.internal.os.ApplicationSharedMemory");
            memory.getMethod("setInstance", memory).invoke(null, memory.getMethod("create").invoke(null));
        } catch (ClassNotFoundException e) {
            // An older Android.
        }
        fonts();
        return shell;
    }

    /** The system's fonts, which every app gets from the process it is forked from. */
    @SuppressWarnings("unchecked")
    private static void fonts() throws Exception {
        Object service = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "font");
        Object manager = Class.forName("com.android.internal.graphics.fonts.IFontManager$Stub")
            .getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, service);
        Object config = manager.getClass().getMethod("getFontConfig").invoke(manager);
        Class<?> system = Class.forName("android.graphics.fonts.SystemFonts");
        Map<String, FontFamily[]> fallback = null;
        for (Method build : system.getDeclaredMethods()) {
            if (build.getName().equals("buildSystemFallback") && build.getParameterCount() == 1) {
                build.setAccessible(true);
                fallback = (Map<String, FontFamily[]>) build.invoke(null, config);
            }
        }
        Method types = system.getDeclaredMethod("buildSystemTypefaces", config.getClass(), Map.class);
        types.setAccessible(true);
        Map<String, Typeface> fonts = (Map<String, Typeface>) types.invoke(null, config, fallback);
        System.out.println("  fonts: " + fonts.size() + " of " + fallback.size());
        Method install = Typeface.class.getDeclaredMethod("setSystemFontMap", Map.class);
        install.setAccessible(true);
        install.invoke(null, fonts);
    }

    private static Context settings(Context base) throws Exception {
        preferences = (SharedPreferences) Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
            new Class<?>[]{SharedPreferences.class}, (proxy, method, values) -> {
                switch (method.getName()) {
                    case "getBoolean": case "getString": return stored.getOrDefault((String) values[0], values[1]);
                    case "contains": return stored.containsKey((String) values[0]);
                    case "edit": return editor(new HashMap<>());
                    case "registerOnSharedPreferenceChangeListener":
                        listeners.add((SharedPreferences.OnSharedPreferenceChangeListener) values[0]);
                        return null;
                    default: throw new UnsupportedOperationException(method.getName());
                }
            });
        Context context = new ContextWrapper(base) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return preferences; }
            // The window and the toast belong to the shell, which runs this.
            @Override public String getPackageName() { return "com.android.shell"; }
            @Override public String getOpPackageName() { return "com.android.shell"; }
            @Override public AttributionSource getAttributionSource() {
                return new AttributionSource.Builder(2000).setPackageName("com.android.shell").build();
            }
        };
        Field field = Class.forName(SHARED + "settings.Settings").getDeclaredField("context");
        field.setAccessible(true);
        field.set(null, context);
        return context;
    }

    private static void set(String key, Object value) {
        preferences.edit().putString(key, String.valueOf(value)).apply();
        if (value instanceof Boolean) stored.put(key, value);
    }

    // region The order

    private static String change(String json) throws Exception {
        Method change = Class.forName(SHARED + "twitch.TwitchLists").getDeclaredMethod("change", byte[].class, boolean.class, boolean.class);
        change.setAccessible(true);
        byte[] body = json.replace('\'', '"').getBytes(StandardCharsets.UTF_8);
        byte[] changed = (byte[]) change.invoke(null, body, false, true);
        return changed == body ? "same" : new String(changed, StandardCharsets.UTF_8);
    }

    private static String names(String json) throws Exception {
        String changed = change(json);
        if (changed.equals("same")) return changed;
        StringBuilder names = new StringBuilder();
        var name = java.util.regex.Pattern.compile("\"login\":\"(\\w+)\"").matcher(changed);
        while (name.find()) names.append(name.group(1)).append(' ');
        return names.toString().trim();
    }

    private static String live(String... logins) {
        StringBuilder edges = new StringBuilder();
        for (int i = 0; i < logins.length; i++) {
            edges.append(i == 0 ? "" : ",").append("{'node':{'id':'").append(i).append("','stream':{'viewersCount':").append(9000000000L + i)
                .append(",'broadcaster':{'login':'").append(logins[i]).append("','title':'\u00e9\ud83d\udc9c / \\\"x\\\"'}}}}");
        }
        return "{'data':{'user':{'id':'1','followedLiveUsers':{'edges':[" + edges + "]}}},'extensions':{}}";
    }

    private static void order() throws Exception {
        set("favorite_channels", "Carl, @DORA,\n https://www.twitch.tv/erik?x=1 , nobody");
        check(names(live("anna", "bert", "carl", "dora", "erik", "finn")).equals("carl dora erik anna bert finn"), "favorites first, both parts in Twitch's order");
        check(names(live("anna", "ERIK")).equals("ERIK anna"), "any case");
        check(change(live("carl", "dora", "anna")).equals("same"), "already first: the same bytes");
        check(change(live("anna", "bert")).equals("same"), "no favorite live: the same bytes");
        check(change(live()).equals("same"), "nobody live");
        check(change("{'data':{'user':null}}").equals("same") && change("{'errors':[],'data':null}").equals("same"), "signed out or an error");
        check(change("{'data':{'user':{'followedLiveUsers':{'edges':null}}}}").equals("same"), "no list");
        check(change("not json \"followedLiveUsers\"").equals("same"), "not JSON");
        String odd = change("{'data':{'user':{'followedLiveUsers':{'edges':[null,{'node':null},{'node':{'stream':null}},{'node':{'stream':{'broadcaster':{'login':'carl'}}}}]}}}}");
        check(new JSONObject(odd).getJSONObject("data").getJSONObject("user").getJSONObject("followedLiveUsers").getJSONArray("edges").length() == 4, "empty entries stay");
        JSONObject before = new JSONObject(live("anna", "carl").replace('\'', '"'));
        JSONObject after = new JSONObject(change(live("anna", "carl")));
        JSONArray was = before.getJSONObject("data").getJSONObject("user").getJSONObject("followedLiveUsers").getJSONArray("edges");
        JSONArray is = after.getJSONObject("data").getJSONObject("user").getJSONObject("followedLiveUsers").getJSONArray("edges");
        check(was.getString(0).equals(is.getString(1)) && was.getString(1).equals(is.getString(0)), "nothing in a channel changes, emoji and large numbers included");
        String paged = change("{'data':{'currentUser':{'followedLiveUsers':{'pageInfo':{'hasNextPage':true},'edges':["
            + "{'cursor':'1','node':{'stream':{'streamBroadcaster':{'login':'anna'}}}},{'cursor':'2','node':{'stream':{'streamBroadcaster':{'login':'carl'}}}}]}}}}");
        JSONArray edges = new JSONObject(paged).getJSONObject("data").getJSONObject("currentUser").getJSONObject("followedLiveUsers").getJSONArray("edges");
        check(edges.getJSONObject(0).toString().contains("carl") && edges.getJSONObject(1).getString("cursor").equals("2"), "the native list: the next page still starts after the last cursor");
        check(names("[" + live("anna", "bert") + "," + live("anna", "dora") + "]").equals("anna bert dora anna"), "several answers in one");
        check(names("{'data':{'personalSections':[{'type':'FOLLOWED_SECTION','items':[{'user':{'login':'anna'}},{'user':{'login':'carl'}}]},"
            + "{'type':'RECS','items':[{'user':{'login':'bert'}},{'user':{'login':'dora'}}]}]}}").equals("carl anna bert dora"), "followed groups only");
        String[] many = new String[100];
        for (int i = 0; i < 100; i++) many[i] = "user" + i;
        many[99] = "carl";
        long start = System.nanoTime();
        check(names(live(many)).startsWith("carl user0 user1 "), "100 channels");
        System.out.println("  100 channels took " + (System.nanoTime() - start) / 1_000_000 + " ms");
        set("favorite_channels", "");
        System.out.println("PASS: order");
    }

    // endregion
    // region The stars

    private static Handler main;
    private static Context context;
    private static Window window;
    private static String output;
    private static int taps;
    private static Bitmap drawn;
    private static ScrollView list;
    private static LinearLayout rows;
    private static FrameLayout screen;
    private static float density;

    private static <T> T main(java.util.concurrent.Callable<T> task) throws Exception {
        FutureTask<T> future = new FutureTask<>(task);
        main.post(future);
        return future.get();
    }

    private static void label(View view, String id) {
        try {
            labeled.invoke(manager, view, id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int dp(float value) { return Math.round(value * density); }

    private static TextView text(String text, int color, int size) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(color);
        view.setTextSize(size);
        view.setSingleLine(true);
        return view;
    }

    private static View row(String login, boolean live, int color) {
        LinearLayout row = new LinearLayout(context);
        row.setPadding(0, dp(6), 0, dp(6));
        String id = (live ? "following-row-" : "following-offline-") + login;
        LinearLayout words = new LinearLayout(context);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(8), 0, 0, 0);
        if (live) {
            FrameLayout column = new FrameLayout(context);
            View picture = new View(context);
            picture.setBackgroundColor(color);
            label(picture, id + "-flat-thumb");
            column.addView(picture, -1, -1);
            row.addView(column, dp(128), dp(72));
            words.addView(text(login, Color.WHITE, 15));
            TextView title = text("Playing with chat, come say hi for a while", 0xFFBBBBBB, 13);
            label(title, id + "-title");
            words.addView(title);
            words.addView(text("Just Chatting", 0xFFBBBBBB, 13));
        } else {
            View picture = new View(context);
            picture.setBackgroundColor(color);
            row.addView(picture, dp(40), dp(40));
            words.addView(text(login, Color.WHITE, 15));
            words.addView(text("2 new videos", 0xFFBBBBBB, 13));
        }
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        label(row, id);
        row.setOnClickListener(view -> opened++);
        row.setOnLongClickListener(view -> { menus++; return true; });
        return row;
    }

    private static int[] star(int index) throws Exception {
        return main(() -> {
            View row = rows.getChildAt(index);
            int[] at = new int[2];
            row.getLocationInWindow(at);
            boolean live = ((String) row.getTag()).startsWith("following-row-");
            return new int[]{at[0] + (live ? dp(128 - 16) : row.getWidth() - dp(14)), at[1] + (live ? dp(6 + 16) : row.getHeight() / 2)};
        });
    }

    private static void touch(int action, long down, float x, float y) throws Exception {
        main(() -> {
            layout();
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
            window.getCallback().dispatchTouchEvent(event);
            event.recycle();
            return null;
        });
    }

    private static void tap(float x, float y) throws Exception {
        long down = SystemClock.uptimeMillis();
        touch(MotionEvent.ACTION_DOWN, down, x, y);
        // Before and after a view in a list looks pressed.
        Thread.sleep(taps++ % 2 == 0 ? 30 : 160);
        touch(MotionEvent.ACTION_UP, down, x + 2, y - 2);
        Thread.sleep(120);
    }

    private static void swipe(float x, float y, float toY, int duration) throws Exception {
        long down = SystemClock.uptimeMillis();
        touch(MotionEvent.ACTION_DOWN, down, x, y);
        for (int i = 1; i <= 15; i++) {
            Thread.sleep(duration / 15);
            if (toY != y) touch(MotionEvent.ACTION_MOVE, down, x, y + (toY - y) * i / 15);
        }
        touch(MotionEvent.ACTION_UP, down, x, toY);
        Thread.sleep(120);
    }

    private static String favorites() { return String.valueOf(stored.getOrDefault("favorite_channels", "")); }

    private static void touches() throws Exception {
        int[] anna = star(0);
        tap(anna[0], anna[1]);
        check(favorites().equals("anna") && opened == 0, "a tap on a star adds the channel and doesn't open it: " + favorites());
        tap(anna[0] + dp(150), anna[1] + dp(20));
        check(favorites().equals("anna") && opened == 1, "a tap elsewhere in the row opens the channel");
        tap(anna[0] - dp(80), anna[1] + dp(30));
        check(favorites().equals("anna") && opened == 2, "so does one on the rest of the picture");
        int[] carl = star(2);
        tap(carl[0], carl[1]);
        check(favorites().equals("anna, carl"), "a second one: " + favorites());
        tap(anna[0], anna[1]);
        check(favorites().equals("carl") && opened == 2, "a tap on a filled star takes it out: " + favorites());
        for (int i = 0; i < 6; i++) tap(anna[0], anna[1]);
        check(favorites().equals("carl"), "six quick taps end where they began: " + favorites());

        swipe(carl[0], carl[1], carl[1], 900);
        check(favorites().equals("carl") && menus == 1, "a long press on a star opens the menu and changes nothing");
        int[] far = star(4);
        swipe(far[0], far[1], far[1] - dp(200), 250);
        Thread.sleep(700);
        int scrolled = main(() -> list.getScrollY());
        check(scrolled > 0 && favorites().equals("carl") && opened == 2, "a swipe that starts on a star scrolls (" + scrolled + ") and changes nothing");
        main(() -> { list.scrollTo(0, rows.getHeight() - list.getHeight()); return null; });
        int last = main(() -> rows.getChildCount() - 1);
        int[] offline = star(last);
        tap(offline[0], offline[1]);
        check(favorites().equals("carl, off_line2") && opened == 2, "an offline channel: " + favorites());
        picture("offline");
        check(filled(last) && !filled(last - 1), "an offline favorite has a filled star, and only it");
        main(() -> { list.scrollTo(0, 0); return null; });
        Thread.sleep(300);

        View cover = main(() -> {
            View view = new View(context);
            view.setBackgroundColor(0xFF303030);
            screen.addView(view, new FrameLayout.LayoutParams(-1, dp(120), Gravity.TOP));
            return view;
        });
        Thread.sleep(300);
        tap(anna[0], anna[1]);
        check(favorites().equals("carl, off_line2"), "a star under something else isn't tapped");
        main(() -> { cover.setBackground(null); return null; });
        Thread.sleep(200);
        tap(anna[0], anna[1]);
        check(favorites().equals("carl, off_line2, anna"), "one under an empty view is: " + favorites());

        // React Native reuses its views: the label comes off, or another one goes on.
        opened = 0;
        main(() -> { rows.getChildAt(0).setTag(null); return null; });
        tap(anna[0], anna[1]);
        check(favorites().equals("carl, off_line2, anna") && opened == 1, "a view React Native is done with has no star");
        main(() -> { label(rows.getChildAt(0), "following-row-zoe"); label(((ViewGroup) ((ViewGroup) rows.getChildAt(0)).getChildAt(0)).getChildAt(0), "following-row-zoe-flat-thumb"); return null; });
        tap(anna[0], anna[1]);
        check(favorites().equals("carl, off_line2, anna, zoe"), "and with a new label the star of that channel: " + favorites());
        set("favorites", false);
        opened = 0;
        tap(anna[0], anna[1]);
        check(favorites().endsWith("zoe") && opened == 1, "switch off: a tap on the picture opens the channel");
        stored.put("favorites", true);
        set("favorite_channels", "carl, off_line2, anna");
        main(() -> { label(rows.getChildAt(0), "following-row-anna"); label(((ViewGroup) ((ViewGroup) rows.getChildAt(0)).getChildAt(0)).getChildAt(0), "following-row-anna-flat-thumb"); rows.invalidate(); return null; });
        picture("live");
        check(filled(0) && !filled(1) && filled(2) && !filled(3), "the live favorites have filled stars, and only they");
        System.out.println("PASS: stars");
    }

    private static void show() throws Exception {
        window = (Window) Class.forName("com.android.internal.policy.PhoneWindow").getConstructor(Context.class).newInstance(context);
        window.requestFeature(Window.FEATURE_NO_TITLE);
        density = context.getResources().getDisplayMetrics().density;
        screen = new FrameLayout(context);
        screen.setBackgroundColor(0xFF0E0E10);
        list = new ScrollView(context) {
            // There are no frames to wait for.
            @Override public void postInvalidateOnAnimation() { invalidate(); }
            @Override public void postInvalidateOnAnimation(int left, int top, int right, int bottom) { invalidate(); }
        };
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        rows = new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(dp(12), 0, dp(12), 0);
        int[] colors = {0xFF35506B, 0xFFE8E4DA, 0xFF6B3550, 0xFF111111, 0xFF9147FF, 0xFF4F6B35};
        String[] live = {"anna", "bert", "carl", "dora", "erik", "finn", "gina", "hugo"};
        for (int i = 0; i < live.length; i++) rows.addView(row(live[i], true, colors[i % colors.length]));
        for (int i = 0; i < 6; i++) rows.addView(row("off_line" + (i + 1) % 7, false, colors[i % colors.length]));
        rows.addView(row("off_line2", false, colors[2]));
        list.addView(rows);
        FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(-1, -1);
        place.topMargin = dp(60);
        screen.addView(list, place);
        window.setContentView(screen);
        View decor = window.getDecorView();
        // Android gives windows only to apps it started, so this one is in memory: attached, laid out and drawn by hand.
        Class<?> info = Class.forName("android.view.View$AttachInfo");
        Constructor<?> create = info.getDeclaredConstructors()[0];
        create.setAccessible(true);
        Object[] parts = new Object[create.getParameterCount()];
        for (int i = 0; i < parts.length; i++) {
            Class<?> part = create.getParameterTypes()[i];
            if (part == Handler.class) parts[i] = main;
            else if (part == Context.class) parts[i] = context;
            else if (part.getName().equals("android.view.Display")) parts[i] = context.getSystemService(DisplayManager.class).getDisplay(0);
            else if (part.isInterface()) parts[i] = nothing(part);
        }
        Object attached = create.newInstance(parts);
        // The clock presses and long presses are timed with.
        Class<?> rootType = Class.forName("android.view.ViewRootImpl");
        Object root = ProbeLocators.allocate(rootType);
        Field clock = rootType.getDeclaredField("mChoreographer");
        clock.setAccessible(true);
        clock.set(root, Choreographer.getInstance());
        Field attributes = rootType.getDeclaredField("mWindowAttributes");
        attributes.setAccessible(true);
        attributes.set(root, new WindowManager.LayoutParams());
        Field owner = info.getDeclaredField("mViewRootImpl");
        owner.setAccessible(true);
        owner.set(attached, root);
        // What makes views record what they draw for the graphics chip.
        Class<?> threaded = Class.forName("android.view.ThreadedRenderer");
        Field chip = info.getDeclaredField("mThreadedRenderer");
        chip.setAccessible(true);
        chip.set(attached, ProbeLocators.allocate(threaded));
        Field accelerated = info.getDeclaredField("mHardwareAccelerated");
        accelerated.setAccessible(true);
        accelerated.setBoolean(attached, true);
        Field parent = View.class.getDeclaredField("mParent");
        parent.setAccessible(true);
        parent.set(decor, nothing(ViewParent.class));
        Method attach = View.class.getDeclaredMethod("dispatchAttachedToWindow", info, int.class);
        attach.setAccessible(true);
        // Not the outermost view, which wants the window Android would have made.
        attach.invoke(screen, attached, View.VISIBLE);
        window.setCallback((Window.Callback) Proxy.newProxyInstance(FavoritesArtProbe.class.getClassLoader(), new Class<?>[]{Window.Callback.class},
            (proxy, method, values) -> method.getName().equals("dispatchTouchEvent") ? window.superDispatchTouchEvent((MotionEvent) values[0])
                : method.getReturnType() == boolean.class ? (Object) false : null));
        Class<?> favorites = Class.forName(SHARED + "twitch.TwitchFavorites");
        Method watch = favorites.getDeclaredMethod("watch", Window.class, Window.Callback.class);
        watch.setAccessible(true);
        window.setCallback((Window.Callback) watch.invoke(null, window, window.getCallback()));
        layout();
    }

    private static Object nothing(Class<?> type) {
        return Proxy.newProxyInstance(FavoritesArtProbe.class.getClassLoader(), new Class<?>[]{type},
            (proxy, method, values) -> method.getReturnType() == boolean.class ? (Object) method.getName().equals("getChildVisibleRect") : method.getReturnType() == int.class ? (Object) 0 : null);
    }

    private static void layout() {
        View decor = window.getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(dp(400), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dp(860), View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, dp(400), dp(860));
    }

    /** Drawn by the graphics chip, as on a phone: drawing in software leaves out what lies over a view group. */
    private static void picture(String name) throws Exception {
        int width = dp(400);
        int height = dp(860);
        ImageReader reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2,
            HardwareBuffer.USAGE_GPU_COLOR_OUTPUT | HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_CPU_READ_OFTEN);
        HardwareRenderer renderer = new HardwareRenderer();
        renderer.setSurface(reader.getSurface());
        main(() -> {
            layout();
            Method record = View.class.getDeclaredMethod("updateDisplayListIfDirty");
            record.setAccessible(true);
            renderer.setContentRoot((RenderNode) record.invoke(screen));
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw();
            return null;
        });
        Image image = null;
        for (int i = 0; i < 40 && image == null; i++) {
            Thread.sleep(50);
            image = reader.acquireLatestImage();
        }
        check(image != null, "a picture of " + name);
        Image.Plane plane = image.getPlanes()[0];
        Bitmap bitmap = Bitmap.createBitmap(plane.getRowStride() / plane.getPixelStride(), height, Bitmap.Config.ARGB_8888);
        bitmap.copyPixelsFromBuffer(plane.getBuffer());
        try (OutputStream out = new FileOutputStream(output + "/" + name + ".png")) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        drawn = bitmap;
        image.close();
        renderer.destroy();
        reader.close();
    }

    /** Whether the middle of a row's star has the color of a favorite in the last picture. */
    private static boolean filled(int index) throws Exception {
        int[] at = star(index);
        return drawn.getPixel(at[0], at[1]) == 0xFFA970FF;
    }

    // endregion

    public static void main(String[] args) throws Exception {
        ProbeLocators.load(args[0]);
        Looper.prepareMainLooper();
        main = new Handler(Looper.getMainLooper());
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Object system = thread.getMethod("systemMain").invoke(null);
        context = settings(shell((Context) thread.getMethod("getSystemContext").invoke(system)));
        set("favorites", true);
        order();
        Class<?> views = Class.forName("com.facebook.react.uimanager.BaseViewManager");
        labeled = views.getMethod("setTestId", View.class, String.class);
        manager = ProbeLocators.allocate(Class.forName("com.facebook.react.views.view.ReactViewManager"));
        show();
        output = new File(args[0]).getParent();
        new Thread(() -> {
            int status = 1;
            try {
                Thread.sleep(200);
                touches();
                status = 0;
            } catch (Throwable e) {
                System.out.println("FAILED: " + e);
                e.printStackTrace(System.out);
            }
            System.out.flush();
            System.exit(status);
        }).start();
        Looper.loop();
    }
}

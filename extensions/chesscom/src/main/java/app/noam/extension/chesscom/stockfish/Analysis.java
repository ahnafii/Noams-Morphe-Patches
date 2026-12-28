package app.noam.extension.chesscom.stockfish;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.noam.extension.chesscom.Features;
import app.noam.extension.chesscom.Utils;
import app.noam.extension.chesscom.arrows.Arrows;
import app.noam.extension.chesscom.gamereview.GameReview;

/**
 * Stockfish on the phone, offline: best-move arrows, and an eval bar where chess.com has none, on
 * the boards of the screens below. Live games against bots get arrows only; human live games get
 * arrows only when explicitly enabled. Daily games and puzzles never get it.
 */
public final class Analysis {
    /**
     * Screens with no engine of chess.com's own, which get the arrows and the eval bar: the game
     * explorer and finished games. Not a bot or coach game being played, and not chess.com's
     * engine-free analysis board (selfengineless), which only the page of a daily game in
     * progress opens.
     */
    private static final Set<String> SCREENS = new HashSet<>(Arrays.asList(
        "com.chess.features.explorer.GameExplorerActivity",
        "com.chess.features.live.archive.ArchivedLiveGameActivity",
        "com.chess.features.versusbots.archive.ArchivedBotGameActivityV2"
    ));
    private static final String[] BOT_GAME_PACKAGES = {
        "com.chess.features.versusbots.game.",
        "com.chess.features.versusbots.ui.game.",
        "com.chess.features.guidedcoachgame."
    };
    private static final String REVIEW_SCREEN = "com.chess.gamereview.v2.GameReviewActivity";
    /**
     * The analysis boards and Game Review draw chess.com's own eval bar, so they only get the arrows;
     * in a review by Lichess's servers, only on the moves Lichess did not mark.
     */
    private static final Set<String> ARROW_SCREENS = new HashSet<>(Arrays.asList(
        "com.chess.features.analysis.standalone.StandaloneAnalysisActivity",
        "com.chess.features.analysis.standalonev2.StandaloneAnalysisActivityV2",
        REVIEW_SCREEN
    ));

    public static final int[] DEPTHS = {14, 18, 22};
    public static final String[] DEPTH_NAMES = {"Quick", "Normal", "Deep"};
    private static final String DEPTH = "stockfish_depth";
    private static final String LINES = "stockfish_lines";
    private static final String ARROWS = "stockfish_arrows";
    private static final String BAR = "stockfish_bar";
    private static final String LIVE_GAMES = "stockfish_live_games";
    private static final String DEBUG_STATUS = "stockfish_debug_status";
    /** The engine holds its network in memory, so it stops when nothing has asked for a while. */
    private static final long IDLE_MS = 120_000;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "MorpheStockfish");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private static final Engine ENGINE = new Engine();
    private static final Runnable IDLE = () -> WORKER.execute(ENGINE::quit);

    /** The position the board shows now; older searches stop and their results are dropped. */
    private static volatile String wanted;
    private static WeakReference<View> wantedScreen = new WeakReference<>(null);
    private static volatile boolean searching;
    private static boolean failed;
    private static Method fenGetter;
    private static volatile String lastDebugStatus = "No Stockfish board callback recorded yet.";

    private Analysis() {}

    /** The position's FEN getter (an obfuscated interface method); set by the patch. */
    private static String fenMethod() {
        return "";
    }

    public static boolean enabled() {
        return Features.stockfishPatched() && Features.isEnabled(Features.STOCKFISH);
    }

    /** The board's view state got a new position. */
    public static void onPosition(Object position) {
        if (position == null) {
            debug("Board hook fired with a null position.");
            return;
        }
        if (!Features.stockfishPatched()) {
            debug("Board hook fired, but the app was not patched with Stockfish analysis.");
            return;
        }
        if (!Features.isEnabled(Features.STOCKFISH)) {
            debug("Board hook fired, but Stockfish analysis is switched off in Noam's Patches.");
            return;
        }
        // The first position is set while the screen is still being created.
        Activity activity = Utils.topActivity();
        if (activity == null) {
            debug("Board hook fired, but no current Activity was found.");
            return;
        }
        String activityName = activity.getClass().getName();
        List<String> screens = activeScreens(activity);
        String name = activityName;
        boolean withBar = false, botGame = false, liveGame = false, arrowScreen = false;
        for (String screen : screens) {
            if (SCREENS.contains(screen)) withBar = true;
            if (isBotGame(screen)) botGame = true;
            if (isLiveGame(screen)) liveGame = true;
            if (ARROW_SCREENS.contains(screen)) arrowScreen = true;
            if (!screen.equals(activityName) &&
                (isBotGame(screen) || isLiveGame(screen) || SCREENS.contains(screen) || ARROW_SCREENS.contains(screen))) {
                name = screen;
            }
        }
        liveGame &= !withBar;
        boolean disclose = botGame || liveGame;
        final boolean showBar = withBar;
        String screenType = botGame ? "bot game" : liveGame ? "live game" : withBar ? "finished-game/explorer screen" :
            arrowScreen ? "analysis/review screen" : "unsupported screen";
        debug("Board hook on " + name + " (" + screenType + ", host " + activityName + ").");
        if (liveGame && !liveGames()) {
            wanted = null;
            if (searching) ENGINE.stopSearch();
            MAIN.post(() -> Arrows.clearEngine(activity.getWindow().getDecorView()));
            debug("Ignored live game: enable Stockfish in live games for an agreed game.");
            return;
        }
        if (!withBar && !botGame && !liveGame && !arrowScreen) {
            debug("Ignored unsupported screen hosted by " + activityName + "; visible screens: " + screens + ".");
            return;
        }
        String fen = fen(position);
        if (fen == null) return;
        View decor = activity.getWindow().getDecorView();
        // In a review by Lichess's servers chess.com shows Lichess's better move on each move Lichess
        // marked; Stockfish looks at the other positions live.
        if (name.equals(REVIEW_SCREEN) && GameReview.lichessReview() && GameReview.lichessArrow(fen)) {
            wanted = null;
            if (searching) ENGINE.stopSearch();
            MAIN.post(() -> Arrows.clearEngine(decor));
            debug("Skipped this position because Lichess already supplied its move.");
            return;
        }
        if (fen.equals(wanted) && wantedScreen.get() == decor) return;
        WeakReference<View> screen = new WeakReference<>(decor);
        wanted = fen;
        wantedScreen = screen;
        if (searching) ENGINE.stopSearch();
        debug("Position accepted on " + name + "; preparing Stockfish and board overlay.");
        MAIN.removeCallbacks(IDLE);
        MAIN.post(() -> {
            View view = screen.get();
            if (view != null) {
                Arrows.clearEngine(view);
                if (disclose && !Arrows.showEngine(view, new int[0][], Float.NaN, 0, false, true)) {
                    debug("No arrow overlay is attached to this board. Check that Arrows in games was selected.");
                }
            }
        });
        WORKER.execute(() -> analyze(fen, screen, showBar, disclose));
    }

    private static boolean isBotGame(String activityName) {
        for (String prefix : BOT_GAME_PACKAGES) {
            if (activityName.startsWith(prefix)) return true;
        }
        return false;
    }

    private static List<String> activeScreens(Activity activity) {
        List<String> screens = new ArrayList<>();
        String host = activity.getClass().getName();
        screens.add(host);
        try {
            Object manager = activity.getClass().getMethod("getSupportFragmentManager").invoke(activity);
            appendActiveFragments(manager, screens, Collections.newSetFromMap(new IdentityHashMap<>()), 0);
        } catch (NoSuchMethodException ignored) {
            // This Activity does not use AndroidX fragments.
        } catch (Throwable throwable) {
            Utils.logError("Stockfish could not inspect the active screen", throwable);
            debug("Could not inspect child screens of " + host + ": " + throwable.getClass().getSimpleName() + ".");
        }
        return screens;
    }

    private static void appendActiveFragments(Object manager, List<String> screens, Set<Object> visited, int depth)
        throws ReflectiveOperationException {
        if (manager == null || depth >= 8) return;
        Object value = manager.getClass().getMethod("getFragments").invoke(manager);
        if (!(value instanceof Iterable)) return;
        for (Object fragment : (Iterable<?>) value) {
            if (fragment == null || !visited.add(fragment)) continue;
            Object visible = fragment.getClass().getMethod("isVisible").invoke(fragment);
            if (!Boolean.TRUE.equals(visible)) continue;
            screens.add(fragment.getClass().getName());
            Object childManager = fragment.getClass().getMethod("getChildFragmentManager").invoke(fragment);
            appendActiveFragments(childManager, screens, visited, depth + 1);
        }
    }

    private static boolean isLiveGame(String activityName) {
        return activityName.startsWith("com.chess.realchess.ui.game.")
            || activityName.startsWith("com.chess.features.live.")
            || activityName.startsWith("com.chess.features.gameplayv6.ui.");
    }

    private static void analyze(String fen, WeakReference<View> screen, boolean withBar, boolean disclose) {
        if (!fen.equals(wanted)) return;
        Context context = Utils.context();
        if (context == null) {
            debug("Cannot start Stockfish: app Context is unavailable.");
            return;
        }
        if (!ENGINE.ready()) {
            if (failed) {
                debug("Stockfish previously failed to start; restart the app and check its logs.");
                return;
            }
            if (!ENGINE.start(context)) {
                debug("Stockfish could not start. Check that the APK includes the arm64 Stockfish library.");
                MAIN.post(() -> Utils.toast("Stockfish could not start on this phone"));
                failed = true;
                return;
            }
        }
        debug("Stockfish started; searching at depth " + depth() + " with " + lines() + " line(s).");
        searching = true;
        Engine.Result result;
        try {
            result = ENGINE.analyze(fen, depth(), lines(), partial -> publish(fen, partial, screen, withBar, disclose));
        } finally {
            searching = false;
        }
        if (!result.valid()) {
            debug("Stockfish returned no valid move. Check Morphe logs for engine errors.");
        }
        publish(fen, result, screen, withBar, disclose);
        MAIN.removeCallbacks(IDLE);
        MAIN.postDelayed(IDLE, IDLE_MS);
    }

    private static void publish(
        String fen,
        Engine.Result result,
        WeakReference<View> screen,
        boolean withBar,
        boolean disclose
    ) {
        if (!fen.equals(wanted)) return;
        if (!result.valid()) {
            debug("No valid Stockfish result was available to display.");
            return;
        }
        int[][] moves = arrows() ? squares(result.moves) : new int[0][];
        float score = withBar && bar() ? result.score : Float.NaN;
        MAIN.post(() -> {
            View view = screen.get();
            if (view == null) {
                debug("Stockfish finished, but the board view was no longer available.");
            } else if (!fen.equals(wanted)) {
                debug("Discarded a Stockfish result for an older board position.");
            } else if (Arrows.showEngine(view, moves, score, result.mate, result.over, disclose)) {
                debug("Displayed " + moves.length + " Stockfish arrow(s) at depth " + result.depth + ".");
            } else {
                debug("Stockfish found " + moves.length + " move(s), but no board overlay was attached. Check that Arrows in games was selected.");
            }
        });
    }

    /** UCI moves ("e2e4", "e7e8q") as from and to squares (a1 = 0). */
    private static int[][] squares(List<String> moves) {
        int[][] squares = new int[moves.size()][];
        for (int i = 0; i < squares.length; i++) {
            String move = moves.get(i);
            squares[i] = new int[]{
                move.charAt(0) - 'a' + 8 * (move.charAt(1) - '1'),
                move.charAt(2) - 'a' + 8 * (move.charAt(3) - '1'),
            };
        }
        return squares;
    }

    /** The position as a FEN with all six fields, or null. */
    private static String fen(Object position) {
        try {
            if (fenGetter == null) fenGetter = findFenGetter(position.getClass());
            if (fenGetter == null) {
                debug("Could not find the obfuscated FEN getter for position type " + position.getClass().getName() + ".");
                return null;
            }
            Object value = fenGetter.invoke(position);
            if (!(value instanceof String)) {
                debug("The position's FEN getter returned a non-string value.");
                return null;
            }
            String[] fields = ((String) value).trim().split(" +");
            if (fields.length != 6 || fields[0].split("/", -1).length != 8) {
                debug("The position's FEN was invalid.");
                return null;
            }
            StringBuilder fen = new StringBuilder(fields[0]);
            for (int i = 1; i < fields.length; i++) fen.append(' ').append(fields[i]);
            return fen.toString();
        } catch (Throwable throwable) {
            Utils.logError("Stockfish could not read the board position", throwable);
            debug("Reading the board position failed: " + throwable.getClass().getSimpleName() + ".");
            return null;
        }
    }

    private static Method findFenGetter(Class<?> type) {
        String name = fenMethod();
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Class<?> implemented : c.getInterfaces()) {
                try {
                    Method method = implemented.getMethod(name);
                    if (method.getReturnType() == String.class) return method;
                } catch (NoSuchMethodException ignored) {
                    // Not this interface.
                }
            }
        }
        return null;
    }

    public static int depthIndex() {
        SharedPreferences preferences = Features.preferences();
        int index = preferences == null ? 1 : preferences.getInt(DEPTH, 1);
        return Math.max(0, Math.min(DEPTHS.length - 1, index));
    }

    public static void setDepthIndex(int index) {
        SharedPreferences preferences = Features.preferences();
        if (preferences != null) preferences.edit().putInt(DEPTH, index).apply();
        wanted = null;
    }

    private static int depth() {
        return DEPTHS[depthIndex()];
    }

    public static int lines() {
        SharedPreferences preferences = Features.preferences();
        int lines = preferences == null ? 2 : preferences.getInt(LINES, 2);
        return Math.max(1, Math.min(3, lines));
    }

    public static void setLines(int lines) {
        SharedPreferences preferences = Features.preferences();
        if (preferences != null) preferences.edit().putInt(LINES, lines).apply();
        wanted = null;
    }

    public static boolean arrows() {
        SharedPreferences preferences = Features.preferences();
        return preferences == null || preferences.getBoolean(ARROWS, true);
    }

    public static void setArrows(boolean on) {
        SharedPreferences preferences = Features.preferences();
        if (preferences != null) preferences.edit().putBoolean(ARROWS, on).apply();
        wanted = null;
    }

    public static boolean bar() {
        SharedPreferences preferences = Features.preferences();
        return preferences == null || preferences.getBoolean(BAR, true);
    }

    public static void setBar(boolean on) {
        SharedPreferences preferences = Features.preferences();
        if (preferences != null) preferences.edit().putBoolean(BAR, on).apply();
        wanted = null;
    }

    public static boolean liveGames() {
        SharedPreferences preferences = Features.preferences();
        return preferences != null && preferences.getBoolean(LIVE_GAMES, false);
    }

    public static String debugStatus() {
        SharedPreferences preferences = Features.preferences();
        return preferences == null
            ? lastDebugStatus
            : preferences.getString(DEBUG_STATUS, lastDebugStatus);
    }

    private static void debug(String status) {
        lastDebugStatus = status;
        SharedPreferences preferences = Features.preferences();
        if (preferences != null) preferences.edit().putString(DEBUG_STATUS, status).apply();
        Utils.log("Stockfish diagnostic: " + status);
    }

    public static void setLiveGames(boolean on) {
        SharedPreferences preferences = Features.preferences();
        if (preferences != null) preferences.edit().putBoolean(LIVE_GAMES, on).apply();
        wanted = null;
        if (searching) ENGINE.stopSearch();
        View screen = wantedScreen.get();
        if (!on && screen != null) MAIN.post(() -> Arrows.clearEngine(screen));
    }
}

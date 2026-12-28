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
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.noam.extension.chesscom.Features;
import app.noam.extension.chesscom.Utils;
import app.noam.extension.chesscom.arrows.Arrows;
import app.noam.extension.chesscom.gamereview.BoardUtil;
import app.noam.extension.chesscom.gamereview.GameReview;
import app.noam.extension.chesscom.gamereview.LichessMath;
import app.noam.extension.chesscom.gamereview.OpeningBook;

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
    private static volatile EvaluatedPosition lastEvaluatedPosition;
    private static volatile RatedMove lastRatedMove;
    private static final List<String> gameMoveHistory = new ArrayList<>();
    private static String gameStartFen;
    private static String lastGameFen;
    private static String gameHistoryScreenName;
    private static WeakReference<View> gameHistoryScreen = new WeakReference<>(null);
    private static boolean failed;
    private static Method fenGetter;
    private static volatile String lastDebugStatus = "No Stockfish board callback recorded yet.";

    private static final class EvaluatedPosition {
        final String fen;
        final String screenName;
        final WeakReference<View> screen;
        final float score;
        final int mate;
        final float[] lineScores;
        final int candidateCount;
        final int requestedLines;
        final String bestMove;

        EvaluatedPosition(String fen, String screenName, View screen, Engine.Result result) {
            this.fen = fen;
            this.screenName = screenName;
            this.screen = new WeakReference<>(screen);
            this.score = result.score;
            this.mate = result.mate;
            this.lineScores = result.lineScores.clone();
            this.candidateCount = result.moves.size();
            this.requestedLines = result.lineScores.length;
            this.bestMove = result.moves.isEmpty() ? null : result.moves.get(0);
        }
    }

    private static final class MoveToRate {
        final float beforeScore;
        final int beforeMate;
        final float[] lineScores;
        final int candidateCount;
        final int requestedLines;
        final boolean whiteMoved;
        final int from;
        final int to;
        final String playedMove;
        final String bestMove;

        MoveToRate(EvaluatedPosition before, boolean whiteMoved, int from, int to, String playedMove) {
            this.beforeScore = before.score;
            this.beforeMate = before.mate;
            this.lineScores = before.lineScores;
            this.candidateCount = before.candidateCount;
            this.requestedLines = before.requestedLines;
            this.whiteMoved = whiteMoved;
            this.from = from;
            this.to = to;
            this.playedMove = playedMove;
            this.bestMove = before.bestMove;
        }
    }

    private static final class RatedMove {
        final int from;
        final int to;
        final String category;

        RatedMove(int from, int to, String category) {
            this.from = from;
            this.to = to;
            this.category = category;
        }
    }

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
            resetMoveTracking();
            if (searching) ENGINE.stopSearch();
            MAIN.post(() -> Arrows.clearEngine(activity.getWindow().getDecorView()));
            debug("Ignored live game: enable Stockfish in live games for an agreed game.");
            return;
        }
        if (!withBar && !botGame && !liveGame && !arrowScreen) {
            resetMoveTracking();
            debug("Ignored unsupported screen hosted by " + activityName + "; visible screens: " + screens + ".");
            return;
        }
        if (!botGame && !liveGame) resetMoveTracking();
        String fen = fen(position);
        if (fen == null) return;
        View decor = activity.getWindow().getDecorView();
        Boolean playerWhite = Arrows.playerIsWhite(decor);
        boolean playerToMove = playerWhite == null || playerWhite == isWhiteToMove(fen);
        if (playerToMove) lastRatedMove = null;
        // In a review by Lichess's servers chess.com shows Lichess's better move on each move Lichess
        // marked; Stockfish looks at the other positions live.
        if (name.equals(REVIEW_SCREEN) && GameReview.lichessReview() && GameReview.lichessArrow(fen)) {
            wanted = null;
            resetMoveTracking();
            if (searching) ENGINE.stopSearch();
            MAIN.post(() -> Arrows.clearEngine(decor));
            debug("Skipped this position because Lichess already supplied its move.");
            return;
        }
        if (fen.equals(wanted) && wantedScreen.get() == decor) return;
        final String analysisScreenName = name;
        EvaluatedPosition previous = lastEvaluatedPosition;
        if (previous != null && (!analysisScreenName.equals(previous.screenName) || previous.screen.get() != decor
            || isNewGame(previous.fen, fen))) {
            resetMoveTracking();
            previous = null;
        }
        if (botGame || liveGame) recordGamePosition(fen, analysisScreenName, decor);
        MoveToRate moveToRate = botGame || liveGame ? moveToRate(previous, fen, analysisScreenName, decor) : null;
        if (moveToRate != null) lastRatedMove = null;
        String openingStart = gameStartFen;
        List<String> openingMoves = new ArrayList<>(gameMoveHistory);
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
        WORKER.execute(() -> analyze(
            fen, screen, analysisScreenName, showBar, disclose, moveToRate, playerToMove, openingStart, openingMoves
        ));
    }

    private static void recordGamePosition(String fen, String screenName, View screen) {
        if (gameStartFen == null || lastGameFen == null || !screenName.equals(gameHistoryScreenName)
            || gameHistoryScreen.get() != screen || isNewGame(lastGameFen, fen)) {
            resetGameHistory(fen, screenName, screen);
            return;
        }
        if (fen.equals(lastGameFen)) return;
        if (!isSinglePly(lastGameFen, fen)) {
            resetGameHistory(fen, screenName, screen);
            return;
        }
        boolean whiteMoved = isWhiteToMove(lastGameFen);
        int[] move = playedMove(lastGameFen, fen, whiteMoved);
        String uci = move == null ? null : uciMove(lastGameFen, fen, move, whiteMoved);
        if (uci == null) {
            resetGameHistory(fen, screenName, screen);
            return;
        }
        gameMoveHistory.add(uci);
        lastGameFen = fen;
    }

    private static void resetGameHistory(String fen, String screenName, View screen) {
        gameMoveHistory.clear();
        gameStartFen = fen;
        lastGameFen = fen;
        gameHistoryScreenName = screenName;
        gameHistoryScreen = new WeakReference<>(screen);
    }

    private static String uciMove(String beforeFen, String afterFen, int[] move, boolean whiteMoved) {
        int from = fenSquare(move[0]), to = fenSquare(move[1]);
        String uci = BoardUtil.squareName(from) + BoardUtil.squareName(to);
        uci = BoardUtil.normalizeCastling(BoardUtil.parseBoard(beforeFen), uci);
        char[] before = boardFromFen(beforeFen), after = boardFromFen(afterFen);
        if (before == null || after == null) return null;
        char pawn = whiteMoved ? 'P' : 'p';
        if (before[move[0]] == pawn && (move[1] / 8 == (whiteMoved ? 7 : 0))) {
            char promoted = Character.toLowerCase(after[move[1]]);
            if (promoted == 'q' || promoted == 'r' || promoted == 'b' || promoted == 'n') uci += promoted;
        }
        return uci;
    }

    private static int fenSquare(int square) {
        return (7 - square / 8) * 8 + square % 8;
    }

    private static boolean openingBookMove(String startFen, List<String> moves) {
        if (startFen == null || moves.isEmpty()) return false;
        OpeningBook.Match match = OpeningBook.lookup(startFen, moves);
        return match != null && match.bookPlies >= moves.size();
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

    private static void analyze(
        String fen,
        WeakReference<View> screen,
        String screenName,
        boolean withBar,
        boolean disclose,
        MoveToRate moveToRate,
        boolean playerToMove,
        String openingStart,
        List<String> openingMoves
    ) {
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
        boolean bookMove = moveToRate != null && openingBookMove(openingStart, openingMoves);
        debug("Stockfish started; searching at depth " + depth() + " with " + lines() + " line(s).");
        searching = true;
        Engine.Result result;
        try {
            result = ENGINE.analyze(fen, depth(), lines(),
                partial -> publish(
                    fen, screenName, partial, screen, withBar, disclose, moveToRate, playerToMove, bookMove, false
                ));
        } finally {
            searching = false;
        }
        if (!result.valid()) {
            debug("Stockfish returned no valid move. Check Morphe logs for engine errors.");
        }
        publish(fen, screenName, result, screen, withBar, disclose, moveToRate, playerToMove, bookMove, true);
        MAIN.removeCallbacks(IDLE);
        MAIN.postDelayed(IDLE, IDLE_MS);
    }

    private static void publish(
        String fen,
        String screenName,
        Engine.Result result,
        WeakReference<View> screen,
        boolean withBar,
        boolean disclose,
        MoveToRate moveToRate,
        boolean playerToMove,
        boolean bookMove,
        boolean finalResult
    ) {
        if (!fen.equals(wanted)) return;
        if (!result.valid()) {
            debug("No valid Stockfish result was available to display.");
            return;
        }
        int[][] moves = arrows() ? predictionMoves(result, playerToMove) : new int[0][];
        float score = withBar && bar() ? result.score : Float.NaN;
        if (finalResult && fen.equals(wanted)) {
            if (moveToRate != null) {
                String category = rateMove(moveToRate, result, fen, bookMove);
                if (category != null) lastRatedMove = new RatedMove(moveToRate.from, moveToRate.to, category);
            }
            View view = screen.get();
            if (view != null) lastEvaluatedPosition = new EvaluatedPosition(fen, screenName, view, result);
        }
        RatedMove ratedMove = arrows() && !playerToMove ? lastRatedMove : null;
        MAIN.post(() -> {
            View view = screen.get();
            if (view == null) {
                debug("Stockfish finished, but the board view was no longer available.");
            } else if (!fen.equals(wanted)) {
                debug("Discarded a Stockfish result for an older board position.");
            } else if (Arrows.showEngine(
                view,
                moves,
                score,
                result.mate,
                result.over,
                disclose,
                playerToMove,
                ratedMove == null ? null : new int[]{ratedMove.from, ratedMove.to},
                ratedMove == null ? null : ratedMove.category
            )) {
                debug("Displayed " + moves.length + " principal-variation arrow(s) at depth " + result.depth + ".");
            } else {
                debug("Stockfish found " + moves.length + " move(s), but no board overlay was attached. Check that Arrows in games was selected.");
            }
        });
    }

    /** The best move and its predicted reply from Stockfish's principal variation. */
    private static int[][] predictionMoves(Engine.Result result, boolean playerToMove) {
        List<String> pv = result.pv.isEmpty()
            ? (result.moves.isEmpty() ? Collections.emptyList() : Collections.singletonList(result.moves.get(0)))
            : result.pv;
        int[][] moves = new int[Math.min(playerToMove ? 2 : 1, pv.size())][];
        int count = 0;
        for (int i = 0; i < moves.length; i++) {
            String move = pv.get(i);
            if (move.length() < 4 || move.charAt(0) < 'a' || move.charAt(0) > 'h'
                || move.charAt(1) < '1' || move.charAt(1) > '8'
                || move.charAt(2) < 'a' || move.charAt(2) > 'h'
                || move.charAt(3) < '1' || move.charAt(3) > '8') break;
            moves[count++] = new int[]{
                move.charAt(0) - 'a' + 8 * (move.charAt(1) - '1'),
                move.charAt(2) - 'a' + 8 * (move.charAt(3) - '1'),
            };
        }
        return count == moves.length ? moves : Arrays.copyOf(moves, count);
    }

    private static MoveToRate moveToRate(EvaluatedPosition previous, String fen, String screenName, View screen) {
        if (previous == null || !previous.screenName.equals(screenName) || previous.screen.get() != screen
            || !previous.fen.equals(wanted) || !isSinglePly(previous.fen, fen)) return null;
        String[] fields = previous.fen.split(" +");
        boolean whiteMoved = "w".equals(fields[1]);
        Boolean playerWhite = Arrows.playerIsWhite(screen);
        if (playerWhite == null || playerWhite != whiteMoved) return null;
        int[] playedMove = playedMove(previous.fen, fen, whiteMoved);
        if (playedMove == null) return null;
        String uci = uciMove(previous.fen, fen, playedMove, whiteMoved);
        return uci == null ? null : new MoveToRate(previous, whiteMoved, playedMove[0], playedMove[1], uci);
    }

    private static int[] playedMove(String beforeFen, String afterFen, boolean whiteMoved) {
        char[] before = boardFromFen(beforeFen), after = boardFromFen(afterFen);
        if (before == null || after == null) return null;

        char king = whiteMoved ? 'K' : 'k';
        int kingFrom = -1, kingTo = -1;
        for (int square = 0; square < 64; square++) {
            if (before[square] == king && after[square] != king) kingFrom = square;
            if (after[square] == king && before[square] != king) kingTo = square;
        }
        if (kingFrom != -1 && kingTo != -1) return new int[]{kingFrom, kingTo};

        int from = -1, to = -1;
        for (int square = 0; square < 64; square++) {
            if (isPieceOfColor(before[square], whiteMoved) && !isPieceOfColor(after[square], whiteMoved)) {
                if (from != -1) return null;
                from = square;
            }
            if (isPieceOfColor(after[square], whiteMoved) && before[square] != after[square]) {
                if (to != -1) return null;
                to = square;
            }
        }
        return from == -1 || to == -1 ? null : new int[]{from, to};
    }

    private static char[] boardFromFen(String fen) {
        String[] fields = fen.split(" +");
        if (fields.length == 0) return null;
        char[] board = new char[64];
        int rank = 7, file = 0;
        for (int i = 0; i < fields[0].length(); i++) {
            char square = fields[0].charAt(i);
            if (square == '/') {
                if (file != 8 || rank == 0) return null;
                rank--;
                file = 0;
            } else if (square >= '1' && square <= '8') {
                file += square - '0';
            } else if (isPiece(square)) {
                if (file >= 8) return null;
                board[rank * 8 + file++] = square;
            } else {
                return null;
            }
            if (file > 8) return null;
        }
        return rank == 0 && file == 8 ? board : null;
    }

    private static boolean isPiece(char piece) {
        return "pnbrqkPNBRQK".indexOf(piece) >= 0;
    }

    private static boolean isPieceOfColor(char piece, boolean white) {
        return piece != '\0' && Character.isUpperCase(piece) == white;
    }

    private static boolean isWhiteToMove(String fen) {
        String[] fields = fen.split(" +");
        return fields.length > 1 && "w".equals(fields[1]);
    }

    private static boolean isSinglePly(String before, String after) {
        String[] first = before.split(" +"), second = after.split(" +");
        if (first.length != 6 || second.length != 6 || first[0].equals(second[0])) return false;
        try {
            int oldFullmove = Integer.parseInt(first[5]), newFullmove = Integer.parseInt(second[5]);
            return "w".equals(first[1])
                ? "b".equals(second[1]) && newFullmove == oldFullmove
                : "b".equals(first[1]) && "w".equals(second[1]) && newFullmove == oldFullmove + 1;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static boolean isNewGame(String before, String after) {
        String[] first = before.split(" +"), second = after.split(" +");
        if (first.length != 6 || second.length != 6) return false;
        try {
            return Integer.parseInt(first[5]) > 1 && Integer.parseInt(second[5]) == 1;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static String rateMove(MoveToRate move, Engine.Result afterResult, String fen, boolean bookMove) {
        float afterScore = afterResult.score;
        if (Float.isNaN(afterScore) || Float.isInfinite(afterScore)) return null;
        String judgment = LichessMath.judgment(
            move.beforeScore, move.beforeMate, afterScore, afterResult.mate, move.whiteMoved
        );
        if (judgment != null) {
            return LichessMath.lostMate(move.beforeScore, move.beforeMate, afterScore, afterResult.mate, move.whiteMoved)
                ? "MISS" : judgment.toUpperCase(Locale.ROOT);
        }
        if (bookMove) return "BOOK";
        if (isForced(move)) return "FORCED";
        boolean best = isBestMove(move);
        if (best && isBrilliantSacrifice(move, afterResult, fen)) return "BRILLIANT";
        if (best && hasOnlyGoodMove(move)) return "GREAT_FIND";
        if (isTrickyMove(move, afterResult)) return "TRICKY";
        if (best) return "BEST";
        return LichessMath.unjudged(
            move.beforeScore, move.beforeMate, afterScore, afterResult.mate, move.whiteMoved
        ).toUpperCase(Locale.ROOT);
    }

    private static boolean isBrilliantSacrifice(MoveToRate move, Engine.Result afterResult, String fen) {
        if (afterResult.pv.isEmpty()) return false;
        String reply = afterResult.pv.get(0);
        if (reply.length() < 4 || reply.charAt(2) < 'a' || reply.charAt(2) > 'h'
            || reply.charAt(3) < '1' || reply.charAt(3) > '8') return false;
        int replyTo = reply.charAt(2) - 'a' + 8 * (reply.charAt(3) - '1');
        if (replyTo != move.to) return false;
        char[] board = boardFromFen(fen);
        if (board == null || !isPieceOfColor(board[move.to], move.whiteMoved)) return false;
        char piece = Character.toLowerCase(board[move.to]);
        return piece == 'q' || piece == 'r' || piece == 'b' || piece == 'n';
    }

    private static boolean isBestMove(MoveToRate move) {
        return move.bestMove != null && move.bestMove.equals(move.playedMove);
    }

    private static boolean isForced(MoveToRate move) {
        return move.requestedLines > 1 && move.candidateCount == 1;
    }

    private static boolean isTrickyMove(MoveToRate move, Engine.Result afterResult) {
        return move.requestedLines > 1 && !afterResult.over && afterResult.moves.size() == 1;
    }

    private static boolean hasOnlyGoodMove(MoveToRate move) {
        if (move.candidateCount < 2 || move.lineScores.length < 2) return false;
        float sign = move.whiteMoved ? 1f : -1f;
        return sign * (move.lineScores[0] - move.lineScores[1]) >= 1f;
    }

    private static void resetMoveTracking() {
        lastEvaluatedPosition = null;
        lastRatedMove = null;
        gameMoveHistory.clear();
        gameStartFen = null;
        lastGameFen = null;
        gameHistoryScreenName = null;
        gameHistoryScreen = new WeakReference<>(null);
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

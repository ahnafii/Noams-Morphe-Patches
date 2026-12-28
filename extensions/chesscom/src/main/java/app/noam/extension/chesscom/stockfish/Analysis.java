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
import java.util.concurrent.ThreadLocalRandom;

import app.noam.extension.chesscom.Features;
import app.noam.extension.chesscom.Utils;
import app.noam.extension.chesscom.arrows.Arrows;
import app.noam.extension.chesscom.gamereview.BoardUtil;
import app.noam.extension.chesscom.gamereview.GameReview;
import app.noam.extension.chesscom.gamereview.LichessMath;
import app.noam.extension.chesscom.gamereview.OpeningBook;
import app.noam.extension.chesscom.lichesspuzzle.LichessPuzzles;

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
    private static final String BOT_SETUP_SCREEN = "com.chess.features.versusbots.groups.BotGameSetupActivity";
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
    private static final String RANK_START = "stockfish_rank_start";
    private static final String RANK_END = "stockfish_rank_end";
    private static final String LAST_RECAP = "stockfish_last_recap";
    private static final int MAX_MOVE_RANK = 50;
    private static final float MAX_ALTERNATIVE_LOSS = 0.5f;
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
    private static volatile WeakReference<Object> lastPosition = new WeakReference<>(null);
    private static WeakReference<View> wantedScreen = new WeakReference<>(null);
    private static volatile boolean searching;
    private static volatile EvaluatedPosition lastEvaluatedPosition;
    private static volatile RatedMove lastRatedMove;
    private static final List<String> gameMoveHistory = new ArrayList<>();
    private static final List<String> gameRatedCategories = new ArrayList<>();
    private static int opponentMovesObserved;
    private static int opponentCapturesObserved;
    private static final int[] opponentPieceCounts = new int[6];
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
        final int selectedRank;
        final String thinkTime;
        final List<String> selectedLine;
        final List<String> bestLine;

        EvaluatedPosition(String fen, String screenName, View screen, Engine.Result result,
                          int selectedRank, boolean bookMove) {
            this.fen = fen;
            this.screenName = screenName;
            this.screen = new WeakReference<>(screen);
            this.score = result.score;
            this.mate = result.mate;
            this.lineScores = result.lineScores.clone();
            this.candidateCount = result.moves.size();
            this.requestedLines = result.lineScores.length;
            this.bestMove = result.moves.isEmpty() ? null : result.moves.get(0);
            this.selectedRank = result.moves.isEmpty() ? 1 : Math.min(selectedRank, result.moves.size());
            this.thinkTime = estimateThinkTime(result, this.selectedRank, bookMove);
            List<String> line = this.selectedRank <= result.variations.size()
                ? result.variations.get(this.selectedRank - 1) : Collections.emptyList();
            this.selectedLine = line.isEmpty() ? result.pv : new ArrayList<>(line);
            this.bestLine = new ArrayList<>(result.pv);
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
        final String beforeFen;
        final List<String> bestLine;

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
            this.beforeFen = before.fen;
            this.bestLine = before.bestLine;
        }
    }

    private static final class RatedMove {
        final int from;
        final int to;
        final String category;
        final String playedMove;
        final String bestMove;
        final float evaluationLoss;
        final String beforeFen;
        final List<String> bestLine;
        boolean savedAsPuzzle;

        RatedMove(int from, int to, String category, String playedMove, String bestMove, float evaluationLoss,
                  String beforeFen, List<String> bestLine) {
            this.from = from;
            this.to = to;
            this.category = category;
            this.playedMove = playedMove;
            this.bestMove = bestMove;
            this.evaluationLoss = evaluationLoss;
            this.beforeFen = beforeFen;
            this.bestLine = new ArrayList<>(bestLine);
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
        lastPosition = new WeakReference<>(position);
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
        boolean botSetup = false;
        for (String screen : screens) {
            if (SCREENS.contains(screen)) withBar = true;
            if (isBotGame(screen)) botGame = true;
            if (isBotSetup(screen)) botSetup = true;
            if (isLiveGame(screen)) liveGame = true;
            if (ARROW_SCREENS.contains(screen)) arrowScreen = true;
            if (!screen.equals(activityName) &&
                (isBotGame(screen) || isBotSetup(screen) || isLiveGame(screen) || SCREENS.contains(screen)
                    || ARROW_SCREENS.contains(screen))) {
                name = screen;
            }
        }
        liveGame &= !withBar;
        boolean disclose = botGame || liveGame;
        final boolean showBar = withBar;
        String screenType = botGame ? "bot game" : liveGame ? "live game" : withBar ? "finished-game/explorer screen" :
            arrowScreen ? "analysis/review screen" : botSetup ? "bot setup" : "unsupported screen";
        debug("Board hook on " + name + " (" + screenType + ", host " + activityName + ").");
        if (liveGame && !liveGames()) {
            wanted = null;
            resetMoveTracking();
            if (searching) ENGINE.stopSearch();
            MAIN.post(() -> Arrows.clearEngine(activity.getWindow().getDecorView()));
            debug("Ignored live game: enable Stockfish in live games for an agreed game.");
            return;
        }
        if (botSetup && !withBar && !botGame && !liveGame && !arrowScreen) {
            resetMoveTracking();
            debug("Skipped the bot setup screen; Stockfish analysis starts when the game board opens.");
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
        recordOpponentStyle(lastGameFen, move, whiteMoved, screen);
        gameMoveHistory.add(uci);
        lastGameFen = fen;
    }

    private static void resetGameHistory(String fen, String screenName, View screen) {
        persistGameRecap();
        gameMoveHistory.clear();
        gameRatedCategories.clear();
        opponentMovesObserved = 0;
        opponentCapturesObserved = 0;
        Arrays.fill(opponentPieceCounts, 0);
        gameStartFen = fen;
        lastGameFen = fen;
        gameHistoryScreenName = screenName;
        gameHistoryScreen = new WeakReference<>(screen);
    }

    private static void recordOpponentStyle(String beforeFen, int[] move, boolean whiteMoved, View screen) {
        Boolean playerWhite = Arrows.playerIsWhite(screen);
        if (playerWhite == null || playerWhite == whiteMoved) return;
        char[] board = boardFromFen(beforeFen);
        if (board == null) return;
        char piece = board[move[0]];
        boolean capture = board[move[1]] != '\0';
        String[] fields = beforeFen.split(" +");
        if (!capture && Character.toLowerCase(piece) == 'p' && move[0] % 8 != move[1] % 8
            && fields.length > 3 && BoardUtil.squareName(move[1]).equals(fields[3])) {
            capture = true;
        }
        opponentMovesObserved++;
        if (capture) opponentCapturesObserved++;
        int type = pieceIndex(piece);
        if (type >= 0) opponentPieceCounts[type]++;
    }

    private static int pieceIndex(char piece) {
        switch (Character.toLowerCase(piece)) {
            case 'p': return 0;
            case 'n': return 1;
            case 'b': return 2;
            case 'r': return 3;
            case 'q': return 4;
            case 'k': return 5;
            default: return -1;
        }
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

    private static boolean isBotSetup(String activityName) {
        return BOT_SETUP_SCREEN.equals(activityName);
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
        int rankLow = rankStart(), rankHigh = rankEnd();
        int chosenRank = rankLow == rankHigh ? rankLow : ThreadLocalRandom.current().nextInt(rankLow, rankHigh + 1);
        int searchLines = Math.max(lines(), rankHigh);
        debug("Stockfish started; searching at depth " + depth() + " with " + searchLines + " line(s).");
        searching = true;
        Engine.Result result;
        try {
            result = ENGINE.analyze(fen, depth(), searchLines,
                partial -> publish(
                    fen, screenName, partial, screen, withBar, disclose, moveToRate, playerToMove, bookMove,
                    chosenRank, false
                ));
        } finally {
            searching = false;
        }
        if (!result.valid()) {
            debug("Stockfish returned no valid move. Check Morphe logs for engine errors.");
        }
        publish(fen, screenName, result, screen, withBar, disclose, moveToRate, playerToMove, bookMove,
            chosenRank, true);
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
        int selectedRank,
        boolean finalResult
    ) {
        if (!fen.equals(wanted)) return;
        if (!result.valid()) {
            debug("No valid Stockfish result was available to display.");
            return;
        }
        int preferredRank = playerToMove ? selectedRank : opponentPreferredRank(result, fen, selectedRank);
        int displayedRank = finalResult
            ? safeRank(result, preferredRank, isWhiteToMove(fen))
            : 1;
        int[][] moves = arrows() ? predictionMoves(result, playerToMove, displayedRank) : new int[0][];
        float score = withBar && bar() ? result.score : Float.NaN;
        if (finalResult && fen.equals(wanted)) {
            if (moveToRate != null) {
                String category = rateMove(moveToRate, result, fen, bookMove);
                if (category != null) {
                    float loss = moveToRate.whiteMoved
                        ? moveToRate.beforeScore - result.score : result.score - moveToRate.beforeScore;
                    lastRatedMove = new RatedMove(moveToRate.from, moveToRate.to, category, moveToRate.playedMove,
                        moveToRate.bestMove, Math.max(0f, loss), moveToRate.beforeFen, moveToRate.bestLine);
                    gameRatedCategories.add(category);
                    persistGameRecap();
                }
            }
            View view = screen.get();
            if (view != null) {
                lastEvaluatedPosition = new EvaluatedPosition(fen, screenName, view, result, displayedRank, bookMove);
            }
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
                ratedMove == null ? null : ratedMove.category,
                result.moves.isEmpty() ? 1 : Math.min(displayedRank, result.moves.size()),
                playerToMove ? estimateThinkTimeBadge(result, displayedRank, bookMove) : "OPPONENT PREDICTION"
            )) {
                debug("Displayed " + moves.length + " principal-variation arrow(s) at depth " + result.depth + ".");
            } else {
                debug("Stockfish found " + moves.length + " move(s), but no board overlay was attached. Check that Arrows in games was selected.");
            }
        });
    }

    /** The best move and its predicted reply from Stockfish's principal variation. */
    private static int[][] predictionMoves(Engine.Result result, boolean playerToMove, int selectedRank) {
        if (result.moves.isEmpty()) return new int[0][];
        int index = Math.min(Math.max(0, selectedRank - 1), result.moves.size() - 1);
        List<String> pv = index < result.variations.size() ? result.variations.get(index) : Collections.emptyList();
        if (pv.isEmpty() && index == 0) pv = result.pv;
        if (pv.isEmpty()) pv = Collections.singletonList(result.moves.get(index));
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

    private static int safeRank(Engine.Result result, int preferredRank, boolean whiteToMove) {
        if (result.moves.isEmpty() || result.lineScores.length == 0 || result.exactLines.length == 0
            || result.lineDepths.length == 0 || !result.exactLines[0]) return 1;
        int count = Math.min(
            result.moves.size(),
            Math.min(result.lineScores.length,
                Math.min(result.exactLines.length, Math.min(result.lineDepths.length, result.variations.size())))
        );
        int low = Math.max(1, rankStart());
        int high = Math.min(rankEnd(), count);
        if (isSafeRank(result, preferredRank, whiteToMove, count)) return preferredRank;

        List<Integer> safe = new ArrayList<>();
        for (int rank = low; rank <= high; rank++) {
            if (isSafeRank(result, rank, whiteToMove, count)) safe.add(rank);
        }
        if (safe.isEmpty()) return 1;
        return safe.get(ThreadLocalRandom.current().nextInt(safe.size()));
    }

    private static boolean isSafeRank(Engine.Result result, int rank, boolean whiteToMove, int count) {
        if (rank < 1 || rank > count || !result.exactLines[rank - 1]
            || result.lineDepths[rank - 1] < result.depth - 2
            || result.variations.get(rank - 1).isEmpty()) return false;
        float candidateScore = result.lineScores[rank - 1];
        if (Float.isNaN(candidateScore) || Float.isInfinite(candidateScore)
            || Float.isNaN(result.score) || Float.isInfinite(result.score)) return false;
        float loss = (result.score - candidateScore) * (whiteToMove ? 1f : -1f);
        return loss <= MAX_ALTERNATIVE_LOSS;
    }

    private static int opponentPreferredRank(Engine.Result result, String fen, int fallbackRank) {
            if (opponentMovesObserved < 3 || result.moves.isEmpty()) return fallbackRank;
            float captureRate = opponentCapturesObserved / (float) opponentMovesObserved;
            boolean prefersCaptures = captureRate >= 0.6f;
            boolean avoidsCaptures = captureRate <= 0.2f;
            char[] board = boardFromFen(fen);
            if (board == null) return fallbackRank;
            int bestRank = -1, bestScore = 0;
            int candidates = Math.min(10, result.moves.size());
            for (int i = 0; i < candidates; i++) {
                String move = result.moves.get(i);
                if (move.length() < 4) continue;
                int from = squareFromUci(move, 0), to = squareFromUci(move, 2);
                if (from < 0 || to < 0) continue;
                char piece = board[from];
                boolean capture = board[to] != '\0';
                String[] fields = fen.split(" +");
                if (!capture && Character.toLowerCase(piece) == 'p' && from % 8 != to % 8
                    && fields.length > 3 && BoardUtil.squareName(to).equals(fields[3])) {
                    capture = true;
                }
                int score = 0;
                if (prefersCaptures && capture || avoidsCaptures && !capture) score += 3;
                int type = pieceIndex(piece);
                if (type >= 0 && opponentPieceCounts[type] >= 2) score += 2;
                score -= i;
                if (score > bestScore) {
                    bestScore = score;
                    bestRank = i + 1;
                }
            }
            return bestRank < 0 ? fallbackRank : bestRank;
        }

        private static int squareFromUci(String move, int offset) {
            char file = move.charAt(offset), rank = move.charAt(offset + 1);
            if (file < 'a' || file > 'h' || rank < '1' || rank > '8') return -1;
            return (rank - '1') * 8 + file - 'a';
        }

    public static String opponentStyleSummary() {
        if (opponentMovesObserved < 3) {
            return "Learning from this game's moves (" + opponentMovesObserved + "/3 observed).";
        }
        int captures = Math.round(opponentCapturesObserved * 100f / opponentMovesObserved);
        return "Using this game's " + opponentMovesObserved + " observed moves; "
            + captures + "% were captures. History stays in memory for this game only.";
    }

    private static void persistGameRecap() {
        if (gameRatedCategories.isEmpty()) return;
        SharedPreferences preferences = Features.preferences();
        if (preferences != null) preferences.edit().putString(LAST_RECAP, recapText()).apply();
    }

    private static String recapText() {
        int blunders = 0, mistakes = 0, inaccuracies = 0, brilliant = 0, best = 0, good = 0;
        for (String category : gameRatedCategories) {
            switch (category) {
                case "BLUNDER": blunders++; break;
                case "MISTAKE": mistakes++; break;
                case "INACCURACY": inaccuracies++; break;
                case "BRILLIANT":
                case "GREAT_FIND": brilliant++; break;
                case "BEST":
                case "EXCELLENT": best++; break;
                case "GOOD": good++; break;
                default: break;
            }
        }
        return gameRatedCategories.size() + " of your moves rated · " + brilliant + " brilliant/great · "
            + best + " best/excellent · " + good + " good · " + inaccuracies + " inaccuracies · "
            + mistakes + " mistakes · " + blunders + " blunders";
    }

    public static String gameRecap() {
        if (!gameRatedCategories.isEmpty()) return "Game so far: " + recapText();
        SharedPreferences preferences = Features.preferences();
        String previous = preferences == null ? null : preferences.getString(LAST_RECAP, null);
        return previous == null ? "Move ratings will appear here as the game progresses." : "Last game: " + previous;
    }

    private static String estimateThinkTime(Engine.Result result, int rank, boolean bookMove) {
        if (bookMove) return "About 1-2 seconds · familiar opening";
        if (result.moves.size() <= 1) return "About 1-3 seconds · likely forced";
        float[] scores = result.lineScores;
        float gap = scores.length > 1 ? Math.abs(scores[0] - scores[1]) : 0f;
        if (rank == 1 && gap >= 2f) return "About 2-5 seconds · clear standout";
        if (rank >= 10 || result.moves.size() >= 20) return "About 15-30 seconds · hard to spot";
        if (rank >= 4 || gap < 0.25f) return "About 8-18 seconds · several close choices";
        if (gap >= 0.9f) return "About 3-7 seconds · strong candidate";
        return "About 5-12 seconds · rough estimate";
    }

    private static String estimateThinkTimeBadge(Engine.Result result, int rank, boolean bookMove) {
        if (bookMove) return "~1-2s";
        if (result.moves.size() <= 1) return "~1-3s";
        float[] scores = result.lineScores;
        float gap = scores.length > 1 ? Math.abs(scores[0] - scores[1]) : 0f;
        if (rank == 1 && gap >= 2f) return "~2-5s";
        if (rank >= 10 || result.moves.size() >= 20) return "~15-30s";
        if (rank >= 4 || gap < 0.25f) return "~8-18s";
        if (gap >= 0.9f) return "~3-7s";
        return "~5-12s";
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
        if (bookMove) return "BOOK";
        boolean best = isBestMove(move);
        if (best && isBrilliantSacrifice(move, afterResult, fen)) return "BRILLIANT";
        if (best) return "BEST";

        String judgment = LichessMath.judgment(
            move.beforeScore, move.beforeMate, afterScore, afterResult.mate, move.whiteMoved
        );
        if (judgment != null) {
            return LichessMath.lostMate(move.beforeScore, move.beforeMate, afterScore, afterResult.mate, move.whiteMoved)
                ? "MISS" : judgment.toUpperCase(Locale.ROOT);
        }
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
        int replyFrom = squareFromUci(reply, 0);
        char[] before = boardFromFen(move.beforeFen), after = boardFromFen(fen);
        if (replyFrom < 0 || before == null || after == null) return false;
        char piece = before[move.from];
        if (!isPieceOfColor(piece, move.whiteMoved) || after[move.to] != piece
            || !isPieceOfColor(after[replyFrom], !move.whiteMoved)) return false;
        char type = Character.toLowerCase(piece);
        if (type != 'n' && type != 'b' && type != 'r' && type != 'q') return false;

        // A recapture alone is not a brilliant sacrifice; the engine must still hold the evaluation.
        float improvement = (afterResult.score - move.beforeScore) * (move.whiteMoved ? 1f : -1f);
        return improvement >= -0.2f;
    }

    private static boolean isBestMove(MoveToRate move) {
        return move.bestMove != null && move.bestMove.equals(move.playedMove);
    }

    private static void resetMoveTracking() {
        persistGameRecap();
        lastEvaluatedPosition = null;
        lastRatedMove = null;
        gameMoveHistory.clear();
        gameRatedCategories.clear();
        opponentMovesObserved = 0;
        opponentCapturesObserved = 0;
        Arrays.fill(opponentPieceCounts, 0);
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
        if (preferences != null) preferences.edit().putInt(DEPTH, Math.max(0, Math.min(DEPTHS.length - 1, index))).apply();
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
        if (preferences != null) preferences.edit().putInt(LINES, Math.max(1, Math.min(3, lines))).apply();
        wanted = null;
    }

    public static int rankStart() {
        SharedPreferences preferences = Features.preferences();
        int rank = preferences == null ? 1 : preferences.getInt(RANK_START, 1);
        return Math.max(1, Math.min(MAX_MOVE_RANK, rank));
    }

    public static int rankEnd() {
        SharedPreferences preferences = Features.preferences();
        int rank = preferences == null ? 1 : preferences.getInt(RANK_END, 1);
        return Math.max(rankStart(), Math.min(MAX_MOVE_RANK, rank));
    }

    public static void setRankRange(int start, int end) {
        int low = Math.max(1, Math.min(MAX_MOVE_RANK, start));
        int high = Math.max(low, Math.min(MAX_MOVE_RANK, end));
        SharedPreferences preferences = Features.preferences();
        if (preferences != null) {
            preferences.edit().putInt(RANK_START, low).putInt(RANK_END, high).apply();
        }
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

    /** Re-runs the current board position after in-game controls are applied. */
    public static void refresh() {
        Object position = lastPosition.get();
        if (position != null) onPosition(position);
    }

    public static String thinkTimeEstimate() {
        EvaluatedPosition evaluated = lastEvaluatedPosition;
        return evaluated == null ? "Waiting for a completed position analysis."
            : evaluated.thinkTime + " (very approximate; based on move rank and engine alternatives)";
    }

    public static String lastMoveExplanation() {
        RatedMove move = lastRatedMove;
        if (move == null) return "After your next move, Stockfish will compare it with the engine's top choice.";
        String reason;
        switch (move.category) {
            case "BEST": reason = "It matched Stockfish's top move."; break;
            case "BRILLIANT": reason = "The engine found a strong sacrifice in your move."; break;
            case "GREAT_FIND": reason = "It was the standout move among the engine's candidates."; break;
            case "BOOK": reason = "It follows the offline opening book."; break;
            case "BLUNDER":
            case "MISTAKE":
            case "INACCURACY":
            case "MISS":
                reason = "The position worsened by about " + String.format(Locale.ROOT, "%.1f", move.evaluationLoss)
                    + " pawns.";
                break;
            default: reason = "It kept the position close to the engine's best line.";
        }
        String best = move.bestMove == null || move.bestMove.equals(move.playedMove)
            ? "" : " Stockfish preferred " + move.bestMove + ".";
        return move.category.replace('_', ' ') + " · " + reason + best
            + " These live ratings are approximate.";
    }

    public static boolean hasSaveableMistake() {
        RatedMove move = lastRatedMove;
        return move != null && !move.savedAsPuzzle && !move.bestLine.isEmpty()
            && ("INACCURACY".equals(move.category) || "MISTAKE".equals(move.category)
                || "BLUNDER".equals(move.category) || "MISS".equals(move.category));
    }

    public static boolean saveLastMistakeAsPuzzle() {
        RatedMove move = lastRatedMove;
        if (!hasSaveableMistake() || move == null) return false;
        boolean saved = LichessPuzzles.saveMistakePuzzle(move.beforeFen, move.bestLine);
        if (saved) move.savedAsPuzzle = true;
        return saved;
    }
}

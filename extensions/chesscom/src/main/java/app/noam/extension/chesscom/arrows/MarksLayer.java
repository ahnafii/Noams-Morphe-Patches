package app.noam.extension.chesscom.arrows;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import app.noam.extension.chesscom.Features;
import app.noam.extension.chesscom.board.Board;
import app.noam.extension.chesscom.board.BoardViews;
import app.noam.extension.chesscom.Utils;
import app.noam.extension.chesscom.gamereview.GameReview;

/**
 * A board's marked squares (under the pieces) or arrows (over the resting pieces), in the
 * website's arrow geometry. Knight moves bend after their two-square leg.
 */
final class MarksLayer extends View {
    private static final float HALF_WIDTH = 8 * 0.0275f / 2;
    private static final float HEAD_LENGTH = 8 * 0.045f;
    private static final float HEAD_HALF_WIDTH = 8 * 0.065f / 2;
    private static final float TAIL_PADDING = 8 * 0.045f;
    private static final int PLAYER_ARROW_COLOR = 0xCC81B64C;
    private static final int OPPONENT_ARROW_COLOR = 0xB556B4D9;

    private static final class ManualArrow {
        final int from;
        final int to;
        float progress;
        int generation;
        ValueAnimator animator;
        boolean removing;

        ManualArrow(int from, int to) {
            this.from = from;
            this.to = to;
        }
    }

    private final ViewGroup pieceView;
    private final View board;
    private final Arrows.Marks marks;
    private final boolean arrows;
    private final List<ManualArrow> manualArrows = new ArrayList<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bar = new Paint();
    private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Map<String, Drawable> classificationIcons = new HashMap<>();
    private int[][] previousEngineMoves = new int[0][];
    private int[][] displayedEngineMoves = new int[0][];
    private float engineTransition = 1f;
    private ValueAnimator engineAnimator;
    private String moveBadgeKey;
    private float moveBadgeScale = 1f;
    private ValueAnimator moveBadgeAnimator;
    private float previewX = Float.NaN;
    private float previewY;

    MarksLayer(ViewGroup pieceView, View board, Arrows.Marks marks, boolean arrows) {
        super(pieceView.getContext());
        this.pieceView = pieceView;
        this.board = board;
        this.marks = marks;
        this.arrows = arrows;
        setWillNotDraw(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        paint.setStyle(Paint.Style.FILL);
        glow.setStyle(Paint.Style.STROKE);
        glow.setStrokeJoin(Paint.Join.ROUND);
        glow.setStrokeCap(Paint.Cap.ROUND);
        frame.setStyle(Paint.Style.STROKE);
        frame.setColor(Arrows.ARROW_COLOR);
        pill.setColor(0xCC1E1D1B);
        badge.setStyle(Paint.Style.FILL);
        label.setColor(0xFFFFFFFF);
        label.setTypeface(Typeface.DEFAULT_BOLD);
    }

    boolean isArrowLayer() {
        return arrows;
    }

    View board() {
        return board;
    }

    void syncManualArrows(List<int[]> current) {
        if (!arrows) return;
        for (int[] arrow : current) {
            ManualArrow mark = findManualArrow(arrow[0], arrow[1]);
            if (mark == null) {
                mark = new ManualArrow(arrow[0], arrow[1]);
                manualArrows.add(mark);
                animate(mark, 1f);
            } else if (mark.removing) {
                mark.removing = false;
                animate(mark, 1f);
            }
        }
        for (ManualArrow mark : new ArrayList<>(manualArrows)) {
            if (!contains(current, mark.from, mark.to) && !mark.removing) {
                mark.removing = true;
                animate(mark, 0f);
            }
        }
    }

    void syncEngineMoves(int[][] current) {
        if (!arrows || sameMoves(displayedEngineMoves, current)) return;
        if (engineAnimator != null) engineAnimator.cancel();
        previousEngineMoves = copyMoves(displayedEngineMoves);
        displayedEngineMoves = copyMoves(current);
        if (Features.reducedMotion()) {
            engineTransition = 1f;
            invalidate();
            return;
        }
        engineTransition = 0f;
        engineAnimator = ValueAnimator.ofFloat(0f, 1f);
        engineAnimator.setDuration(260);
        engineAnimator.setInterpolator(new DecelerateInterpolator(1.6f));
        engineAnimator.addUpdateListener(value -> {
            engineTransition = (float) value.getAnimatedValue();
            invalidate();
        });
        engineAnimator.start();
    }

    private static boolean sameMoves(int[][] first, int[][] second) {
        if (first.length != second.length) return false;
        for (int i = 0; i < first.length; i++) {
            if (first[i][0] != second[i][0] || first[i][1] != second[i][1]) return false;
        }
        return true;
    }

    private static int[][] copyMoves(int[][] moves) {
        int[][] copy = new int[moves.length][];
        for (int i = 0; i < moves.length; i++) copy[i] = moves[i].clone();
        return copy;
    }

    private ManualArrow findManualArrow(int from, int to) {
        for (ManualArrow arrow : manualArrows) {
            if (arrow.from == from && arrow.to == to) return arrow;
        }
        return null;
    }

    private static boolean contains(List<int[]> arrows, int from, int to) {
        for (int[] arrow : arrows) {
            if (arrow[0] == from && arrow[1] == to) return true;
        }
        return false;
    }

    private void animate(ManualArrow mark, float target) {
        int generation = ++mark.generation;
        if (mark.animator != null) mark.animator.cancel();
        if (Features.reducedMotion()) {
            mark.progress = target;
            mark.animator = null;
            if (target == 0f) manualArrows.remove(mark);
            invalidate();
            return;
        }
        ValueAnimator animator = ValueAnimator.ofFloat(mark.progress, target);
        animator.setDuration(target > mark.progress ? 220 : 160);
        animator.setInterpolator(target > mark.progress
            ? new OvershootInterpolator(1.15f) : new AccelerateInterpolator(1.4f));
        animator.addUpdateListener(value -> {
            mark.progress = (float) value.getAnimatedValue();
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (generation != mark.generation) return;
                mark.animator = null;
                mark.progress = target;
                if (target == 0f) manualArrows.remove(mark);
                invalidate();
            }
        });
        mark.animator = animator;
        animator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (engineAnimator != null) engineAnimator.cancel();
        if (moveBadgeAnimator != null) moveBadgeAnimator.cancel();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float size = BoardViews.squareSize(board, pieceView);
        if (size <= 0) return;
        boolean flip = BoardViews.flip(board);
        if (!arrows) {
            paint.setColor(Arrows.SQUARE_COLOR);
            for (int square : marks.squares) {
                float left = Board.left(square, flip, size), top = Board.top(square, flip, size);
                canvas.drawRect(left, top, left + size, top + size, paint);
            }
            return;
        }
        int[][] engine = marks.engineMoves;
        drawEngineMoves(canvas, engine, size, flip, marks.playerToMove);
        if (!Float.isNaN(marks.engineScore)) drawEval(canvas, size, flip);
        if (!marks.playerToMove && marks.ratedMove != null && marks.moveCategory != null) {
            paint.setColor(PLAYER_ARROW_COLOR);
            drawArrow(canvas, marks.ratedMove[0], marks.ratedMove[1], size, flip);
            drawMoveBadge(canvas, size, flip, marks.ratedMove[1], marks.moveCategory);
        } else syncMoveBadge(null, Board.NONE);
        for (ManualArrow arrow : manualArrows) {
            drawArrow(canvas, arrow.from, arrow.to, size, flip, arrow.progress, true);
        }
        if (marks.engineDisclosure) drawEngineDisclosure(canvas, size, marks.engineRank, marks.engineThinkTime);
        else if (marks.engineRank > 1) drawRankBadge(canvas, size, marks.engineRank);
        if (marks.drawing && marks.start != Board.NONE) drawDrawingPreview(canvas, size, flip);
        else previewX = Float.NaN;
        if (marks.drawing) {
            // Drawing mode: an orange frame round the board says pieces won't move.
            float width = size * 0.06f;
            frame.setStrokeWidth(width);
            canvas.drawRect(width / 2, width / 2, size * 8 - width / 2, size * 8 - width / 2, frame);
        }
    }

    private void drawEngineMoves(Canvas canvas, int[][] current, float size, boolean flip, boolean playerToMove) {
        if (engineTransition >= 1f || previousEngineMoves.length == 0) {
            for (int i = current.length - 1; i >= 0; i--) {
                paint.setColor(engineColor(i, playerToMove));
                drawArrow(canvas, current[i][0], current[i][1], size, flip);
            }
            return;
        }
        float progress = engineTransition;
        int shared = Math.min(previousEngineMoves.length, current.length);
        for (int i = 0; i < shared; i++) {
            int[] before = previousEngineMoves[i], after = current[i];
            if (before[0] == after[0] && before[1] == after[1]) {
                paint.setColor(engineColor(i, playerToMove));
                drawArrow(canvas, after[0], after[1], size, flip);
            } else {
                drawInterpolatedArrow(canvas, before, after, size, flip, progress, engineColor(i, playerToMove));
            }
        }
        for (int i = shared; i < current.length; i++) {
            paint.setColor(withAlpha(engineColor(i, playerToMove), progress));
            drawArrow(canvas, current[i][0], current[i][1], size, flip);
        }
        for (int i = previousEngineMoves.length - 1; i >= current.length; i--) {
            paint.setColor(withAlpha(engineColor(i, playerToMove), 1f - progress));
            drawArrow(canvas, previousEngineMoves[i][0], previousEngineMoves[i][1], size, flip);
        }
    }

    private static int engineColor(int index, boolean playerToMove) {
        return (index == 0) == playerToMove ? PLAYER_ARROW_COLOR : OPPONENT_ARROW_COLOR;
    }

    private void drawInterpolatedArrow(Canvas canvas, int[] before, int[] after, float size,
                                       boolean flip, float progress, int color) {
        float fromX = interpolate(squareCenterX(before[0], flip, size), squareCenterX(after[0], flip, size), progress);
        float fromY = interpolate(squareCenterY(before[0], flip, size), squareCenterY(after[0], flip, size), progress);
        float toX = interpolate(squareCenterX(before[1], flip, size), squareCenterX(after[1], flip, size), progress);
        float toY = interpolate(squareCenterY(before[1], flip, size), squareCenterY(after[1], flip, size), progress);
        float dx = toX - fromX, dy = toY - fromY;
        float length = (float) Math.hypot(dx, dy);
        if (length <= 0f) return;
        float ux = dx / length, uy = dy / length;
        float px = -uy, py = ux;
        float shaft = size * HALF_WIDTH, head = Math.min(size * HEAD_LENGTH, length * 0.42f);
        float wing = size * HEAD_HALF_WIDTH, baseX = toX - ux * head, baseY = toY - uy * head;
        float tailX = fromX + ux * size * TAIL_PADDING, tailY = fromY + uy * size * TAIL_PADDING;
        path.reset();
        path.moveTo(tailX + px * shaft, tailY + py * shaft);
        path.lineTo(baseX + px * shaft, baseY + py * shaft);
        path.lineTo(baseX + px * wing, baseY + py * wing);
        path.lineTo(toX, toY);
        path.lineTo(baseX - px * wing, baseY - py * wing);
        path.lineTo(baseX - px * shaft, baseY - py * shaft);
        path.lineTo(tailX - px * shaft, tailY - py * shaft);
        path.close();
        glow.setColor(withAlpha(color, 0.34f));
        glow.setStrokeWidth(size * 0.07f);
        canvas.drawPath(path, glow);
        paint.setColor(color);
        canvas.drawPath(path, paint);
    }

    private float squareCenterX(int square, boolean flip, float size) {
        return Board.left(square, flip, size) + size / 2f;
    }

    private float squareCenterY(int square, boolean flip, float size) {
        return Board.top(square, flip, size) + size / 2f;
    }

    private static float interpolate(float start, float end, float progress) {
        return start + (end - start) * progress;
    }

    private void drawEngineDisclosure(Canvas canvas, float size, int rank, String thinkTime) {
        String text = thinkTime == null ? "HUMAN TIME · ANALYZING"
            : "OPPONENT PREDICTION".equals(thinkTime) ? "OPPONENT PREDICTION · #" + rank
            : "HUMAN " + thinkTime + " · #" + rank;
        drawPill(canvas, size, text);
    }

    private void drawRankBadge(Canvas canvas, float size, int rank) {
        drawPill(canvas, size, "MOVE #" + rank);
    }

    private void drawPill(Canvas canvas, float size, String text) {
        label.setTextSize(size * 0.17f);
        float pad = size * 0.1f, top = size * 0.08f, right = size * 7.92f;
        float width = label.measureText(text) + 2 * pad;
        rect.set(right - width, top, right, top + label.getTextSize() + 1.4f * pad);
        canvas.drawRoundRect(rect, rect.height() / 2, rect.height() / 2, pill);
        canvas.drawText(text, rect.left + pad, top + 0.7f * pad - label.ascent(), label);
    }

    private void drawMoveBadge(Canvas canvas, float size, boolean flip, int square, String category) {
        syncMoveBadge(category, square);
        float radius = size * 0.22f;
        float centerX = Board.left(square, flip, size) + size * 0.79f;
        float centerY = Board.top(square, flip, size) + size * 0.21f;
        centerX = Math.max(radius, Math.min(size * 8 - radius, centerX));
        centerY = Math.max(radius, Math.min(size * 8 - radius, centerY));
        int save = canvas.save();
        canvas.scale(moveBadgeScale, moveBadgeScale, centerX, centerY);
        Drawable icon = classificationIcon(category);
        if (icon != null) {
            float dimension = size * 0.34f;
            float left = Math.max(0f, Math.min(size * 8 - dimension, centerX - dimension / 2));
            float top = Math.max(0f, Math.min(size * 8 - dimension, centerY - dimension / 2));
            icon.setBounds(Math.round(left), Math.round(top), Math.round(left + dimension), Math.round(top + dimension));
            icon.draw(canvas);
            canvas.restoreToCount(save);
            return;
        }
        String symbol;
        int color;
        switch (category) {
            case "BOOK": symbol = "B"; color = 0xFF8A8886; break;
            case "BRILLIANT": symbol = "!!"; color = 0xFF1BA5B8; break;
            case "GREAT":
            case "GREAT_FIND": symbol = "★"; color = 0xFF5C7FFF; break;
            case "BEST": symbol = "★"; color = 0xFF81B64C; break;
            case "EXCELLENT": symbol = "!"; color = 0xFF81B64C; break;
            case "GOOD": symbol = "✓"; color = 0xFF81B64C; break;
            case "INACCURACY": symbol = "?!"; color = 0xFFF0C15C; break;
            case "MISTAKE": symbol = "?"; color = 0xFFE69F00; break;
            case "BLUNDER": symbol = "??"; color = 0xFFDF5353; break;
            case "MISS": symbol = "X"; color = 0xFFDF5353; break;
            default: return;
        }
        badge.setColor(0xE61E1D1B);
        canvas.drawCircle(centerX, centerY, radius + size * 0.035f, badge);
        badge.setColor(color);
        canvas.drawCircle(centerX, centerY, radius, badge);
        label.setTextSize(size * 0.19f);
        label.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(symbol, centerX, centerY - (label.ascent() + label.descent()) / 2, label);
        label.setTextAlign(Paint.Align.LEFT);
        canvas.restoreToCount(save);
    }

    private void syncMoveBadge(String category, int square) {
        String next = category + ":" + square;
        if (next.equals(moveBadgeKey)) return;
        moveBadgeKey = next;
        if (moveBadgeAnimator != null) moveBadgeAnimator.cancel();
        if (Features.reducedMotion()) {
            moveBadgeScale = 1f;
            return;
        }
        moveBadgeAnimator = ValueAnimator.ofFloat(0.72f, 1.08f, 1f);
        moveBadgeAnimator.setDuration(360);
        moveBadgeAnimator.setInterpolator(new OvershootInterpolator(1.15f));
        moveBadgeAnimator.addUpdateListener(value -> {
            moveBadgeScale = (float) value.getAnimatedValue();
            invalidate();
        });
        moveBadgeAnimator.start();
    }

    private Drawable classificationIcon(String category) {
        String classification = "GREAT_FIND".equals(category) ? "GREAT" : category;
        if (classificationIcons.containsKey(classification)) return classificationIcons.get(classification);
        Drawable icon = null;
        int resource = GameReview.classificationIcon(classification);
        if (resource != 0) {
            try {
                icon = getResources().getDrawable(resource, getContext().getTheme());
            } catch (android.content.res.Resources.NotFoundException exception) {
                Utils.logError("Chess.com classification drawable could not be loaded", exception);
            }
        }
        classificationIcons.put(classification, icon);
        return icon;
    }

    private void drawDrawingPreview(Canvas canvas, float size, boolean flip) {
        float targetX = marks.pointerX, targetY = marks.pointerY;
        if (Float.isNaN(previewX)) {
            previewX = targetX;
            previewY = targetY;
        } else {
            previewX += (targetX - previewX) * 0.4f;
            previewY += (targetY - previewY) * 0.4f;
            if (Math.hypot(targetX - previewX, targetY - previewY) > 0.5f) {
                postInvalidateOnAnimation();
            }
        }
        float fromX = Board.left(marks.start, flip, size) + size / 2;
        float fromY = Board.top(marks.start, flip, size) + size / 2;
        if (Math.hypot(previewX - fromX, previewY - fromY) > size * (TAIL_PADDING + HEAD_LENGTH)) {
            drawArrowTo(canvas, marks.start, previewX, previewY, size, flip, 1f, true);
        }
    }

    /** A bar on the board's left edge, White's share growing from White's side, and the score. */
    private void drawEval(Canvas canvas, float size, boolean flip) {
        float height = size * 8, width = size * 0.16f;
        float white = height * whiteShare();
        bar.setColor(0xD92B2926);
        canvas.drawRect(0, 0, width, height, bar);
        bar.setColor(0xE6F2F2F2);
        if (flip) canvas.drawRect(0, 0, width, white, bar);
        else canvas.drawRect(0, height - white, width, height, bar);

        String text = scoreText();
        label.setTextSize(size * 0.26f);
        float pad = size * 0.08f, left = width + size * 0.06f, top = size * 0.06f;
        rect.set(left, top, left + label.measureText(text) + 2 * pad, top + label.getTextSize() + 1.4f * pad);
        canvas.drawRoundRect(rect, rect.height() / 2, rect.height() / 2, pill);
        canvas.drawText(text, left + pad, top + 0.7f * pad - label.ascent(), label);
    }

    /** White's winning chances, 0 to 1, on Lichess's curve. */
    private float whiteShare() {
        float score = marks.engineScore;
        if (marks.engineMate != 0) return marks.engineMate > 0 ? 1f : 0f;
        if (Math.abs(score) >= 90) return score > 0 ? 1f : 0f;
        double chances = 2 / (1 + Math.exp(-0.368208 * score)) - 1;
        return (float) (chances + 1) / 2;
    }

    private String scoreText() {
        int mate = marks.engineMate;
        if (mate != 0) return mate > 0 ? "M" + mate : "-M" + -mate;
        float score = marks.engineScore;
        if (marks.engineOver) return Math.abs(score) >= 90 ? "#" : "0.0";
        if (Math.abs(score) < 0.05f) return "0.0";
        return String.format(Locale.ROOT, "%+.1f", score);
    }

    private void drawArrow(Canvas canvas, int from, int to, float size, boolean flip) {
        drawArrow(canvas, from, to, size, flip, 1f, false);
    }

    private void drawArrow(Canvas canvas, int from, int to, float size, boolean flip, float progress, boolean manual) {
        float toX = Board.left(to, flip, size) + size / 2;
        float toY = Board.top(to, flip, size) + size / 2;
        drawArrow(canvas, from, to, toX, toY, size, flip, progress, manual);
    }

    private void drawArrowTo(
        Canvas canvas, int from, float toX, float toY, float size, boolean flip, float progress, boolean manual
    ) {
        drawArrow(canvas, from, Board.NONE, toX, toY, size, flip, progress, manual);
    }

    private void drawArrow(
        Canvas canvas, int from, int to, float toX, float toY, float size, boolean flip, float progress, boolean manual
    ) {
        float fromX = Board.left(from, flip, size) + size / 2, fromY = Board.top(from, flip, size) + size / 2;
        float dx = toX - fromX, dy = toY - fromY;
        int files = to == Board.NONE ? 0 : Math.abs(to % 8 - from % 8);
        int ranks = to == Board.NONE ? 0 : Math.abs(to / 8 - from / 8);
        float n = HALF_WIDTH * size, r = HEAD_LENGTH * size, a = HEAD_HALF_WIDTH * size, tail = TAIL_PADDING * size;

        float[] points;
        // Local frame: y runs along the arrow (the long leg for a knight), x across it.
        float alongX, alongY, acrossX, acrossY;
        if (files * ranks == 2) {
            boolean verticalFirst = Math.abs(dy) > Math.abs(dx);
            alongX = verticalFirst ? 0 : Math.signum(dx);
            alongY = verticalFirst ? Math.signum(dy) : 0;
            acrossX = verticalFirst ? Math.signum(dx) : 0;
            acrossY = verticalFirst ? 0 : Math.signum(dy);
            float leg = 2 * size, tip = size, neck = tip - r;
            points = new float[]{
                -n, tail, -n, leg + n, neck, leg + n, neck, leg + a, tip, leg,
                neck, leg - a, neck, leg - n, n, leg - n, n, tail,
            };
        } else {
            float length = (float) Math.hypot(dx, dy);
            if (length <= 0) return;
            alongX = dx / length;
            alongY = dy / length;
            acrossX = -alongY;
            acrossY = alongX;
            float neck = length - r;
            points = new float[]{-n, tail, -n, neck, -a, neck, 0, length, a, neck, n, neck, n, tail};
        }

        path.reset();
        for (int i = 0; i < points.length; i += 2) {
            float x = fromX + points[i] * acrossX + points[i + 1] * alongX;
            float y = fromY + points[i] * acrossY + points[i + 1] * alongY;
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        path.close();
        int save = canvas.save();
        if (manual) {
            float alpha = Math.max(0f, Math.min(1f, progress));
            float scale = 0.82f + 0.18f * progress;
            canvas.scale(scale, scale, (fromX + toX) / 2, (fromY + toY) / 2);
            glow.setColor(withAlpha(Arrows.ARROW_COLOR, alpha * 0.28f));
            glow.setStrokeWidth(size * 0.085f);
            canvas.drawPath(path, glow);
            paint.setColor(withAlpha(Arrows.ARROW_COLOR, alpha));
        }
        canvas.drawPath(path, paint);
        canvas.restoreToCount(save);
    }

    private static int withAlpha(int color, float multiplier) {
        int alpha = Math.round(((color >>> 24) & 0xff) * multiplier);
        return (color & 0x00ffffff) | (alpha << 24);
    }
}

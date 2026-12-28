package app.noam.extension.chesscom.gamereview;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import app.noam.extension.chesscom.Features;
import app.noam.extension.chesscom.Utils;
import app.noam.extension.chesscom.theme.Amoled;
import app.noam.extension.chesscom.theme.Accent;

/**
 * Game Review asks who reviews the game: chess.com's servers, Stockfish on the phone, or
 * Lichess's servers (the last two mark moves the Lichess way). The app's navigation call is held
 * back while the chooser is open and replayed once a reviewer is picked.
 */
public final class ReviewChooser {
    /** The reviewers on offer: Local Stockfish only when the app was patched with Stockfish analysis (its engine). */
    private static GameReview.Mode[] modes() {
        return Features.stockfishPatched()
            ? new GameReview.Mode[]{GameReview.Mode.CHESSCOM, GameReview.Mode.STOCKFISH, GameReview.Mode.LICHESS}
            : new GameReview.Mode[]{GameReview.Mode.CHESSCOM, GameReview.Mode.LICHESS};
    }

    private static String title(GameReview.Mode mode) {
        switch (mode) {
            case CHESSCOM: return "Review on chess.com";
            case STOCKFISH: return "Local Stockfish";
            default: return "Analyze with Lichess";
        }
    }

    private static String description(GameReview.Mode mode) {
        switch (mode) {
            case CHESSCOM: return "Use Chess.com's built-in review";
            case STOCKFISH: return "Analyze on this device with Stockfish";
            default: return "Review and analyze with Lichess";
        }
    }

    /** Opening a review can take two navigations (a dialog, then the screen); one choice covers both. */
    private static final long CHOICE_MS = 5_000;

    private static boolean replaying;
    private static long chosenAt;

    private ReviewChooser() {}

    /**
     * Called first thing by navigate(activity, directions) and show(router, direction,
     * fragmentManager), with their first three registers. True when the call was held back.
     */
    public static boolean intercept(Object first, Object second, Object third) {
        if (replaying || !GameReview.enabled()) return false;
        if (!isReview(second) && !isReview(third)) return false;
        if (System.currentTimeMillis() - chosenAt < CHOICE_MS) return false;
        Activity activity = Utils.topActivity();
        StackTraceElement caller = new Throwable().getStackTrace()[1];
        Method method = callerMethod(caller, first, second, third);
        if (activity == null || method == null) return false;

        GameReview.Mode[] modes = modes();
        Dialog dialog = new Dialog(activity);
        dialog.setContentView(chooserView(activity, modes, mode -> {
            dialog.dismiss();
            if (mode != GameReview.Mode.LICHESS) {
                review(mode, method, first, second, third);
            } else if (GameReview.lichessMethod() == null) {
                GameReview.askLichessMethod(activity, () -> lichess(activity, method, first, second, third));
            } else {
                lichess(activity, method, first, second, third);
            }
        }));
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        if (window != null) {
            int width = Math.min(activity.getResources().getDisplayMetrics().widthPixels - dp(activity, 48), dp(activity, 420));
            WindowManager.LayoutParams params = window.getAttributes();
            params.width = width;
            params.height = WindowManager.LayoutParams.WRAP_CONTENT;
            window.setAttributes(params);
            window.setDimAmount(0.55f);
        }
        return true;
    }

    private interface Choice {
        void selected(GameReview.Mode mode);
    }

    private static View chooserView(Activity activity, GameReview.Mode[] modes, Choice choice) {
        boolean amoled = Amoled.enabled();
        int background = amoled ? 0xFF000000 : 0xFF262421;
        int card = amoled ? 0xFF161616 : 0xFF312E2B;
        int divider = amoled ? 0xFF262626 : 0xFF3C3A37;
        int accent = Accent.current();

        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(activity, 20), dp(activity, 20), dp(activity, 20), dp(activity, 14));
        panel.setBackground(rounded(background, dp(activity, 16), 0, Color.TRANSPARENT));

        TextView heading = new TextView(activity);
        heading.setText("Game Review");
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(20);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        panel.addView(heading);

        TextView caption = new TextView(activity);
        caption.setText("Choose how to analyze this game");
        caption.setTextColor(0xFFB4B2B0);
        caption.setTextSize(14);
        LinearLayout.LayoutParams captionParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        captionParams.topMargin = dp(activity, 5);
        captionParams.bottomMargin = dp(activity, 14);
        panel.addView(caption, captionParams);

        for (int i = 0; i < modes.length; i++) {
            GameReview.Mode mode = modes[i];
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(activity, 14), dp(activity, 11), dp(activity, 14), dp(activity, 11));
            row.setBackground(rounded(card, dp(activity, 12), dp(activity, 1), divider));
            row.setClickable(true);
            row.setFocusable(true);

            LinearLayout text = new LinearLayout(activity);
            text.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(activity);
            name.setText(title(mode));
            name.setTextColor(Color.WHITE);
            name.setTextSize(16);
            name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            text.addView(name);

            TextView detail = new TextView(activity);
            detail.setText(description(mode));
            detail.setTextColor(0xFFB4B2B0);
            detail.setTextSize(13);
            LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            detailParams.topMargin = dp(activity, 3);
            text.addView(detail, detailParams);

            row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView arrow = new TextView(activity);
            arrow.setText("›");
            arrow.setTextColor(accent);
            arrow.setTextSize(26);
            row.addView(arrow);
            row.setOnClickListener(view -> choice.selected(mode));

            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.bottomMargin = i == modes.length - 1 ? 0 : dp(activity, 8);
            panel.addView(row, rowParams);
        }
        return panel;
    }

    private static GradientDrawable rounded(int color, float radius, int strokeWidth, int strokeColor) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        if (strokeWidth > 0) drawable.setStroke(strokeWidth, strokeColor);
        return drawable;
    }

    private static int dp(Activity activity, float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private static void review(GameReview.Mode mode, Method method, Object first, Object second, Object third) {
        GameReview.setMode(mode);
        chosenAt = System.currentTimeMillis();
        replay(method, first, second, third);
    }

    /** Lichess's servers review it in chess.com's screen, or it opens on Lichess's analysis board. */
    private static void lichess(Activity activity, Method method, Object first, Object second, Object third) {
        if (GameReview.LICHESS_SERVERS.equals(GameReview.lichessMethod())) {
            review(GameReview.Mode.LICHESS, method, first, second, third);
            return;
        }
        String pgn = pgn(isReview(second) ? second : third);
        if (pgn == null) {
            Utils.toast("Couldn't read this game");
            return;
        }
        LichessActivity.open(activity, pgn);
    }

    /** The game's PGN from the review direction, with clock times when chess.com has them. */
    private static String pgn(Object direction) {
        Object config = fieldOfType(direction, "com.chess.entities.ComputerAnalysisConfiguration");
        if (config == null) return null;
        Object withClock = field(config, "pgnWithClock");
        if (withClock instanceof String && !((String) withClock).trim().isEmpty()) return (String) withClock;
        Object plain = field(config, "pgn");
        return plain instanceof String && !((String) plain).trim().isEmpty() ? (String) plain : null;
    }

    private static Object fieldOfType(Object owner, String typeName) {
        if (owner == null) return null;
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (!field.getType().getName().equals(typeName)) continue;
                try {
                    field.setAccessible(true);
                    return field.get(owner);
                } catch (Throwable ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static Object field(Object owner, String name) {
        try {
            Field field = owner.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(owner);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isReview(Object direction) {
        return direction != null && String.valueOf(direction).startsWith("GameReview(");
    }

    /** The hooked method itself: navigate is an instance method, show a static one. */
    private static Method callerMethod(StackTraceElement caller, Object first, Object second, Object third) {
        try {
            Class<?> owner = Class.forName(caller.getClassName(), false, ReviewChooser.class.getClassLoader());
            for (Method method : owner.getDeclaredMethods()) {
                if (!method.getName().equals(caller.getMethodName())) continue;
                boolean isStatic = Modifier.isStatic(method.getModifiers());
                Object[] args = isStatic ? new Object[]{first, second, third} : new Object[]{second, third};
                if (accepts(method.getParameterTypes(), args)) {
                    method.setAccessible(true);
                    return method;
                }
            }
        } catch (Throwable throwable) {
            Utils.logError("Review chooser: navigation not found", throwable);
        }
        return null;
    }

    private static boolean accepts(Class<?>[] types, Object[] args) {
        if (types.length != args.length) return false;
        for (int i = 0; i < types.length; i++) {
            if (types[i].isPrimitive() || (args[i] != null && !types[i].isInstance(args[i]))) return false;
        }
        return true;
    }

    private static void replay(Method method, Object first, Object second, Object third) {
        replaying = true;
        try {
            if (Modifier.isStatic(method.getModifiers())) method.invoke(null, first, second, third);
            else method.invoke(first, second, third);
        } catch (Throwable throwable) {
            Utils.logError("Review chooser: replay failed", throwable);
        } finally {
            replaying = false;
        }
    }
}

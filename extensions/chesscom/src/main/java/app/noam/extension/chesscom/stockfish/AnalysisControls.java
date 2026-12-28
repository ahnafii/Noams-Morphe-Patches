package app.noam.extension.chesscom.stockfish;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import app.noam.extension.chesscom.Features;
import app.noam.extension.chesscom.Utils;
import kotlin.jvm.functions.Function0;

/** Quick Stockfish controls opened from a game's action bar. */
public final class AnalysisControls {
    private static final int BACKGROUND = 0xFF262421;
    private static final int CARD = 0xFF312E2B;
    private static final int MUTED = 0xFFB4B2B0;
    private static final Function0<Object> OPEN = () -> {
        open();
        return null;
    };

    private AnalysisControls() {}

    public static boolean show() {
        return Analysis.enabled();
    }

    public static int icon() {
        return Utils.resourceId("glyph_device_chip", "drawable");
    }

    public static String label() {
        return "Stockfish";
    }

    public static Function0<Object> onClick() {
        return OPEN;
    }

    public static void open() {
        Activity activity = Utils.resumedActivity();
        if (activity == null || activity.isFinishing() || !Analysis.enabled()) return;
        new ControlsDialog(activity).show();
    }

    private static final class ControlsDialog extends Dialog {
        private final Activity activity;
        private final LinearLayout panel;
        private int depth = Analysis.depthIndex();
        private int lines = Analysis.lines();
        private int rankStart = Analysis.rankStart();
        private int rankEnd = Analysis.rankEnd();
        private boolean arrows = Analysis.arrows();
        private boolean evalBar = Analysis.bar();
        ControlsDialog(Activity activity) {
            super(activity);
            this.activity = activity;
            panel = new LinearLayout(activity);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setPadding(dp(20), dp(18), dp(20), dp(18));
            panel.setBackground(shape(BACKGROUND, 0xFF484541, 20));
            build();
            ScrollView scroll = new ScrollView(activity);
            scroll.setFillViewport(true);
            scroll.setClipToPadding(false);
            scroll.addView(panel);
            setContentView(scroll);
            setCancelable(true);
        }

        @Override
        public void show() {
            super.show();
            Window window = getWindow();
            if (window == null) return;
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams attributes = window.getAttributes();
            attributes.dimAmount = 0.68f;
            window.setAttributes(attributes);
            int width = Math.min(activity.getResources().getDisplayMetrics().widthPixels - dp(32), dp(420));
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (Build.VERSION.SDK_INT >= 21) window.setElevation(dp(18));
            if (Features.reducedMotion()) {
                panel.setAlpha(1f);
                panel.setScaleX(1f);
                panel.setScaleY(1f);
            } else {
                panel.setAlpha(0f);
                panel.setScaleX(0.94f);
                panel.setScaleY(0.94f);
                panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240)
                    .setInterpolator(new DecelerateInterpolator(1.5f)).start();
            }
        }

        private void build() {
            LinearLayout heading = new LinearLayout(activity);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = text("Stockfish controls", 21, Color.WHITE, true);
            heading.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView close = text("×", 28, MUTED, false);
            close.setGravity(Gravity.CENTER);
            close.setBackground(ripple());
            close.setOnClickListener(view -> dismissAnimated());
            heading.addView(close, new LinearLayout.LayoutParams(dp(40), dp(40)));
            panel.addView(heading);
            TextView subtitle = text("Adjust this device's analysis without leaving the board.", 13, MUTED, false);
            subtitle.setPadding(0, dp(2), 0, dp(18));
            panel.addView(subtitle);

            addSection("Analysis depth");
            addChoices(choices(new String[]{"Quick", "Normal", "Deep"}, depth, selected -> depth = selected));

            addSection("Candidate lines");
            addChoices(choices(new String[]{"1", "2", "3"}, lines - 1, selected -> lines = selected + 1));

            addSection("Move choice");
            addRankRange();
            TextView rankNote = text("Set both numbers the same for one rank, or choose a range to pick randomly. "
                + "Moves more than 0.5 pawns worse than Stockfish's top line are skipped; if none in the range "
                + "is safe, it uses #1. Deeper ranks take longer and use more battery.", 12, MUTED, false);
            rankNote.setPadding(0, dp(8), 0, dp(4));
            panel.addView(rankNote);

            addSection("On the board");
            addSwitch("Best-move arrows", "Show Stockfish's suggested lines.", arrows,
                (button, checked) -> arrows = checked);
            addSwitch("Evaluation bar", "Show who is better and by how much.", evalBar,
                (button, checked) -> evalBar = checked);
            addSection("Human think-time estimate");
            addInfoCard(Analysis.thinkTimeEstimate());
            addSection("Why this move?");
            addInfoCard(Analysis.lastMoveExplanation());
            addSection("Game recap");
            addInfoCard(Analysis.gameRecap());
            addSection("Opponent-style prediction");
            addInfoCard(Analysis.opponentStyleSummary());
            if (Features.lichessPuzzlesPatched() && Features.isEnabled(Features.LICHESS_PUZZLES)) {
                TextView savePuzzle = text("Save last mistake as a puzzle", 14, Color.WHITE, true);
                savePuzzle.setGravity(Gravity.CENTER);
                savePuzzle.setPadding(dp(12), dp(12), dp(12), dp(12));
                savePuzzle.setBackground(ripple(CARD, 14));
                savePuzzle.setVisibility(Analysis.hasSaveableMistake() ? View.VISIBLE : View.GONE);
                savePuzzle.setOnClickListener(view -> {
                    if (Analysis.saveLastMistakeAsPuzzle()) {
                        Utils.toast("Saved. Choose Mistakes to revisit in Lichess Puzzles settings to practice it.");
                        savePuzzle.setVisibility(View.GONE);
                    } else {
                        Utils.toast("This move could not be saved as a puzzle.");
                    }
                });
                LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                saveParams.bottomMargin = dp(10);
                panel.addView(savePuzzle, saveParams);
            }
            TextView note = text("Live-game analysis remains off unless everyone agreed to it in Stockfish settings.",
                12, MUTED, false);
            note.setPadding(0, dp(14), 0, dp(16));
            panel.addView(note);

            LinearLayout actions = new LinearLayout(activity);
            actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            TextView apply = text("Apply", 15, Color.WHITE, true);
            apply.setGravity(Gravity.CENTER);
            apply.setPadding(dp(22), 0, dp(22), 0);
            apply.setMinHeight(dp(44));
            apply.setBackground(ripple(0xFF81B64C, 16));
            apply.setOnClickListener(view -> apply());
            actions.addView(apply, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            panel.addView(actions);
        }

        private LinearLayout choices(String[] labels, int selected, ChoiceListener listener) {
            TextView[] choices = new TextView[labels.length];
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(dp(4), dp(4), dp(4), dp(4));
            row.setBackground(shape(CARD, 0, 14));
            for (int i = 0; i < labels.length; i++) {
                final int index = i;
                TextView choice = text(labels[i], 14, i == selected ? Color.WHITE : MUTED, i == selected);
                choice.setGravity(Gravity.CENTER);
                choice.setMinHeight(dp(42));
                choice.setBackground(shape(i == selected ? 0xFF3D5930 : Color.TRANSPARENT, 0, 11));
                choice.setOnClickListener(view -> {
                    listener.select(index);
                    for (int j = 0; j < choices.length; j++) {
                        choices[j].setTextColor(j == index ? Color.WHITE : MUTED);
                        choices[j].setTypeface(Typeface.DEFAULT, j == index ? Typeface.BOLD : Typeface.NORMAL);
                        choices[j].setBackground(shape(j == index ? 0xFF3D5930 : Color.TRANSPARENT, 0, 11));
                    }
                });
                row.addView(choice, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                choices[i] = choice;
            }
            return row;
        }

        private void addChoices(LinearLayout row) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.bottomMargin = dp(4);
            panel.addView(row, params);
        }

        private void addRankRange() {
            LinearLayout row = new LinearLayout(activity);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(6), dp(12), dp(6));
            row.setBackground(shape(CARD, 0, 14));
            NumberPicker from = numberPicker(rankStart);
            NumberPicker to = numberPicker(rankEnd);
            TextView through = text("through", 13, MUTED, false);
            through.setGravity(Gravity.CENTER);
            row.addView(from, new LinearLayout.LayoutParams(0, dp(76), 1f));
            row.addView(through, new LinearLayout.LayoutParams(dp(66), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(to, new LinearLayout.LayoutParams(0, dp(76), 1f));
            from.setOnValueChangedListener((picker, oldValue, newValue) -> rankStart = newValue);
            to.setOnValueChangedListener((picker, oldValue, newValue) -> rankEnd = newValue);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.bottomMargin = dp(4);
            panel.addView(row, params);
        }

        private NumberPicker numberPicker(int value) {
            NumberPicker picker = new NumberPicker(activity);
            picker.setMinValue(1);
            picker.setMaxValue(50);
            picker.setValue(value);
            picker.setWrapSelectorWheel(false);
            picker.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            return picker;
        }

        private void addSection(String title) {
            TextView heading = text(title, 14, Color.WHITE, true);
            heading.setPadding(0, dp(14), 0, dp(8));
            panel.addView(heading);
        }

        private void addSwitch(String title, String summary, boolean checked,
                               CompoundButton.OnCheckedChangeListener listener) {
            LinearLayout row = new LinearLayout(activity);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(10), dp(10));
            row.setBackground(shape(CARD, 0, 14));
            LinearLayout textColumn = new LinearLayout(activity);
            textColumn.setOrientation(LinearLayout.VERTICAL);
            textColumn.addView(text(title, 14, Color.WHITE, true));
            TextView detail = text(summary, 12, MUTED, false);
            detail.setPadding(0, dp(3), 0, 0);
            textColumn.addView(detail);
            row.addView(textColumn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Switch toggle = new Switch(activity);
            toggle.setChecked(checked);
            toggle.setButtonTintList(ColorStateList.valueOf(0xFF81B64C));
            toggle.setOnCheckedChangeListener(listener);
            row.addView(toggle);
            row.setOnClickListener(view -> toggle.setChecked(!toggle.isChecked()));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.bottomMargin = dp(8);
            panel.addView(row, params);
        }

        private void apply() {
            Analysis.setDepthIndex(depth);
            Analysis.setLines(lines);
            Analysis.setRankRange(rankStart, rankEnd);
            Analysis.setArrows(arrows);
            Analysis.setBar(evalBar);
            Runnable complete = () -> {
                dismiss();
                Analysis.refresh();
            };
            if (Features.reducedMotion()) complete.run();
            else panel.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(120)
                .setInterpolator(new DecelerateInterpolator()).withEndAction(complete).start();
        }

        private void addInfoCard(String value) {
            TextView card = text(value, 13, MUTED, false);
            card.setPadding(dp(12), dp(12), dp(12), dp(12));
            card.setBackground(shape(CARD, 0, 14));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.bottomMargin = dp(4);
            panel.addView(card, params);
        }

        private void dismissAnimated() {
            if (!isShowing()) return;
            if (Features.reducedMotion()) {
                dismiss();
                return;
            }
            panel.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(120)
                .setInterpolator(new DecelerateInterpolator()).withEndAction(this::dismiss).start();
        }

        private TextView text(String value, float size, int color, boolean bold) {
            TextView view = new TextView(activity);
            view.setText(value);
            view.setTextSize(size);
            view.setTextColor(color);
            if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            return view;
        }

        private GradientDrawable shape(int color, int stroke, float radius) {
            GradientDrawable drawable = new GradientDrawable();
            drawable.setColor(color);
            drawable.setCornerRadius(dp(radius));
            if (stroke != 0) drawable.setStroke(dp(1), stroke);
            return drawable;
        }

        private android.graphics.drawable.Drawable ripple() {
            return ripple(Color.TRANSPARENT, 20);
        }

        private android.graphics.drawable.Drawable ripple(int color, float radius) {
            GradientDrawable content = shape(color, 0, radius);
            if (Build.VERSION.SDK_INT >= 21) {
                return new android.graphics.drawable.RippleDrawable(
                    ColorStateList.valueOf(0x3381B64C), content, null);
            }
            return content;
        }

        private int dp(float value) {
            return Utils.dp(value);
        }

        private interface ChoiceListener {
            void select(int index);
        }
    }
}

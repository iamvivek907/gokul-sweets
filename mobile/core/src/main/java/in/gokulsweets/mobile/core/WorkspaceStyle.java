package in.gokulsweets.mobile.core;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shared visual treatment for the two authenticated native workspaces. */
public final class WorkspaceStyle {
    public static final int STAFF = 0xff771e39;
    public static final int RIDER = 0xff145649;
    public static final int INK = 0xff211c25;
    public static final int MUTED = 0xff5b525e;
    public static final int PAPER = 0xfffaf6f0;

    private WorkspaceStyle() {}

    public static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    public static void add(LinearLayout parent, android.view.View child, int top) {
        var params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(parent.getContext(), top);
        parent.addView(child, params);
    }

    public static TextView text(Context context, String label, int size, int color, boolean bold) {
        var view = new TextView(context);
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    public static LinearLayout banner(Context context, String title, String detail, int accent) {
        var banner = surface(context, accent, 24);
        add(
                banner,
                text(context, context.getString(R.string.workspace_brand), 13, Color.WHITE, true),
                0);
        var heading = text(context, title, 29, Color.WHITE, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        add(banner, heading, 6);
        add(banner, text(context, detail, 16, Color.WHITE, false), 6);
        return banner;
    }

    public static LinearLayout surface(Context context, int color, int radius) {
        var panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(shape(context, color, radius, 0));
        int inset = dp(context, 16);
        panel.setPadding(inset, inset, inset, inset);
        return panel;
    }

    public static void field(EditText field, int accent) {
        var normal = shape(field.getContext(), Color.WHITE, 12, 0xff8b7f89);
        var focused = shape(field.getContext(), Color.WHITE, 12, accent, 2);
        var background = new StateListDrawable();
        background.addState(new int[] {android.R.attr.state_focused}, focused);
        background.addState(new int[] {}, normal);
        field.setBackground(background);
        field.setTextColor(INK);
        field.setHintTextColor(MUTED);
        field.setTextSize(16);
        field.setMinHeight(dp(field.getContext(), 54));
        int inset = dp(field.getContext(), 12);
        field.setPadding(inset, inset, inset, inset);
    }

    public static void button(Button button, int accent, boolean primary) {
        var context = button.getContext();
        var states = new StateListDrawable();
        int container = primary ? accent : (accent & 0x00ffffff) | 0x0d000000;
        int outline = primary ? 0 : accent;
        states.addState(
                new int[] {-android.R.attr.state_enabled}, shape(context, 0xffe8e2df, 15, 0));
        states.addState(
                new int[] {android.R.attr.state_focused}, shape(context, container, 15,
                        primary ? 0xfff8ce89 : accent));
        states.addState(new int[] {}, shape(context, container, 15, outline));
        int ripple = primary ? 0x3fffffff : (accent & 0x00ffffff) | 0x26000000;
        button.setBackground(new RippleDrawable(
                ColorStateList.valueOf(ripple), states, shape(context, Color.WHITE, 15, 0)));
        button.setTextColor(
                new ColorStateList(
                        new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                        new int[] {MUTED, primary ? Color.WHITE : accent}));
        button.setAllCaps(false);
        button.setTextSize(primary ? 15 : 14);
        button.setMinHeight(dp(context, 52));
        button.setMinimumHeight(dp(context, 52));
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setGravity(Gravity.CENTER);
        int inset = dp(context, 12);
        int verticalInset = dp(context, 8);
        button.setPadding(inset, verticalInset, inset, verticalInset);
        button.setStateListAnimator(null);
        button.setElevation(primary ? dp(context, 2) : 0);
    }

    /** Treats secondary settings as list rows so the main workspace actions remain prominent. */
    public static void setting(Button button, int accent) {
        var context = button.getContext();
        int tint = accent & 0x00ffffff;
        var fill = new StateListDrawable();
        fill.addState(new int[] {android.R.attr.state_focused}, shape(context, tint | 0x12000000, 12, accent));
        fill.addState(new int[] {}, shape(context, tint | 0x0c000000, 12, 0));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(tint | 0x26000000), fill,
                shape(context, Color.WHITE, 12, 0)));
        button.setElevation(0);
        button.setAllCaps(false);
        button.setStateListAnimator(null);
        button.setMinHeight(dp(context, 52));
        button.setMinimumHeight(dp(context, 52));
        button.setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8));
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setTextColor(new ColorStateList(
                new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                new int[] {MUTED, accent}));
        button.setTextSize(14);
    }

    /** Creates a continuous navigation surface with room around the system insets. */
    public static void navigation(LinearLayout bar) {
        var context = bar.getContext();
        bar.setBackgroundColor(Color.WHITE);
        bar.setElevation(dp(context, 6));
        bar.setPadding(dp(context, 12), dp(context, 6), dp(context, 12), dp(context, 8));
    }

    /** Keeps the selection on the icon so tab targets form one visual bar. */
    public static void tab(Button button, int accent, int icon, boolean selected) {
        var context = button.getContext();
        var ripple = new RippleDrawable(ColorStateList.valueOf(0x22413238), null,
                shape(context, Color.WHITE, 16, 0));
        button.setBackground(ripple);
        button.setMinHeight(dp(context, 56));
        button.setMinimumHeight(dp(context, 56));
        button.setPadding(dp(context, 4), dp(context, 5), dp(context, 4), dp(context, 5));
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setStateListAnimator(null);
        button.setTextSize(13);
        button.setTextColor(selected ? accent : MUTED);
        button.setTypeface(Typeface.create(selected ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        var glyph = context.getDrawable(icon);
        if (glyph != null) {
            glyph = glyph.mutate();
            glyph.setTint(selected ? accent : MUTED);
            int size = dp(context, 23);
            glyph.setBounds(0, 0, size, size);
            int tint = (accent & 0x00ffffff) | 0x18000000;
            var indicator = new android.graphics.drawable.LayerDrawable(
                    new android.graphics.drawable.Drawable[] {shape(context, selected ? tint : Color.TRANSPARENT, 14, 0), glyph});
            indicator.setLayerSize(1, size, size);
            indicator.setLayerGravity(1, Gravity.CENTER);
            indicator.setBounds(0, 0, dp(context, 48), dp(context, 28));
            button.setCompoundDrawables(null, indicator, null, null);
        }
        button.setCompoundDrawablePadding(dp(context, 2));
    }

    private static GradientDrawable shape(Context context, int color, int radius, int stroke) {
        return shape(context, color, radius, stroke, 1);
    }

    private static GradientDrawable shape(Context context, int color, int radius, int stroke, int width) {
        var background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(context, radius));
        if (stroke != 0) background.setStroke(dp(context, width), stroke);
        return background;
    }
}

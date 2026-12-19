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
        var focused = shape(field.getContext(), Color.WHITE, 12, accent);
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
        states.addState(
                new int[] {-android.R.attr.state_enabled}, shape(context, 0xffe4dee2, 12, 0));
        states.addState(
                new int[] {},
                shape(context, primary ? accent : Color.WHITE, 12, primary ? 0 : accent));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x244d3e4b), states, null));
        button.setTextColor(
                new ColorStateList(
                        new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                        new int[] {MUTED, primary ? Color.WHITE : accent}));
        button.setAllCaps(false);
        button.setTextSize(16);
        button.setMinHeight(dp(context, 52));
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setGravity(Gravity.CENTER);
        int inset = dp(context, 12);
        button.setPadding(inset, inset, inset, inset);
        button.setStateListAnimator(null);
    }

    /** Applies a compact icon and label while keeping a full-width bottom navigation target. */
    public static void tab(Button button, int accent, int icon, boolean selected) {
        button(button, accent, selected);
        var drawable = button.getContext().getDrawable(icon);
        if (drawable != null) {
            drawable = drawable.mutate();
            drawable.setTint(selected ? Color.WHITE : accent);
            button.setCompoundDrawablesWithIntrinsicBounds(null, drawable, null, null);
        }
        button.setCompoundDrawablePadding(dp(button.getContext(), 3));
        button.setTextSize(13);
    }

    private static GradientDrawable shape(Context context, int color, int radius, int stroke) {
        var background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(context, radius));
        if (stroke != 0) background.setStroke(dp(context, 1), stroke);
        return background;
    }
}

package com.rea.tools;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Pure Android SDK Material-dark UI kit inspired by PCAPdroid's dashboard:
 * dark #121212 canvas, #1E1E1E flat elevated surfaces, #26A69A teal accent,
 * #4CAF50 active green, #FFA726 amber, #EF5350 error red.
 */
public final class UiKit {
    public static final int BG = Color.parseColor("#121212");
    public static final int APP_BAR = Color.parseColor("#1E1E1E");
    public static final int SURFACE = Color.parseColor("#1E1E1E");
    public static final int SURFACE_HERO = Color.parseColor("#1B2626");
    public static final int SURFACE_2 = Color.parseColor("#2A2A2A");
    public static final int BORDER = Color.parseColor("#323232");
    public static final int BORDER_ACCENT = Color.parseColor("#26A69A");
    public static final int TEXT = Color.parseColor("#F5F5F5");
    public static final int TEXT_SOFT = Color.parseColor("#CFD8DC");
    public static final int MUTED = Color.parseColor("#90A4AE");
    public static final int ACCENT = Color.parseColor("#26A69A");
    public static final int ACCENT_DARK = Color.parseColor("#071F1D");
    public static final int ACCENT_DIM = Color.parseColor("#143330");
    public static final int OK = Color.parseColor("#66BB6A");
    public static final int OK_DIM = Color.parseColor("#16301A");
    public static final int WARN = Color.parseColor("#FFA726");
    public static final int WARN_DIM = Color.parseColor("#33240F");
    public static final int ERR = Color.parseColor("#EF5350");
    public static final int ERR_DIM = Color.parseColor("#361818");

    private UiKit() {}

    public static int dp(Context ctx, float dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics()));
    }

    public static GradientDrawable roundBg(int fill, int stroke, int strokePx, float radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fill);
        gd.setCornerRadius(radiusPx);
        if (strokePx > 0) gd.setStroke(strokePx, stroke);
        return gd;
    }

    public static GradientDrawable circleBg(int fill, int stroke, int strokePx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(fill);
        if (strokePx > 0) gd.setStroke(strokePx, stroke);
        return gd;
    }

    public static LinearLayout card(Context ctx, boolean hero) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(ctx, 14);
        ll.setPadding(pad, pad, pad, pad);
        ll.setBackground(roundBg(hero ? SURFACE_HERO : SURFACE, hero ? BORDER_ACCENT : BORDER, dp(ctx, 1), dp(ctx, 8)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 8);
        ll.setLayoutParams(lp);
        return ll;
    }

    public static LinearLayout listRowCard(Context ctx) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        int ph = dp(ctx, 12);
        int pv = dp(ctx, 10);
        ll.setPadding(ph, pv, ph, pv);
        ll.setBackgroundColor(SURFACE);
        ll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return ll;
    }

    public static View divider(Context ctx) {
        View v = new View(ctx);
        v.setBackgroundColor(BORDER);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1)));
        return v;
    }

    public static LinearLayout row(Context ctx) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.HORIZONTAL);
        ll.setGravity(Gravity.CENTER_VERTICAL);
        ll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return ll;
    }

    public static TextView eyebrow(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text.toUpperCase());
        tv.setTextColor(ACCENT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLetterSpacing(0.08f);
        return tv;
    }

    public static TextView title(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    public static TextView body(Context ctx, String text, int color, float sp) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return tv;
    }

    public static TextView monoBox(Context ctx, String text, int maxLines) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#B2DFDB"));
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        int p = dp(ctx, 10);
        tv.setPadding(p, p, p, p);
        tv.setBackground(roundBg(BG, BORDER, dp(ctx, 1), dp(ctx, 6)));
        tv.setTextIsSelectable(true);
        if (maxLines > 0) tv.setMaxLines(maxLines);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 6);
        tv.setLayoutParams(lp);
        return tv;
    }

    public static TextView chip(Context ctx, String text, int bg, int fg, int border) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(ctx, 7), dp(ctx, 2.5f), dp(ctx, 7), dp(ctx, 2.5f));
        tv.setBackground(roundBg(bg, border, dp(ctx, 1), dp(ctx, 4)));
        tv.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(ctx, 5);
        tv.setLayoutParams(lp);
        return tv;
    }

    public static Button btn(Context ctx, String label, String style) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setMinimumHeight(dp(ctx, 36));
        b.setMinHeight(dp(ctx, 36));
        b.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));
        if ("primary".equals(style)) {
            b.setTextColor(ACCENT_DARK);
            b.setBackground(roundBg(ACCENT, ACCENT, dp(ctx, 1), dp(ctx, 6)));
        } else if ("danger".equals(style)) {
            b.setTextColor(ERR);
            b.setBackground(roundBg(ERR_DIM, ERR, dp(ctx, 1), dp(ctx, 6)));
        } else if ("ok".equals(style)) {
            b.setTextColor(ACCENT_DARK);
            b.setBackground(roundBg(OK, OK, dp(ctx, 1), dp(ctx, 6)));
        } else {
            b.setTextColor(TEXT);
            b.setBackground(roundBg(SURFACE_2, BORDER, dp(ctx, 1), dp(ctx, 6)));
        }
        return b;
    }

    public static EditText input(Context ctx, String hint, String value, boolean multiline) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(MUTED);
        et.setText(value == null ? "" : value);
        et.setTextColor(TEXT);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        int p = dp(ctx, 10);
        et.setPadding(p, p, p, p);
        et.setBackground(roundBg(BG, BORDER, dp(ctx, 1), dp(ctx, 6)));
        if (multiline) {
            et.setTypeface(Typeface.MONOSPACE);
            et.setGravity(Gravity.TOP | Gravity.START);
            et.setMinLines(4);
            et.setMaxLines(10);
        } else {
            et.setSingleLine(true);
        }
        return et;
    }

    public static View spacer(Context ctx, float heightDp) {
        View v = new View(ctx);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, heightDp)));
        return v;
    }

    public static View hSpacer(Context ctx, float widthDp) {
        View v = new View(ctx);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, widthDp), 1));
        return v;
    }

    public static String fmtBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(java.util.Locale.US, "%.1f KiB", bytes / 1024.0);
        return String.format(java.util.Locale.US, "%.2f MiB", bytes / (1024.0 * 1024.0));
    }

    public static void copy(Context ctx, String label, String text) {
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text == null ? "" : text));
            Toast.makeText(ctx, "Copied to clipboard", Toast.LENGTH_SHORT).show();
        }
    }

    public static void share(Context ctx, String title, String text) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, title);
        send.putExtra(Intent.EXTRA_TEXT, text == null ? "" : text);
        Intent chooser = Intent.createChooser(send, "Share " + title);
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(chooser);
    }
}

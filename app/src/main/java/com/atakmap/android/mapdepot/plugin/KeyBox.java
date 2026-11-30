package com.atakmap.android.mapdepot.plugin;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The field an API key is pasted into, the same in the Add prompt and in Tool
 * Preferences.
 *
 * A bare EditText in a dark AlertDialog is one thin grey line under the
 * message, with no hint: on the operator's device check (2026-11-29) there was
 * no telling where the key went. This one is a bordered box that says what to
 * put in it, and the dialog opens with the cursor in it and the keyboard up.
 * Built on the host context, like the dialog it sits in.
 */
final class KeyBox {

    private KeyBox() {
    }

    static EditText make(Context host, String hint, String text) {
        final EditText box = new EditText(host);
        box.setSingleLine(true);
        box.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.setHint(hint);
        box.setHintTextColor(Color.parseColor("#9E9E9E"));
        box.setTextColor(Color.WHITE);
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        final int pad = dp(host, 12);
        box.setPadding(pad, pad, pad, pad);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#1A1A1A"));
        bg.setStroke(dp(host, 2), Color.parseColor("#00E5FF"));
        bg.setCornerRadius(dp(host, 4));
        box.setBackground(bg);
        if (text != null && !text.isEmpty()) {
            box.setText(text);
            box.setSelection(text.length());
        }
        return box;
    }

    /**
     * The box first, the explanation under it, in one scroller. With the
     * message above the box, a landscape keyboard left room only for the title
     * and the buttons and the box was pushed out of sight (dev 3, 2026-11-29).
     */
    static View panel(Context host, EditText box, String message) {
        final LinearLayout col = new LinearLayout(host);
        col.setOrientation(LinearLayout.VERTICAL);
        final int side = dp(host, 20);
        final LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        boxLp.setMargins(side, dp(host, 12), side, dp(host, 8));
        col.addView(box, boxLp);
        final TextView text = new TextView(host);
        text.setText(message);
        text.setTextColor(Color.parseColor("#DDDDDD"));
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        final LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        textLp.setMargins(side, dp(host, 4), side, dp(host, 12));
        col.addView(text, textLp);
        final ScrollView scroll = new ScrollView(host);
        scroll.addView(col);
        return scroll;
    }

    /** Shows the dialog with the cursor in the box and the keyboard up. */
    static AlertDialog show(AlertDialog.Builder b, EditText box) {
        final AlertDialog d = b.create();
        if (d.getWindow() != null)
            d.getWindow().setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        d.show();
        box.requestFocus();
        return d;
    }

    private static int dp(Context c, int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                v, c.getResources().getDisplayMetrics()));
    }
}

package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/** One temporary, non-interactive credit. The permanent licence links are in the module settings. */
final class OsmCredit {
    private OsmCredit() {}

    static boolean show(Activity owner) {
        try {
            ViewGroup root = owner.findViewById(android.R.id.content);
            if (root == null || !root.isAttachedToWindow() || root.getWidth() == 0) return false;
            float dp = root.getResources().getDisplayMetrics().density;
            TextView credit = new TextView(owner);
            credit.setText(OsmPaint.ATTRIBUTION);
            credit.setTextColor(Color.WHITE);
            credit.setTextSize(12);
            GradientDrawable background = new GradientDrawable();
            background.setColor(0xe52a343e);
            background.setCornerRadius(8 * dp);
            credit.setBackground(background);
            int pad = Math.round(6 * dp);
            credit.setPadding(2 * pad, pad, 2 * pad, pad);
            credit.measure(View.MeasureSpec.makeMeasureSpec(root.getWidth() - 4 * pad, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.UNSPECIFIED);
            int x = (root.getWidth() - credit.getMeasuredWidth()) / 2;
            int y = Math.min(Math.round(190 * dp), root.getHeight() / 3);
            credit.layout(x, y, x + credit.getMeasuredWidth(), y + credit.getMeasuredHeight());
            root.getOverlay().add(credit);
            root.postDelayed(() -> root.getOverlay().remove(credit), 8000);
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}

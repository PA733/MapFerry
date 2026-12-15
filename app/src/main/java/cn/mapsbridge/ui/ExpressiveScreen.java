package cn.mapsbridge.ui;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.PathInterpolator;
import android.widget.Button;
import android.widget.Checkable;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import cn.mapsbridge.R;
import dev.mapsbridge.core.Provider;

import java.util.function.Consumer;

/**
 * Pixel Settings Material 3 Expressive base screen toolkit:
 * dynamic M3 surface containers, 24dp/4dp segmented card groups,
 * animated M3Switch (with morphing thumb & checkmark) and M3Radio.
 */
abstract class ExpressiveScreen extends Activity {
    static final PathInterpolator M3_EMPHASIZED = new PathInterpolator(0.2f, 0f, 0f, 1f);
    static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    boolean dark;
    int bg, card, cardHigh, cardHighest;
    int fg, muted, accent, onAccent, tint, onTint;
    int secondaryContainer, onSecondaryContainer;
    int tertiaryContainer, onTertiaryContainer;
    int error, errorContainer, onErrorContainer;
    int outline, outlineVariant, ripple;

    LinearLayout page;
    ScrollView scrollView;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;

        if (Build.VERSION.SDK_INT >= 34) {
            bg = getColor(dark
                    ? android.R.color.system_surface_dark
                    : android.R.color.system_surface_container_low_light);
            card = getColor(dark
                    ? android.R.color.system_surface_container_dark
                    : android.R.color.system_surface_container_lowest_light);
            cardHigh = getColor(dark
                    ? android.R.color.system_surface_container_high_dark
                    : android.R.color.system_surface_container_light);
            cardHighest = getColor(dark
                    ? android.R.color.system_surface_container_highest_dark
                    : android.R.color.system_surface_container_highest_light);
            fg = getColor(dark
                    ? android.R.color.system_on_surface_dark
                    : android.R.color.system_on_surface_light);
            muted = getColor(dark
                    ? android.R.color.system_on_surface_variant_dark
                    : android.R.color.system_on_surface_variant_light);
            accent = getColor(dark
                    ? android.R.color.system_primary_dark
                    : android.R.color.system_primary_light);
            onAccent = getColor(dark
                    ? android.R.color.system_on_primary_dark
                    : android.R.color.system_on_primary_light);
            tint = getColor(dark
                    ? android.R.color.system_primary_container_dark
                    : android.R.color.system_primary_container_light);
            onTint = getColor(dark
                    ? android.R.color.system_on_primary_container_dark
                    : android.R.color.system_on_primary_container_light);
            secondaryContainer = getColor(dark
                    ? android.R.color.system_secondary_container_dark
                    : android.R.color.system_secondary_container_light);
            onSecondaryContainer = getColor(dark
                    ? android.R.color.system_on_secondary_container_dark
                    : android.R.color.system_on_secondary_container_light);
            tertiaryContainer = getColor(dark
                    ? android.R.color.system_tertiary_container_dark
                    : android.R.color.system_tertiary_container_light);
            onTertiaryContainer = getColor(dark
                    ? android.R.color.system_on_tertiary_container_dark
                    : android.R.color.system_on_tertiary_container_light);
            error = getColor(dark
                    ? android.R.color.system_error_dark
                    : android.R.color.system_error_light);
            errorContainer = getColor(dark
                    ? android.R.color.system_error_container_dark
                    : android.R.color.system_error_container_light);
            onErrorContainer = getColor(dark
                    ? android.R.color.system_on_error_container_dark
                    : android.R.color.system_on_error_container_light);
            outline = getColor(dark
                    ? android.R.color.system_outline_dark
                    : android.R.color.system_outline_light);
            outlineVariant = getColor(dark
                    ? android.R.color.system_outline_variant_dark
                    : android.R.color.system_outline_variant_light);
        } else {
            bg = getColor(R.color.md_background);
            card = getColor(R.color.md_surface_card);
            cardHigh = getColor(R.color.md_surface_container);
            cardHighest = getColor(R.color.md_surface_container_high);
            fg = getColor(R.color.md_on_surface);
            muted = getColor(R.color.md_on_surface_variant);
            accent = getColor(R.color.md_primary);
            onAccent = getColor(R.color.md_on_primary);
            tint = getColor(R.color.md_primary_container);
            onTint = getColor(R.color.md_on_primary_container);
            secondaryContainer = getColor(R.color.md_secondary_container);
            onSecondaryContainer = getColor(R.color.md_on_secondary_container);
            tertiaryContainer = getColor(R.color.md_tertiary_container);
            onTertiaryContainer = getColor(R.color.md_on_tertiary_container);
            error = getColor(R.color.md_error);
            errorContainer = getColor(R.color.md_error_container);
            onErrorContainer = getColor(R.color.md_on_error_container);
            outline = getColor(R.color.md_outline);
            outlineVariant = getColor(R.color.md_outline_variant);
        }
        ripple = withAlpha(fg, 0x1C);

        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().getDecorView().setBackgroundColor(bg);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(dark ? 0 : mask, mask);
            }
        }
    }

    int providerColor(Provider p) {
        if (p == null) return getColor(R.color.provider_google);
        return switch (p) {
            case AMAP -> getColor(R.color.provider_amap);
            case BAIDU -> getColor(R.color.provider_baidu);
            case OSM -> getColor(R.color.provider_osm);
            case SAMPLE -> getColor(R.color.provider_google);
        };
    }

    int providerContainerColor(Provider p) {
        if (p == null) return getColor(R.color.provider_google_container);
        return switch (p) {
            case AMAP -> getColor(R.color.provider_amap_container);
            case BAIDU -> getColor(R.color.provider_baidu_container);
            case OSM -> getColor(R.color.provider_osm_container);
            case SAMPLE -> getColor(R.color.provider_google_container);
        };
    }

    static int withAlpha(int color, int alpha) {
        return (color & 0x00ffffff) | ((Math.max(0, Math.min(255, alpha)) & 0xff) << 24);
    }

    static int blend(int from, int to, float fraction) {
        float f = Math.max(0f, Math.min(1f, fraction));
        float inv = 1f - f;
        int a = Math.round(Color.alpha(from) * inv + Color.alpha(to) * f);
        int r = Math.round(Color.red(from) * inv + Color.red(to) * f);
        int g = Math.round(Color.green(from) * inv + Color.green(to) * f);
        int b = Math.round(Color.blue(from) * inv + Color.blue(to) * f);
        return Color.argb(a, r, g, b);
    }

    int dp(float n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    float dpF(float n) {
        return n * getResources().getDisplayMetrics().density;
    }

    float spF(float n) {
        return n * getResources().getDisplayMetrics().scaledDensity;
    }

    LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    void weight(LinearLayout parent, View v) {
        parent.addView(v, new LinearLayout.LayoutParams(0, -2, 1f));
    }

    TextView text(CharSequence s, float sizeSp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        return t;
    }

    TextView mediumText(CharSequence s, float sizeSp, int color) {
        TextView t = text(s, sizeSp, color);
        t.setTypeface(MEDIUM);
        return t;
    }

    GradientDrawable shape(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dpF(radiusDp));
        return d;
    }

    GradientDrawable shapeRadii(int color, float tl, float tr, float br, float bl) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        float rTl = dpF(tl), rTr = dpF(tr), rBr = dpF(br), rBl = dpF(bl);
        d.setCornerRadii(new float[]{rTl, rTl, rTr, rTr, rBr, rBr, rBl, rBl});
        return d;
    }

    RippleDrawable rippleBg(GradientDrawable content) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        float[] radii = content.getCornerRadii();
        if (radii != null) mask.setCornerRadii(radii.clone());
        else mask.setCornerRadius(content.getCornerRadius());
        return new RippleDrawable(ColorStateList.valueOf(ripple), content, mask);
    }

    FrameLayout scaffold() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(bg);

        LinearLayout shell = column();
        scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        scrollView.setClipToPadding(false);
        scrollView.setVerticalScrollBarEnabled(false);

        page = column();
        page.setPadding(dp(16), dp(8), dp(16), dp(28));
        page.setFocusableInTouchMode(true);
        scrollView.addView(page, new FrameLayout.LayoutParams(-1, -2));
        shell.addView(scrollView, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(shell, new FrameLayout.LayoutParams(-1, -1));

        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                shell.setPadding(bars.left, bars.top, bars.right, 0);
                scrollView.setPadding(0, 0, 0, bars.bottom + dp(20));
                return insets;
            });
        } else {
            root.setFitsSystemWindows(true);
        }

        setContentView(root);
        return root;
    }

    TextView largeTitle(CharSequence s) {
        TextView t = mediumText(s, 30, fg);
        t.setPadding(dp(4), dp(18), dp(4), dp(4));
        page.addView(t);
        return t;
    }

    TextView pageSubtitle(CharSequence s) {
        TextView t = text(s, 14, muted);
        t.setLineSpacing(0f, 1.18f);
        t.setPadding(dp(4), 0, dp(4), dp(12));
        page.addView(t);
        return t;
    }

    TextView sectionHeader(int resId) {
        TextView t = mediumText(getString(resId), 14, accent);
        t.setPadding(dp(8), dp(22), dp(8), dp(10));
        page.addView(t);
        return t;
    }

    /**
     * Expressive segmented card group container:
     * outer corners 24dp, inner corners 4dp, 2dp spacing between visible children.
     */
    LinearLayout cardGroup() {
        return column();
    }

    void addGroupItem(LinearLayout group, View item) {
        group.addView(item, new LinearLayout.LayoutParams(-1, -2));
    }

    void refreshGroupShapes(LinearLayout group) {
        refreshGroupShapes(group, card);
    }

    void refreshGroupShapes(LinearLayout group, int fillColor) {
        int visibleCount = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            if (group.getChildAt(i).getVisibility() != View.GONE) visibleCount++;
        }
        int seen = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getVisibility() == View.GONE) continue;
            float top = (seen == 0) ? 24f : 4f;
            float bottom = (seen == visibleCount - 1) ? 24f : 4f;
            GradientDrawable base = shapeRadii(fillColor, top, top, bottom, bottom);
            Object errorFlag = child.getTag(R.id.tag_card_error);
            if (Boolean.TRUE.equals(errorFlag)) {
                base.setStroke(dp(1.5f), error);
            }
            if (child.isClickable()) {
                child.setBackground(rippleBg(base));
            } else {
                child.setBackground(base);
            }
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) child.getLayoutParams();
            lp.bottomMargin = (seen < visibleCount - 1) ? dp(2) : 0;
            child.setLayoutParams(lp);
            seen++;
        }
    }

    ImageView squircleBadge(int drawableRes, boolean activeTone) {
        ImageView i = new ImageView(this);
        i.setImageResource(drawableRes);
        i.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        styleSquircleBadge(i, activeTone);
        int pad = dp(10);
        i.setPadding(pad, pad, pad, pad);
        i.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return i;
    }

    void styleSquircleBadge(ImageView badge, boolean activeTone) {
        int iconColor = activeTone ? onTint : muted;
        int bgColor = activeTone ? tint : cardHighest;
        badge.setImageTintList(ColorStateList.valueOf(iconColor));
        badge.setBackground(shape(bgColor, 14f));
    }

    ImageView chevronView() {
        ImageView c = new ImageView(this);
        c.setImageResource(R.drawable.ic_chevron_right);
        c.setImageTintList(ColorStateList.valueOf(muted));
        c.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return c;
    }

    ImageButton circleIconButton(int drawableRes, CharSequence contentDesc,
                                 int fill, int iconTint, Runnable click) {
        ImageButton btn = new ImageButton(this);
        btn.setImageResource(drawableRes);
        btn.setImageTintList(ColorStateList.valueOf(iconTint));
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btn.setPadding(dp(8), dp(8), dp(8), dp(8));
        btn.setBackground(rippleBg(shape(fill, 20f)));
        btn.setContentDescription(contentDesc);
        btn.setOnClickListener(v -> click.run());
        return btn;
    }

    Button filledButton(int labelRes, int iconRes, Runnable click) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(labelRes);
        b.setTextSize(15.5f);
        b.setTypeface(MEDIUM);
        b.setMinHeight(dp(54));
        b.setTextColor(onAccent);
        b.setPadding(dp(22), dp(12), dp(22), dp(12));
        if (iconRes != 0) {
            Drawable d = getDrawable(iconRes);
            if (d != null) {
                d = d.mutate();
                d.setTint(onAccent);
                d.setBounds(0, 0, dp(20), dp(20));
                b.setCompoundDrawablesRelative(d, null, null, null);
                b.setCompoundDrawablePadding(dp(8));
            }
        }
        b.setStateListAnimator(null);
        b.setBackground(rippleBg(shape(accent, 27f)));
        b.setOnClickListener(v -> click.run());
        return b;
    }

    Button tonalButton(int labelRes, int iconRes, Runnable click) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(labelRes);
        b.setTextSize(15f);
        b.setTypeface(MEDIUM);
        b.setMinHeight(dp(48));
        b.setTextColor(onSecondaryContainer);
        b.setPadding(dp(20), dp(10), dp(20), dp(10));
        if (iconRes != 0) {
            Drawable d = getDrawable(iconRes);
            if (d != null) {
                d = d.mutate();
                d.setTint(onSecondaryContainer);
                d.setBounds(0, 0, dp(18), dp(18));
                b.setCompoundDrawablesRelative(d, null, null, null);
                b.setCompoundDrawablePadding(dp(8));
            }
        }
        b.setStateListAnimator(null);
        b.setBackground(rippleBg(shape(secondaryContainer, 24f)));
        b.setOnClickListener(v -> click.run());
        return b;
    }

    void styleDialog(AlertDialog dialog) {
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(shape(dark ? cardHigh : card, 28f));
        }
    }

    /** Animated Material Design 3 Switch (52dp x 32dp pill track with morphing thumb & checkmark). */
    final class M3Switch extends View implements Checkable {
        private boolean checked;
        private float progress;
        private float pressProgress;
        private ValueAnimator animator;
        private ValueAnimator pressAnimator;
        private Consumer<Boolean> listener;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint checkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final Path checkPath = new Path();

        M3Switch(boolean initialChecked) {
            super(ExpressiveScreen.this);
            this.checked = initialChecked;
            this.progress = initialChecked ? 1f : 0f;
            checkPaint.setStyle(Paint.Style.STROKE);
            checkPaint.setStrokeCap(Paint.Cap.ROUND);
            checkPaint.setStrokeJoin(Paint.Join.ROUND);
            setClickable(true);
            setFocusable(true);
        }

        void setOnCheckedChanged(Consumer<Boolean> listener) {
            this.listener = listener;
        }

        @Override
        public void setEnabled(boolean enabled) {
            super.setEnabled(enabled);
            setAlpha(enabled ? 1f : 0.42f);
            invalidate();
        }

        @Override
        public void setChecked(boolean value) {
            setChecked(value, isAttachedToWindow(), true);
        }

        void setCheckedSilent(boolean value, boolean animate) {
            setChecked(value, animate && isAttachedToWindow(), false);
        }

        private void setChecked(boolean value, boolean animate, boolean notify) {
            if (this.checked == value && (animator == null || !animator.isRunning())) {
                progress = value ? 1f : 0f;
                invalidate();
                return;
            }
            this.checked = value;
            if (animator != null) animator.cancel();
            float target = value ? 1f : 0f;
            if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
                progress = target;
                invalidate();
            } else {
                animator = ValueAnimator.ofFloat(progress, target);
                animator.setDuration(200);
                animator.setInterpolator(M3_EMPHASIZED);
                animator.addUpdateListener(a -> {
                    progress = (float) a.getAnimatedValue();
                    invalidate();
                });
                animator.start();
            }
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
            if (notify && listener != null) listener.accept(checked);
        }

        @Override
        public boolean isChecked() {
            return checked;
        }

        @Override
        public void toggle() {
            if (!isEnabled()) return;
            setChecked(!checked);
        }

        @Override
        public boolean performClick() {
            if (!isEnabled()) return false;
            toggle();
            return super.performClick();
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            animatePress(isEnabled() && isPressed() ? 1f : 0f);
        }

        private void animatePress(float target) {
            if (pressAnimator != null) pressAnimator.cancel();
            if (!ValueAnimator.areAnimatorsEnabled()) {
                pressProgress = target;
                invalidate();
                return;
            }
            pressAnimator = ValueAnimator.ofFloat(pressProgress, target);
            pressAnimator.setDuration(120);
            pressAnimator.addUpdateListener(a -> {
                pressProgress = (float) a.getAnimatedValue();
                invalidate();
            });
            pressAnimator.start();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(dp(52), dp(32));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float stroke = dpF(2f) * (1f - progress);
            float inset = stroke / 2f + dpF(0.5f);
            trackRect.set(inset, inset, w - inset, h - inset);
            float trackRadius = trackRect.height() / 2f;

            int trackColor = blend(cardHighest, accent, progress);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(trackColor);
            canvas.drawRoundRect(trackRect, trackRadius, trackRadius, paint);

            if (stroke > 0.2f) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                paint.setColor(withAlpha(outline, Math.round(255 * (1f - progress))));
                canvas.drawRoundRect(trackRect, trackRadius, trackRadius, paint);
            }

            float cx = dpF(16f) + (dpF(36f) - dpF(16f)) * progress;
            float cy = h / 2f;
            float baseRadius = dpF(8f) + (dpF(12f) - dpF(8f)) * progress;
            float thumbRadius = baseRadius + (dpF(14f) - baseRadius) * pressProgress;
            int thumbColor = blend(outline, onAccent, progress);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(thumbColor);
            canvas.drawCircle(cx, cy, thumbRadius, paint);

            if (progress > 0.25f) {
                float checkAlpha = Math.min(1f, (progress - 0.25f) / 0.75f);
                checkPaint.setColor(withAlpha(accent, Math.round(255 * checkAlpha)));
                checkPaint.setStrokeWidth(dpF(2f));
                float s = dpF(4.8f);
                checkPath.reset();
                checkPath.moveTo(cx - s * 0.85f, cy + s * 0.05f);
                checkPath.lineTo(cx - s * 0.18f, cy + s * 0.72f);
                checkPath.lineTo(cx + s * 0.95f, cy - s * 0.62f);
                canvas.drawPath(checkPath, checkPaint);
            }
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(Switch.class.getName());
            info.setCheckable(true);
            info.setChecked(checked);
        }
    }

    /** Animated Material Design 3 Radio indicator (24dp view: outer ring + animated center dot). */
    final class M3Radio extends View {
        private boolean selected;
        private float progress;
        private ValueAnimator animator;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        M3Radio(boolean initialSelected) {
            super(ExpressiveScreen.this);
            this.selected = initialSelected;
            this.progress = initialSelected ? 1f : 0f;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setRadioSelected(boolean value, boolean animate) {
            if (this.selected == value && (animator == null || !animator.isRunning())) {
                progress = value ? 1f : 0f;
                invalidate();
                return;
            }
            this.selected = value;
            if (animator != null) animator.cancel();
            float target = value ? 1f : 0f;
            if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
                progress = target;
                invalidate();
            } else {
                animator = ValueAnimator.ofFloat(progress, target);
                animator.setDuration(200);
                animator.setInterpolator(M3_EMPHASIZED);
                animator.addUpdateListener(a -> {
                    progress = (float) a.getAnimatedValue();
                    invalidate();
                });
                animator.start();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(dp(24), dp(24));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            int ringColor = blend(muted, accent, progress);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dpF(2f));
            paint.setColor(ringColor);
            canvas.drawCircle(cx, cy, dpF(9f), paint);

            if (progress > 0.01f) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(accent);
                canvas.drawCircle(cx, cy, dpF(5f) * progress, paint);
            }
        }
    }
}

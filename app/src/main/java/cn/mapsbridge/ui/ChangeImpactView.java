package cn.mapsbridge.ui;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.LinearInterpolator;

import cn.mapsbridge.R;
import cn.mapsbridge.ui.SearchSettings.Engine;
import dev.mapsbridge.core.Provider;

/**
 * Material 3 Expressive node-flow diagram inside the default source profile group:
 * animates which Google Maps capabilities (Place Search, Route Planning, Map Display)
 * will switch together versus remain pinned independently upon saving.
 */
@SuppressLint("ViewConstructor")
final class ChangeImpactView extends View {
    private final ExpressiveScreen screen;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF sourceNodeRect = new RectF();
    private final RectF[] targetRects = {new RectF(), new RectF(), new RectF()};
    private final Path[] branchPaths = {new Path(), new Path(), new Path()};
    private final Path pulseSegment = new Path();
    private final PathMeasure branchMeasure = new PathMeasure();
    private final DashPathEffect unlinkedDash;

    private Provider editingProvider = Provider.AMAP;
    private boolean routesFollow = true;
    private Provider pinnedRoutes;
    private boolean mapFollow = true;
    private Provider pinnedMap;
    private boolean hasPendingEdit;

    private float revealAnim = 1f;
    private float flowPhase;
    private ValueAnimator revealAnimator;
    private ValueAnimator flowAnimator;

    ChangeImpactView(ExpressiveScreen screen) {
        super(screen);
        this.screen = screen;
        strokePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        unlinkedDash = new DashPathEffect(new float[]{screen.dpF(4f), screen.dpF(4f)}, 0);
    }

    void bindImpact(Provider editing, SearchSettings.Engines engines, boolean dirtyFields) {
        Provider nextDefault = engines.search();
        boolean nextRoutesFollow = engines.follows(Engine.ROUTES);
        Provider nextPinnedRoutes = engines.selected(Engine.ROUTES);
        boolean nextMapFollow = engines.follows(Engine.BASEMAP);
        Provider nextPinnedMap = engines.selected(Engine.BASEMAP);
        boolean nextPending = editing != null && editing != Provider.SAMPLE
                && (editing != nextDefault || dirtyFields);

        boolean structuralChange = editingProvider != editing
                || routesFollow != nextRoutesFollow
                || mapFollow != nextMapFollow;

        editingProvider = editing == null ? Provider.SAMPLE : editing;
        routesFollow = nextRoutesFollow;
        pinnedRoutes = nextPinnedRoutes;
        mapFollow = nextMapFollow;
        pinnedMap = nextPinnedMap;
        hasPendingEdit = nextPending;

        if (structuralChange && ValueAnimator.areAnimatorsEnabled()) {
            if (revealAnimator != null) revealAnimator.cancel();
            revealAnimator = ValueAnimator.ofFloat(0.15f, 1f);
            revealAnimator.setDuration(320);
            revealAnimator.setInterpolator(ExpressiveScreen.M3_EMPHASIZED);
            revealAnimator.addUpdateListener(a -> {
                revealAnim = (float) a.getAnimatedValue();
                invalidate();
            });
            revealAnimator.start();
        } else {
            revealAnim = 1f;
        }

        updateFlowLoop();
        requestLayout();
        invalidate();
    }

    private boolean shouldFlow() {
        return isAttachedToWindow() && getVisibility() == VISIBLE
                && ValueAnimator.areAnimatorsEnabled()
                && editingProvider != Provider.SAMPLE && hasPendingEdit;
    }

    private void updateFlowLoop() {
        if (shouldFlow()) {
            if (flowAnimator == null) {
                flowAnimator = ValueAnimator.ofFloat(0f, 1f);
                flowAnimator.setDuration(1500);
                flowAnimator.setRepeatCount(ValueAnimator.INFINITE);
                flowAnimator.setInterpolator(new LinearInterpolator());
                flowAnimator.addUpdateListener(a -> {
                    flowPhase = (float) a.getAnimatedValue();
                    invalidate();
                });
            }
            if (!flowAnimator.isStarted()) flowAnimator.start();
        } else if (flowAnimator != null && flowAnimator.isStarted()) {
            flowAnimator.cancel();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateFlowLoop();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (revealAnimator != null) revealAnimator.cancel();
        if (flowAnimator != null) flowAnimator.cancel();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateFlowLoop();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int desired = screen.dp(editingProvider == Provider.SAMPLE ? 46f : 104f);
        setMeasuredDimension(width, resolveSize(desired, heightMeasureSpec));
    }

    private void layoutNodes(int w, int h) {
        float leftW = Math.min(screen.dpF(104f), w * 0.31f);
        float leftH = screen.dpF(50f);
        sourceNodeRect.set(0, (h - leftH) / 2f, leftW, (h + leftH) / 2f);

        float rightW = Math.min(screen.dpF(172f), w * 0.51f);
        float rightLeft = w - rightW;
        float rowH = screen.dpF(27f);
        float gap = (h - 3f * rowH) / 2f;
        for (int i = 0; i < 3; i++) {
            float top = i * (rowH + gap);
            targetRects[i].set(rightLeft, top, rightLeft + rightW, top + rowH);

            float sx = sourceNodeRect.right;
            float sy = sourceNodeRect.centerY();
            float ex = targetRects[i].left;
            float ey = targetRects[i].centerY();
            float midX = (sx + ex) * 0.5f;
            branchPaths[i].reset();
            branchPaths[i].moveTo(sx, sy);
            branchPaths[i].cubicTo(midX, sy, midX, ey, ex, ey);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (editingProvider == Provider.SAMPLE) {
            drawSampleBanner(canvas, w, h);
            return;
        }

        layoutNodes(w, h);

        int pColor = screen.providerColor(editingProvider);
        int pContainer = screen.providerContainerColor(editingProvider);

        // Left provider node pill
        fillPaint.setColor(pContainer);
        canvas.drawRoundRect(sourceNodeRect, screen.dpF(14f), screen.dpF(14f), fillPaint);
        if (hasPendingEdit) {
            strokePaint.setColor(ExpressiveScreen.withAlpha(pColor, 200));
            strokePaint.setStrokeWidth(screen.dpF(1.5f));
            canvas.drawRoundRect(sourceNodeRect, screen.dpF(14f), screen.dpF(14f), strokePaint);
        }

        textPaint.setTypeface(ExpressiveScreen.MEDIUM);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(screen.spF(12.5f));
        textPaint.setColor(pColor);
        canvas.drawText(shortName(editingProvider), sourceNodeRect.centerX(),
                sourceNodeRect.centerY() - screen.dpF(3f), textPaint);

        textPaint.setTypeface(null);
        textPaint.setTextSize(screen.spF(10.5f));
        textPaint.setColor(screen.muted);
        String stateTag = screen.getString(hasPendingEdit
                ? R.string.impact_source_pending : R.string.impact_source_current);
        canvas.drawText(stateTag, sourceNodeRect.centerX(),
                sourceNodeRect.centerY() + screen.dpF(12f), textPaint);

        boolean[] impacted = {true, routesFollow, mapFollow};
        String[] roleNames = {
                screen.getString(R.string.provider_search),
                screen.getString(R.string.provider_routes),
                screen.getString(R.string.provider_basemap)
        };
        Provider[] pinnedProviders = {null, pinnedRoutes, pinnedMap};

        for (int i = 0; i < 3; i++) {
            boolean linked = impacted[i];
            Path branch = branchPaths[i];
            RectF target = targetRects[i];

            if (linked) {
                branchMeasure.setPath(branch, false);
                float len = branchMeasure.getLength();
                pulseSegment.reset();
                branchMeasure.getSegment(0f, len * revealAnim, pulseSegment, true);

                linePaint.setPathEffect(null);
                linePaint.setColor(ExpressiveScreen.withAlpha(pColor, hasPendingEdit ? 135 : 175));
                linePaint.setStrokeWidth(screen.dpF(2f));
                canvas.drawPath(pulseSegment, linePaint);

                if (hasPendingEdit && len > 0f) {
                    float segLen = len * 0.32f;
                    float start = (flowPhase * (len + segLen)) - segLen;
                    float end = start + segLen;
                    float cStart = Math.max(0f, start);
                    float cEnd = Math.min(len, end);
                    if (cEnd > cStart) {
                        pulseSegment.reset();
                        branchMeasure.getSegment(cStart, cEnd, pulseSegment, true);
                        linePaint.setColor(pColor);
                        linePaint.setStrokeWidth(screen.dpF(3.2f));
                        canvas.drawPath(pulseSegment, linePaint);
                    }
                }

                fillPaint.setColor(ExpressiveScreen.withAlpha(pContainer, hasPendingEdit ? 235 : 170));
                canvas.drawRoundRect(target, screen.dpF(10f), screen.dpF(10f), fillPaint);

                String suffix = (i == 0)
                        ? screen.getString(hasPendingEdit ? R.string.impact_will_apply : R.string.impact_active_default)
                        : screen.getString(hasPendingEdit ? R.string.impact_will_follow : R.string.impact_following);
                drawTargetText(canvas, target, roleNames[i] + " · " + suffix, pColor, true);
            } else {
                linePaint.setPathEffect(unlinkedDash);
                linePaint.setColor(screen.outlineVariant);
                linePaint.setStrokeWidth(screen.dpF(1.4f));
                canvas.drawPath(branch, linePaint);
                linePaint.setPathEffect(null);

                fillPaint.setColor(screen.bg);
                canvas.drawRoundRect(target, screen.dpF(10f), screen.dpF(10f), fillPaint);

                String pinnedLabel = screen.getString(R.string.impact_pinned_keep,
                        shortName(pinnedProviders[i]));
                drawTargetText(canvas, target, roleNames[i] + " · " + pinnedLabel, screen.muted, false);
            }
        }
    }

    private void drawSampleBanner(Canvas canvas, int w, int h) {
        RectF box = new RectF(0, screen.dpF(4f), w, h - screen.dpF(4f));
        fillPaint.setColor(screen.bg);
        canvas.drawRoundRect(box, screen.dpF(12f), screen.dpF(12f), fillPaint);

        String text = screen.getString(R.string.impact_sample_isolated);
        textPaint.setTypeface(ExpressiveScreen.MEDIUM);
        textPaint.setTextAlign(Paint.Align.CENTER);
        float size = screen.spF(12.5f);
        textPaint.setTextSize(size);
        float maxW = w - screen.dpF(20f);
        if (maxW > 0 && textPaint.measureText(text) > maxW) {
            textPaint.setTextSize(Math.max(screen.spF(10f), size * (maxW / textPaint.measureText(text))));
        }
        textPaint.setColor(screen.muted);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float cy = h * 0.5f - (fm.ascent + fm.descent) * 0.5f;
        canvas.drawText(text, w * 0.5f, cy, textPaint);
    }

    private void drawTargetText(Canvas canvas, RectF rect, String label, int color, boolean medium) {
        textPaint.setTypeface(medium ? ExpressiveScreen.MEDIUM : null);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setTextSize(screen.spF(11.5f));
        textPaint.setColor(color);
        float maxW = rect.width() - screen.dpF(18f);
        String clipped = label;
        if (textPaint.measureText(clipped) > maxW) {
            int end = clipped.length();
            while (end > 1 && textPaint.measureText(clipped.substring(0, end) + "…") > maxW) end--;
            clipped = clipped.substring(0, end) + "…";
        }
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float ty = rect.centerY() - (fm.ascent + fm.descent) / 2f;
        canvas.drawText(clipped, rect.left + screen.dpF(10f), ty, textPaint);
    }

    private String shortName(Provider p) {
        if (p == null) return "Google";
        return screen.getString(switch (p) {
            case AMAP -> R.string.provider_short_amap;
            case BAIDU -> R.string.provider_short_baidu;
            case OSM -> R.string.provider_short_osm;
            case SAMPLE -> R.string.search_sample;
        });
    }
}

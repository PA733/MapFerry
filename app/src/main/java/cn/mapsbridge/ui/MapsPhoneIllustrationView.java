package cn.mapsbridge.ui;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

import cn.mapsbridge.R;
import cn.mapsbridge.ui.SearchSettings.Engine;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * Pixel Settings-style animated phone storyboard illustration demonstrating in real time
 * how Google Maps behaves for Place Search, Route Planning, and Map Display under the
 * user's current toggles and selected providers.
 */
@SuppressLint("ViewConstructor")
final class MapsPhoneIllustrationView extends LinearLayout {
    enum Scene { SEARCH, ROUTES, MAP }

    private final ExpressiveScreen screen;
    private final PhoneCanvas phoneCanvas;
    private final TextView captionPill;
    private final TextView[] sceneChips = new TextView[3];

    private Scene scene = Scene.SEARCH;
    private ValueAnimator loopAnimator;
    private ValueAnimator popAnimator;
    private float popScale = 1f;
    private float t; // Normalized storyboard timeline [0..1]
    private String lastCaption = "";
    private boolean lastHighlighted;

    // Bound engine snapshot
    private Provider searchSource;
    private boolean searchOn;
    private boolean suggestionsOn;
    private boolean nearbyOn;
    private String fixedCity = "";

    private Provider routeSource;
    private boolean routesOn;
    private Set<RoutePlan.Mode> navModes = EnumSet.noneOf(RoutePlan.Mode.class);

    private Provider mapSource;
    private boolean mapOn;
    private Provider markerSource;
    private boolean initialized;

    MapsPhoneIllustrationView(ExpressiveScreen screen) {
        super(screen);
        this.screen = screen;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setBackground(screen.shape(screen.card, 28f));
        setPadding(screen.dp(16), screen.dp(16), screen.dp(16), screen.dp(16));

        // Top scene selector pills (地点搜索 · 路径规划 · 地图显示)
        LinearLayout tabs = screen.row();
        tabs.setGravity(Gravity.CENTER);
        tabs.setBackground(screen.shape(screen.bg, 20f));
        tabs.setPadding(screen.dp(4), screen.dp(4), screen.dp(4), screen.dp(4));

        Scene[] scenes = Scene.values();
        int[] labels = {R.string.provider_search, R.string.provider_routes, R.string.provider_basemap};
        for (int i = 0; i < 3; i++) {
            final Scene target = scenes[i];
            TextView chip = screen.mediumText(screen.getString(labels[i]), 13f, screen.muted);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setEllipsize(TextUtils.TruncateAt.END);
            chip.setMinimumHeight(screen.dp(34));
            chip.setPadding(screen.dp(12), screen.dp(6), screen.dp(12), screen.dp(6));
            chip.setClickable(true);
            chip.setFocusable(true);
            chip.setOnClickListener(v -> setScene(target, true));
            sceneChips[i] = chip;
            LayoutParams lp = new LayoutParams(0, -2, 1f);
            if (i > 0) lp.setMarginStart(screen.dp(4));
            tabs.addView(chip, lp);
        }
        addView(tabs, new LayoutParams(-1, -2));

        // Center Pixel phone mockup canvas
        phoneCanvas = new PhoneCanvas();
        LayoutParams phoneLp = new LayoutParams(screen.dp(176), screen.dp(242));
        phoneLp.topMargin = screen.dp(10);
        addView(phoneCanvas, phoneLp);
        phoneCanvas.setClickable(true);
        phoneCanvas.setFocusable(false);
        phoneCanvas.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        phoneCanvas.setOnClickListener(v -> restartAnimation(true));

        // Synchronized narrative caption pill beneath the phone
        captionPill = screen.mediumText("", 12.5f, screen.muted);
        captionPill.setGravity(Gravity.CENTER);
        captionPill.setSingleLine(true);
        captionPill.setEllipsize(TextUtils.TruncateAt.END);
        captionPill.setPadding(screen.dp(14), screen.dp(7), screen.dp(14), screen.dp(7));
        LayoutParams pillLp = new LayoutParams(-2, -2);
        pillLp.topMargin = screen.dp(6);
        addView(captionPill, pillLp);

        refreshTabStyles();
        updateCaption(0f, true);
    }

    Scene scene() {
        return scene;
    }

    void setScene(Scene next, boolean bounce) {
        if (next == null) next = Scene.SEARCH;
        boolean changed = this.scene != next;
        this.scene = next;
        refreshTabStyles();
        if (changed || bounce) {
            restartAnimation(bounce);
        }
    }

    void bindState(SearchSettings.Engines engines, String savedCity, Scene preferredScene) {
        Provider nSearch = engines.search();
        boolean nSearchOn = engines.searching();
        boolean nSuggest = engines.suggestions();
        boolean nNearby = nSearchOn && engines.enabled(SearchSettings.Preference.NEARBY);
        String nCity = savedCity == null ? "" : savedCity.trim();

        Provider nRoute = engines.selected(Engine.ROUTES);
        boolean nRoutesOn = engines.routes();
        Set<RoutePlan.Mode> nNav = engines.navigation();

        Provider nMap = engines.selected(Engine.BASEMAP);
        boolean nMapOn = engines.basemap();
        Provider nMarker = engines.markers();

        boolean changed = !initialized
                || searchSource != nSearch
                || searchOn != nSearchOn
                || suggestionsOn != nSuggest
                || nearbyOn != nNearby
                || !Objects.equals(fixedCity, nCity)
                || routeSource != nRoute
                || routesOn != nRoutesOn
                || !Objects.equals(navModes, nNav)
                || mapSource != nMap
                || mapOn != nMapOn
                || markerSource != nMarker;

        searchSource = nSearch;
        searchOn = nSearchOn;
        suggestionsOn = nSuggest;
        nearbyOn = nNearby;
        fixedCity = nCity;
        routeSource = nRoute;
        routesOn = nRoutesOn;
        navModes = nNav.isEmpty() ? EnumSet.noneOf(RoutePlan.Mode.class) : EnumSet.copyOf(nNav);
        mapSource = nMap;
        mapOn = nMapOn;
        markerSource = nMarker;

        if (!initialized) {
            initialized = true;
            if (preferredScene != null) {
                scene = preferredScene;
            } else if (nSearchOn) {
                scene = Scene.SEARCH;
            } else if (nMapOn) {
                scene = Scene.MAP;
            } else if (nRoutesOn) {
                scene = Scene.ROUTES;
            }
            refreshTabStyles();
            updateA11y();
            restartAnimation(false);
            return;
        }

        if (preferredScene != null && scene != preferredScene) {
            scene = preferredScene;
            refreshTabStyles();
            updateA11y();
            restartAnimation(true);
            return;
        }

        updateA11y();
        if (changed) {
            refreshTabStyles();
            restartAnimation(true);
        }
    }

    private void updateA11y() {
        String sDesc = searchOn && searchSource != null ? fullProvider(searchSource) : "Google";
        String rDesc = routesOn && routeSource != null ? fullProvider(routeSource) : "Google";
        String mDesc = mapOn && mapSource != null ? fullProvider(mapSource) : "Google";
        setContentDescription(screen.getString(R.string.scope_preview_a11y, sDesc, rDesc, mDesc));
    }

    private void refreshTabStyles() {
        Scene[] all = Scene.values();
        boolean[] activeFlags = {searchOn, routesOn, mapOn};
        Provider[] providers = {searchSource, routeSource, mapSource};
        for (int i = 0; i < 3; i++) {
            boolean selected = scene == all[i];
            TextView chip = sceneChips[i];
            int labelRes = switch (all[i]) {
                case SEARCH -> R.string.provider_search;
                case ROUTES -> R.string.provider_routes;
                case MAP -> R.string.provider_basemap;
            };
            String base = screen.getString(labelRes);
            if (activeFlags[i] && providers[i] != null) {
                base = base + " · " + shortProvider(providers[i]);
            }
            chip.setText(base);
            if (selected) {
                chip.setTextColor(screen.onSecondaryContainer);
                chip.setBackground(screen.shape(screen.secondaryContainer, 16f));
            } else {
                chip.setTextColor(screen.muted);
                chip.setBackground(screen.rippleBg(screen.shape(Color.TRANSPARENT, 16f)));
            }
        }
    }

    private void restartAnimation(boolean bounce) {
        stopLoop();
        if (bounce && ValueAnimator.areAnimatorsEnabled()) {
            if (popAnimator != null) popAnimator.cancel();
            popAnimator = ValueAnimator.ofFloat(0.95f, 1.0f);
            popAnimator.setDuration(260);
            popAnimator.setInterpolator(ExpressiveScreen.M3_EMPHASIZED);
            popAnimator.addUpdateListener(a -> {
                popScale = (float) a.getAnimatedValue();
                phoneCanvas.invalidate();
            });
            popAnimator.start();
        } else {
            popScale = 1f;
        }
        startLoop();
    }

    private void startLoop() {
        if (!isAttachedToWindow() || getVisibility() != VISIBLE) return;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            t = 0.56f;
            updateCaption(t, true);
            phoneCanvas.invalidate();
            return;
        }
        if (loopAnimator != null) loopAnimator.cancel();
        loopAnimator = ValueAnimator.ofFloat(0f, 1f);
        loopAnimator.setDuration(4400L);
        loopAnimator.setInterpolator(new LinearInterpolator());
        loopAnimator.setRepeatCount(ValueAnimator.INFINITE);
        loopAnimator.setRepeatMode(ValueAnimator.RESTART);
        loopAnimator.addUpdateListener(a -> {
            t = (float) a.getAnimatedValue();
            updateCaption(t, false);
            phoneCanvas.invalidate();
        });
        loopAnimator.start();
    }

    private void stopLoop() {
        if (loopAnimator != null) {
            loopAnimator.cancel();
            loopAnimator = null;
        }
    }

    private void updateCaption(float time, boolean force) {
        String caption;
        boolean hi = false;

        switch (scene) {
            case SEARCH -> {
                if (!searchOn || searchSource == null) {
                    caption = screen.getString(time < 0.52f
                            ? R.string.anim_search_off_idle : R.string.anim_search_off_hint);
                } else {
                    String pName = shortProvider(searchSource);
                    hi = true;
                    if (time < 0.46f) {
                        if (suggestionsOn) {
                            caption = screen.getString(R.string.anim_search_suggest, pName);
                        } else if (!fixedCity.isEmpty()) {
                            caption = screen.getString(R.string.anim_search_city, fixedCity, pName);
                        } else if (nearbyOn) {
                            caption = screen.getString(R.string.anim_search_nearby, pName);
                        } else {
                            caption = screen.getString(R.string.anim_search_nationwide, pName);
                        }
                    } else {
                        caption = screen.getString(R.string.anim_search_card, pName);
                    }
                }
            }
            case ROUTES -> {
                if (!routesOn || routeSource == null) {
                    caption = screen.getString(R.string.anim_routes_off);
                } else {
                    String pName = shortProvider(routeSource);
                    if (time < 0.48f) {
                        hi = true;
                        caption = screen.getString(R.string.anim_routes_plan, pName);
                    } else if (!navModes.isEmpty()) {
                        hi = true;
                        caption = screen.getString(R.string.anim_routes_nav_on, pName);
                    } else if (routeSource == Provider.OSM) {
                        caption = screen.getString(R.string.anim_routes_osm_preview);
                    } else {
                        caption = screen.getString(R.string.anim_routes_preview_only);
                    }
                }
            }
            case MAP -> {
                if (!mapOn || mapSource == null) {
                    caption = screen.getString(R.string.anim_map_off);
                } else {
                    String pName = shortProvider(mapSource);
                    if (time < 0.46f) {
                        hi = true;
                        caption = screen.getString(R.string.anim_map_viewport, pName);
                    } else if (markerSource != null) {
                        hi = true;
                        caption = screen.getString(R.string.anim_map_markers_on, shortProvider(markerSource));
                    } else {
                        caption = screen.getString(R.string.anim_map_markers_off);
                    }
                }
            }
            default -> caption = "";
        }

        if (force || !caption.equals(lastCaption) || hi != lastHighlighted) {
            lastCaption = caption;
            lastHighlighted = hi;
            captionPill.setText(caption);
            captionPill.setTextColor(hi ? screen.onTint : screen.muted);
            captionPill.setBackground(screen.shape(hi ? screen.tint : screen.bg, 16f));
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        startLoop();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopLoop();
        if (popAnimator != null) popAnimator.cancel();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE) startLoop();
        else stopLoop();
    }

    private String shortProvider(Provider p) {
        if (p == null) return "Google";
        return screen.getString(switch (p) {
            case AMAP -> R.string.provider_short_amap;
            case BAIDU -> R.string.provider_short_baidu;
            case OSM -> R.string.provider_short_osm;
            case SAMPLE -> R.string.search_sample;
        });
    }

    private String fullProvider(Provider p) {
        if (p == null) return "Google";
        return screen.getString(switch (p) {
            case AMAP -> R.string.search_amap;
            case BAIDU -> R.string.search_baidu;
            case OSM -> R.string.search_osm;
            case SAMPLE -> R.string.search_sample;
        });
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static float range(float value, float start, float end) {
        if (end <= start) return 0f;
        return clamp01((value - start) / (end - start));
    }

    private static float ease(float v) {
        return ExpressiveScreen.M3_EMPHASIZED.getInterpolation(clamp01(v));
    }

    /** Pixel hardware phone canvas drawing the live Google Maps storyboard. */
    private final class PhoneCanvas extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint roadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint routePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private final RectF phoneRect = new RectF();
        private final RectF screenRect = new RectF();
        private final RectF tempRect = new RectF();
        private final Path screenClip = new Path();
        private final Path riverPath = new Path();
        private final Path routePath = new Path();
        private final Path routeSeg = new Path();
        private final Path pinPath = new Path();
        private final Path navArrow = new Path();
        private final PathMeasure pathMeasure = new PathMeasure();
        private final float[] pos = new float[2];
        private final float[] tan = new float[2];

        private final DashPathEffect googleRouteDash;
        private final DashPathEffect cityDash;

        PhoneCanvas() {
            super(MapsPhoneIllustrationView.this.screen);
            roadPaint.setStyle(Paint.Style.STROKE);
            roadPaint.setStrokeCap(Paint.Cap.ROUND);
            routePaint.setStyle(Paint.Style.STROKE);
            routePaint.setStrokeCap(Paint.Cap.ROUND);
            routePaint.setStrokeJoin(Paint.Join.ROUND);
            labelPaint.setTypeface(ExpressiveScreen.MEDIUM);

            googleRouteDash = new DashPathEffect(new float[]{screen.dpF(3.5f), screen.dpF(3.5f)}, 0);
            cityDash = new DashPathEffect(new float[]{screen.dpF(4.5f), screen.dpF(3f)}, 0);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int vw = getWidth();
            int vh = getHeight();
            if (vw <= 0 || vh <= 0) return;

            canvas.save();
            canvas.scale(popScale, popScale, vw / 2f, vh / 2f);

            float phoneW = screen.dpF(128f);
            float phoneH = screen.dpF(228f);
            float left = (vw - phoneW) / 2f;
            float top = (vh - phoneH) / 2f;
            phoneRect.set(left, top, left + phoneW, top + phoneH);

            // Pixel hardware side buttons
            int frameStroke = screen.dark ? 0xFF8E929B : 0xFF727780;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(frameStroke);
            float bL = phoneRect.right - screen.dpF(0.5f);
            float bR = phoneRect.right + screen.dpF(2.6f);
            tempRect.set(bL, phoneRect.top + screen.dpF(56f), bR, phoneRect.top + screen.dpF(70f));
            canvas.drawRoundRect(tempRect, screen.dpF(1.5f), screen.dpF(1.5f), paint);
            tempRect.set(bL, phoneRect.top + screen.dpF(80f), bR, phoneRect.top + screen.dpF(108f));
            canvas.drawRoundRect(tempRect, screen.dpF(1.5f), screen.dpF(1.5f), paint);

            // Bezel fill + metallic border
            float outerR = screen.dpF(20f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF0A0C10);
            canvas.drawRoundRect(phoneRect, outerR, outerR, paint);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(screen.dpF(1.6f));
            paint.setColor(frameStroke);
            canvas.drawRoundRect(phoneRect, outerR, outerR, paint);

            // Inner display viewport
            screenRect.set(
                    phoneRect.left + screen.dpF(8.5f),
                    phoneRect.top + screen.dpF(11f),
                    phoneRect.right - screen.dpF(8.5f),
                    phoneRect.bottom - screen.dpF(15f));
            float innerR = screen.dpF(13f);
            screenClip.reset();
            screenClip.addRoundRect(screenRect, innerR, innerR, Path.Direction.CW);

            float[] touchIndicator = new float[4]; // [x, y, alpha, press]
            int sc = canvas.save();
            canvas.clipPath(screenClip);

            switch (scene) {
                case SEARCH -> drawSearchScene(canvas, touchIndicator);
                case ROUTES -> drawRoutesScene(canvas, touchIndicator);
                case MAP -> drawMapScene(canvas, touchIndicator);
            }

            // Front camera punch-hole & bottom gesture pill inside display
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF0A0C10);
            canvas.drawCircle(screenRect.centerX(), screenRect.top + screen.dpF(5.5f), screen.dpF(2.2f), paint);

            paint.setColor(screen.dark ? 0x66FFFFFF : 0x551A1C1E);
            float barW = screen.dpF(34f);
            tempRect.set(screenRect.centerX() - barW / 2f, screenRect.bottom - screen.dpF(5f),
                    screenRect.centerX() + barW / 2f, screenRect.bottom - screen.dpF(3f));
            canvas.drawRoundRect(tempRect, screen.dpF(1f), screen.dpF(1f), paint);

            canvas.restoreToCount(sc);

            // Pixel Settings touch finger dot (drawn ABOVE screen clip so it can overlap the bezel)
            if (touchIndicator[2] > 0.01f) {
                drawTouchDot(canvas, touchIndicator[0], touchIndicator[1], touchIndicator[2], touchIndicator[3]);
            }

            canvas.restore();
        }

        private void drawUrbanBackdrop(Canvas canvas, Provider tileProvider, float zoom) {
            float sw = screenRect.width();
            float sh = screenRect.height();

            int baseLand = screen.dark ? 0xFF1E2426 : 0xFFEDEFEE;
            int landFill = baseLand;
            int minorRoad = screen.dark ? 0xFF323A3C : 0xFFD7DCDA;
            int majorRoad = screen.dark ? 0xFF495457 : 0xFFC2C9C7;
            int water = screen.dark ? 0xFF1A3647 : 0xFFAAD4E5;
            if (tileProvider != null) {
                int pColor = screen.providerColor(tileProvider);
                int pCont = screen.providerContainerColor(tileProvider);
                landFill = ExpressiveScreen.blend(baseLand, pCont, screen.dark ? 0.34f : 0.42f);
                minorRoad = ExpressiveScreen.withAlpha(pColor, screen.dark ? 68 : 55);
                majorRoad = ExpressiveScreen.withAlpha(pColor, screen.dark ? 150 : 125);
            }

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(landFill);
            canvas.drawRect(screenRect, paint);

            canvas.save();
            if (zoom != 1f) {
                canvas.scale(zoom, zoom, screenRect.centerX(), screenRect.centerY());
            }

            if (tileProvider == Provider.OSM) {
                paint.setColor(ExpressiveScreen.withAlpha(screen.providerColor(Provider.OSM), screen.dark ? 65 : 48));
                tempRect.set(screenRect.left + sw * 0.14f, screenRect.top + sh * 0.30f,
                        screenRect.left + sw * 0.46f, screenRect.top + sh * 0.48f);
                canvas.drawRoundRect(tempRect, screen.dpF(8f), screen.dpF(8f), paint);
            }

            riverPath.reset();
            riverPath.moveTo(screenRect.left - sw * 0.1f, screenRect.top + sh * 0.60f);
            riverPath.cubicTo(screenRect.left + sw * 0.28f, screenRect.top + sh * 0.48f,
                    screenRect.left + sw * 0.62f, screenRect.top + sh * 0.70f,
                    screenRect.right + sw * 0.1f, screenRect.top + sh * 0.54f);
            roadPaint.setColor(water);
            roadPaint.setStrokeWidth(screen.dpF(5.5f));
            canvas.drawPath(riverPath, roadPaint);

            roadPaint.setColor(minorRoad);
            roadPaint.setStrokeWidth(screen.dpF(1.2f));
            for (float fx : new float[]{0.22f, 0.48f, 0.76f}) {
                float rx = screenRect.left + sw * fx;
                canvas.drawLine(rx, screenRect.top - sh * 0.05f, rx - sw * 0.05f, screenRect.bottom + sh * 0.05f, roadPaint);
            }
            for (float fy : new float[]{0.27f, 0.47f, 0.73f}) {
                float ry = screenRect.top + sh * fy;
                canvas.drawLine(screenRect.left - sw * 0.05f, ry, screenRect.right + sw * 0.05f, ry + sh * 0.03f, roadPaint);
            }

            roadPaint.setColor(majorRoad);
            roadPaint.setStrokeWidth(screen.dpF(2.4f));
            canvas.drawLine(screenRect.left + sw * 0.08f, screenRect.bottom - sh * 0.10f,
                    screenRect.right - sw * 0.08f, screenRect.top + sh * 0.18f, roadPaint);

            canvas.restore();
        }

        private void drawSearchScene(Canvas canvas, float[] touch) {
            boolean active = searchOn && searchSource != null;
            drawUrbanBackdrop(canvas, mapOn ? mapSource : null, 1f);

            float sw = screenRect.width();
            float sh = screenRect.height();
            int pColor = active ? screen.providerColor(searchSource) : screen.providerColor(null);

            // Location reference pulse or fixed city circle
            if (active) {
                float gx = screenRect.left + sw * 0.48f;
                float gy = screenRect.top + sh * 0.50f;
                if (!fixedCity.isEmpty()) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(screen.dpF(1.3f));
                    paint.setColor(ExpressiveScreen.withAlpha(pColor, 170));
                    paint.setPathEffect(cityDash);
                    canvas.drawCircle(gx, gy, screen.dpF(24f), paint);
                    paint.setPathEffect(null);
                } else if (nearbyOn) {
                    float wave = (t * 2.5f) % 1f;
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(ExpressiveScreen.withAlpha(pColor, Math.round(95 * (1f - wave))));
                    canvas.drawCircle(gx, gy, screen.dpF(7f + 18f * wave), paint);
                    paint.setColor(Color.WHITE);
                    canvas.drawCircle(gx, gy, screen.dpF(4.2f), paint);
                    paint.setColor(pColor);
                    canvas.drawCircle(gx, gy, screen.dpF(2.8f), paint);
                }
            }

            // Floating Maps Search Pill at top
            RectF bar = new RectF(
                    screenRect.left + screen.dpF(7f),
                    screenRect.top + screen.dpF(12f),
                    screenRect.right - screen.dpF(7f),
                    screenRect.top + screen.dpF(32f));
            int surfaceFill = screen.dark ? 0xEE22282A : 0xF5FFFFFF;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(surfaceFill);
            canvas.drawRoundRect(bar, screen.dpF(10f), screen.dpF(10f), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(screen.dpF(1.2f));
            paint.setColor(ExpressiveScreen.withAlpha(pColor, 185));
            canvas.drawRoundRect(bar, screen.dpF(10f), screen.dpF(10f), paint);

            // Provider dot & text inside search bar
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(pColor);
            canvas.drawCircle(bar.left + screen.dpF(10f), bar.centerY(), screen.dpF(3.5f), paint);

            String badge = active ? shortProvider(searchSource) : "Google";
            labelPaint.setTextSize(screen.dpF(8.5f));
            labelPaint.setColor(pColor);
            Paint.FontMetrics fm = labelPaint.getFontMetrics();
            canvas.drawText(badge, bar.left + screen.dpF(17f),
                    bar.centerY() - (fm.ascent + fm.descent) / 2f, labelPaint);

            // Animated typing bar inside search box
            float typeLen = active ? clamp01(range(t, 0.06f, 0.26f)) : 0.6f;
            float textStart = bar.left + screen.dpF(19f) + labelPaint.measureText(badge) + screen.dpF(5f);
            float maxTypeW = Math.max(0f, bar.right - textStart - screen.dpF(8f));
            if (maxTypeW > screen.dpF(6f)) {
                tempRect.set(textStart, bar.centerY() - screen.dpF(2f),
                        textStart + maxTypeW * (0.35f + 0.5f * typeLen), bar.centerY() + screen.dpF(2f));
                paint.setColor(ExpressiveScreen.withAlpha(screen.fg, 95));
                canvas.drawRoundRect(tempRect, screen.dpF(2f), screen.dpF(2f), paint);
            }

            // Suggestion dropdown when suggestionsOn
            if (active && suggestionsOn && t >= 0.16f && t < 0.48f) {
                float open = ease(range(t, 0.16f, 0.25f));
                float close = 1f - ease(range(t, 0.42f, 0.48f));
                float vis = Math.min(open, close);
                float dropH = screen.dpF(36f) * vis;
                tempRect.set(bar.left, bar.bottom + screen.dpF(3f), bar.right, bar.bottom + screen.dpF(3f) + dropH);
                int dc = canvas.save();
                canvas.clipRect(tempRect);
                RectF fullDrop = new RectF(bar.left, bar.bottom + screen.dpF(3f), bar.right, bar.bottom + screen.dpF(39f));
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(surfaceFill);
                canvas.drawRoundRect(fullDrop, screen.dpF(8f), screen.dpF(8f), paint);
                for (int r = 0; r < 2; r++) {
                    float ry = fullDrop.top + screen.dpF(10f + r * 15f);
                    paint.setColor(pColor);
                    canvas.drawCircle(fullDrop.left + screen.dpF(10f), ry, screen.dpF(2.3f), paint);
                    paint.setColor(ExpressiveScreen.withAlpha(screen.fg, r == 0 ? 140 : 85));
                    canvas.drawRoundRect(fullDrop.left + screen.dpF(17f), ry - screen.dpF(2f),
                            fullDrop.left + screen.dpF(r == 0 ? 64f : 48f), ry + screen.dpF(2f),
                            screen.dpF(2f), screen.dpF(2f), paint);
                }
                canvas.restoreToCount(dc);
            }

            // Result pins + Place Card bottom sheet
            float cardVis = 0f;
            if (t >= 0.44f && t < 0.94f) {
                cardVis = Math.min(ease(range(t, 0.44f, 0.56f)), 1f - ease(range(t, 0.85f, 0.94f)));
            }

            if (cardVis > 0.02f) {
                drawPin(canvas, screenRect.left + sw * 0.50f, screenRect.top + sh * 0.47f, cardVis, pColor);
                if (active) {
                    drawPin(canvas, screenRect.left + sw * 0.28f, screenRect.top + sh * 0.38f, cardVis * 0.82f, pColor);
                    drawPin(canvas, screenRect.left + sw * 0.70f, screenRect.top + sh * 0.53f, cardVis * 0.82f, pColor);
                }
                drawMiniPlaceCard(canvas, cardVis, pColor, active && searchSource == Provider.AMAP);
            }

            // Touch dot choreography
            if (t >= 0.05f && t < 0.22f) {
                float a = Math.min(ease(range(t, 0.05f, 0.11f)), 1f - ease(range(t, 0.17f, 0.22f)));
                setTouch(touch, bar.centerX(), bar.centerY() + screen.dpF(4f), a, ease(range(t, 0.09f, 0.17f)));
            } else if (active && suggestionsOn && t >= 0.30f && t < 0.43f) {
                float a = Math.min(ease(range(t, 0.30f, 0.35f)), 1f - ease(range(t, 0.39f, 0.43f)));
                setTouch(touch, bar.centerX(), bar.bottom + screen.dpF(14f), a, ease(range(t, 0.33f, 0.39f)));
            }
        }

        private void drawRoutesScene(Canvas canvas, float[] touch) {
            boolean active = routesOn && routeSource != null;
            boolean hasNav = active && !navModes.isEmpty();

            drawUrbanBackdrop(canvas, mapOn ? mapSource : null, 1f);

            float sw = screenRect.width();
            float sh = screenRect.height();
            int rColor = active ? screen.providerColor(routeSource) : screen.providerColor(null);

            // Route spline A -> B
            float ax = screenRect.left + sw * 0.22f;
            float ay = screenRect.top + sh * 0.68f;
            float bx = screenRect.left + sw * 0.74f;
            float by = screenRect.top + sh * 0.32f;

            routePath.reset();
            routePath.moveTo(ax, ay);
            routePath.cubicTo(screenRect.left + sw * 0.30f, screenRect.top + sh * 0.42f,
                    screenRect.left + sw * 0.56f, screenRect.top + sh * 0.56f, bx, by);
            pathMeasure.setPath(routePath, false);
            float len = pathMeasure.getLength();

            if (!active) {
                routePaint.setColor(ExpressiveScreen.withAlpha(screen.providerColor(null), 175));
                routePaint.setStrokeWidth(screen.dpF(2.5f));
                routePaint.setPathEffect(googleRouteDash);
                canvas.drawPath(routePath, routePaint);
                routePaint.setPathEffect(null);
            } else {
                float drawFrac = t >= 0.34f ? 1f : clamp01(range(t, 0.10f, 0.34f));
                routeSeg.reset();
                pathMeasure.getSegment(0f, len * drawFrac, routeSeg, true);
                routePaint.setColor(rColor);
                routePaint.setStrokeWidth(screen.dpF(3.8f));
                canvas.drawPath(routeSeg, routePaint);
            }

            // Endpoints
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(ax, ay, screen.dpF(4f), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(screen.dpF(2f));
            paint.setColor(rColor);
            canvas.drawCircle(ax, ay, screen.dpF(3.3f), paint);
            drawPin(canvas, bx, by, 0.85f, rColor);

            // Live turn-by-turn navigation phase (0.52..0.94) when navigation is enabled
            float navPhase = hasNav ? Math.min(ease(range(t, 0.52f, 0.60f)), 1f - ease(range(t, 0.88f, 0.95f))) : 0f;
            if (navPhase > 0.02f) {
                RectF banner = new RectF(
                        screenRect.left + screen.dpF(6f),
                        screenRect.top + screen.dpF(11f),
                        screenRect.right - screen.dpF(6f),
                        screenRect.top + screen.dpF(35f));
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(ExpressiveScreen.withAlpha(rColor, Math.round(240 * navPhase)));
                canvas.drawRoundRect(banner, screen.dpF(8f), screen.dpF(8f), paint);

                labelPaint.setColor(Color.WHITE);
                labelPaint.setTextSize(screen.dpF(8.5f));
                Paint.FontMetrics fm = labelPaint.getFontMetrics();
                canvas.drawText("↱ 200 m · " + shortProvider(routeSource),
                        banner.left + screen.dpF(9f),
                        banner.centerY() - (fm.ascent + fm.descent) / 2f, labelPaint);

                float travel = range(t, 0.52f, 0.90f);
                pathMeasure.getPosTan(len * (0.14f + 0.74f * travel), pos, tan);
                float deg = (float) Math.toDegrees(Math.atan2(tan[1], tan[0]));
                canvas.save();
                canvas.translate(pos[0], pos[1]);
                canvas.rotate(deg);
                paint.setColor(Color.WHITE);
                canvas.drawCircle(0, 0, screen.dpF(6.8f), paint);
                paint.setColor(rColor);
                navArrow.reset();
                navArrow.moveTo(screen.dpF(4f), 0);
                navArrow.lineTo(screen.dpF(-3.2f), screen.dpF(-3.2f));
                navArrow.lineTo(screen.dpF(-1.6f), 0);
                navArrow.lineTo(screen.dpF(-3.2f), screen.dpF(3.2f));
                navArrow.close();
                canvas.drawPath(navArrow, paint);
                canvas.restore();
            } else {
                RectF header = new RectF(
                        screenRect.left + screen.dpF(6f),
                        screenRect.top + screen.dpF(11f),
                        screenRect.right - screen.dpF(6f),
                        screenRect.top + screen.dpF(35f));
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(screen.dark ? 0xEE22282A : 0xF5FFFFFF);
                canvas.drawRoundRect(header, screen.dpF(8f), screen.dpF(8f), paint);

                labelPaint.setColor(rColor);
                labelPaint.setTextSize(screen.dpF(8.2f));
                String title = active
                        ? shortProvider(routeSource) + (routeSource == Provider.OSM ? " · 驾/步" : " · 驾/步/公")
                        : "Google";
                Paint.FontMetrics fm = labelPaint.getFontMetrics();
                canvas.drawText(title, header.left + screen.dpF(9f),
                        header.centerY() - (fm.ascent + fm.descent) / 2f, labelPaint);
            }

            // Bottom route preview sheet
            float closeFade = 1f - ease(range(t, 0.88f, 0.96f));
            float sheetVis = (t >= 0.26f && navPhase < 0.5f)
                    ? Math.min(ease(range(t, 0.26f, 0.36f)), Math.min(closeFade, 1f - navPhase * 2f)) : 0f;
            if (sheetVis > 0.02f) {
                float shH = screen.dpF(34f);
                float topY = screenRect.bottom - shH * sheetVis;
                RectF sheet = new RectF(screenRect.left, topY, screenRect.right, screenRect.bottom + screen.dpF(6f));
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(screen.dark ? 0xF222282A : 0xFAFFFFFF);
                canvas.drawRoundRect(sheet, screen.dpF(11f), screen.dpF(11f), paint);

                RectF startPill = new RectF(sheet.right - screen.dpF(42f), topY + screen.dpF(8f),
                        sheet.right - screen.dpF(8f), topY + screen.dpF(24f));
                paint.setColor(hasNav ? rColor : ExpressiveScreen.withAlpha(rColor, 55));
                canvas.drawRoundRect(startPill, screen.dpF(8f), screen.dpF(8f), paint);

                paint.setColor(ExpressiveScreen.withAlpha(screen.fg, 150));
                canvas.drawRoundRect(sheet.left + screen.dpF(10f), topY + screen.dpF(12f),
                        sheet.left + screen.dpF(46f), topY + screen.dpF(18f),
                        screen.dpF(3f), screen.dpF(3f), paint);

                if (hasNav && t >= 0.42f && t < 0.54f) {
                    float a = Math.min(ease(range(t, 0.42f, 0.46f)), 1f - ease(range(t, 0.50f, 0.54f)));
                    setTouch(touch, startPill.centerX(), startPill.centerY() + screen.dpF(3f),
                            a, ease(range(t, 0.45f, 0.50f)));
                }
            }

            if (t >= 0.04f && t < 0.17f) {
                float a = Math.min(ease(range(t, 0.04f, 0.09f)), 1f - ease(range(t, 0.13f, 0.17f)));
                setTouch(touch, screenRect.centerX(), screenRect.top + screen.dpF(23f),
                        a, ease(range(t, 0.06f, 0.13f)));
            }
        }

        private void drawMapScene(Canvas canvas, float[] touch) {
            boolean active = mapOn && mapSource != null;
            float zoom = 1f;
            if (active && t >= 0.44f && t < 0.94f) {
                float zIn = ease(range(t, 0.44f, 0.56f));
                float zOut = 1f - ease(range(t, 0.85f, 0.94f));
                zoom = 1f + 0.18f * Math.min(zIn, zOut);
            }

            drawUrbanBackdrop(canvas, active ? mapSource : null, zoom);

            float sw = screenRect.width();
            float sh = screenRect.height();
            int mColor = active ? screen.providerColor(mapSource) : screen.providerColor(null);

            String tag = active ? shortProvider(mapSource)
                    + (mapSource == Provider.OSM ? " 7–22" : " 12–22") : "Google";
            drawCornerTag(canvas, tag, mColor);

            // Map POI markers ("在地图上显示搜索来源的地点")
            if (active && markerSource != null && t >= 0.46f && t < 0.93f) {
                int poiColor = screen.providerColor(markerSource);
                float pop = Math.min(ease(range(t, 0.46f, 0.56f)), 1f - ease(range(t, 0.85f, 0.93f)));
                float[][] pts = {{0.28f, 0.36f}, {0.56f, 0.44f}, {0.36f, 0.60f}, {0.68f, 0.28f}};
                for (float[] pt : pts) {
                    drawPin(canvas, screenRect.left + sw * pt[0], screenRect.top + sh * pt[1], pop * 0.84f, poiColor);
                }

                if (t >= 0.56f && t < 0.68f) {
                    float a = Math.min(ease(range(t, 0.56f, 0.60f)), 1f - ease(range(t, 0.64f, 0.68f)));
                    setTouch(touch, screenRect.left + sw * 0.56f, screenRect.top + sh * 0.45f,
                            a, ease(range(t, 0.58f, 0.64f)));
                }
                if (t >= 0.64f && t < 0.92f) {
                    float cardVis = Math.min(ease(range(t, 0.64f, 0.72f)), 1f - ease(range(t, 0.84f, 0.92f)));
                    drawMiniPlaceCard(canvas, cardVis, poiColor, markerSource == Provider.AMAP);
                }
            }

            // Initial pan touch gesture on viewport
            if (t >= 0.06f && t < 0.28f) {
                float a = Math.min(ease(range(t, 0.06f, 0.12f)), 1f - ease(range(t, 0.22f, 0.28f)));
                float drag = ease(range(t, 0.08f, 0.24f));
                float tx = screenRect.left + sw * (0.60f - 0.20f * drag);
                float ty = screenRect.top + sh * (0.58f - 0.12f * drag);
                setTouch(touch, tx, ty, a, 0.7f);
            }
        }

        private void drawMiniPlaceCard(Canvas canvas, float progress, int accentColor, boolean withPhotos) {
            float cardH = screen.dpF(withPhotos ? 58f : 44f);
            float topY = screenRect.bottom - cardH * progress;
            RectF sheet = new RectF(screenRect.left, topY, screenRect.right, screenRect.bottom + screen.dpF(8f));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(screen.dark ? 0xF422282A : 0xFAFFFFFF);
            canvas.drawRoundRect(sheet, screen.dpF(12f), screen.dpF(12f), paint);

            paint.setColor(ExpressiveScreen.withAlpha(screen.fg, 55));
            canvas.drawRoundRect(sheet.centerX() - screen.dpF(10f), topY + screen.dpF(4.5f),
                    sheet.centerX() + screen.dpF(10f), topY + screen.dpF(6.5f),
                    screen.dpF(1f), screen.dpF(1f), paint);

            paint.setColor(ExpressiveScreen.withAlpha(screen.fg, 185));
            canvas.drawRoundRect(sheet.left + screen.dpF(10f), topY + screen.dpF(11f),
                    sheet.left + screen.dpF(58f), topY + screen.dpF(16.5f),
                    screen.dpF(2.5f), screen.dpF(2.5f), paint);

            paint.setColor(accentColor);
            canvas.drawRoundRect(sheet.left + screen.dpF(10f), topY + screen.dpF(22f),
                    sheet.left + screen.dpF(38f), topY + screen.dpF(32f),
                    screen.dpF(5f), screen.dpF(5f), paint);
            paint.setColor(ExpressiveScreen.withAlpha(accentColor, 48));
            canvas.drawRoundRect(sheet.left + screen.dpF(42f), topY + screen.dpF(22f),
                    sheet.left + screen.dpF(68f), topY + screen.dpF(32f),
                    screen.dpF(5f), screen.dpF(5f), paint);

            if (withPhotos) {
                paint.setColor(ExpressiveScreen.withAlpha(accentColor, 65));
                canvas.drawRoundRect(sheet.left + screen.dpF(10f), topY + screen.dpF(37f),
                        sheet.left + screen.dpF(48f), topY + screen.dpF(51f),
                        screen.dpF(4f), screen.dpF(4f), paint);
                canvas.drawRoundRect(sheet.left + screen.dpF(52f), topY + screen.dpF(37f),
                        sheet.left + screen.dpF(90f), topY + screen.dpF(51f),
                        screen.dpF(4f), screen.dpF(4f), paint);
            }
        }

        private void drawCornerTag(Canvas canvas, String text, int fgColor) {
            labelPaint.setTextSize(screen.dpF(8f));
            float tw = labelPaint.measureText(text);
            float padH = screen.dpF(6f);
            float pillW = tw + padH * 2f;
            float pillH = screen.dpF(16f);
            RectF pill = new RectF(
                    screenRect.right - screen.dpF(6f) - pillW,
                    screenRect.top + screen.dpF(12f),
                    screenRect.right - screen.dpF(6f),
                    screenRect.top + screen.dpF(12f) + pillH);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(screen.dark ? 0xEE22282A : 0xF2FFFFFF);
            canvas.drawRoundRect(pill, pillH / 2f, pillH / 2f, paint);

            labelPaint.setColor(fgColor);
            Paint.FontMetrics fm = labelPaint.getFontMetrics();
            canvas.drawText(text, pill.left + padH,
                    pill.centerY() - (fm.ascent + fm.descent) / 2f, labelPaint);
        }

        private void drawPin(Canvas canvas, float x, float y, float scale, int color) {
            if (scale <= 0.02f) return;
            canvas.save();
            canvas.translate(x, y);
            canvas.scale(scale, scale);
            float r = screen.dpF(5.2f);
            pinPath.reset();
            pinPath.moveTo(0, 0);
            pinPath.cubicTo(-r * 0.9f, -r * 1.1f, -r, -r * 2.25f, 0, -r * 2.25f);
            pinPath.cubicTo(r, -r * 2.25f, r * 0.9f, -r * 1.1f, 0, 0);
            pinPath.close();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            canvas.drawPath(pinPath, paint);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(0, -r * 1.42f, r * 0.36f, paint);
            canvas.restore();
        }

        private void drawTouchDot(Canvas canvas, float x, float y, float alpha, float press) {
            float touchR = screen.dpF(10.5f) * (0.88f + 0.12f * press);
            int dotColor = ExpressiveScreen.blend(0xFF1B6EF3, screen.accent, 0.35f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ExpressiveScreen.withAlpha(dotColor, Math.round(68 * alpha)));
            canvas.drawCircle(x, y, touchR + screen.dpF(4f), paint);
            paint.setColor(ExpressiveScreen.withAlpha(dotColor, Math.round(242 * alpha)));
            canvas.drawCircle(x, y, touchR, paint);
        }

        private void setTouch(float[] out, float x, float y, float alpha, float press) {
            out[0] = x;
            out[1] = y;
            out[2] = alpha;
            out[3] = press;
        }
    }
}

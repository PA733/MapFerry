package cn.mapsbridge.ui;

import android.animation.LayoutTransition;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.app.Application;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.TextView;
import android.widget.Toast;

import cn.mapsbridge.R;
import cn.mapsbridge.ipc.SourceAccess;
import cn.mapsbridge.ui.MapsPhoneIllustrationView.Scene;
import cn.mapsbridge.ui.SearchSettings.Engine;
import dev.mapsbridge.core.Place;
import dev.mapsbridge.core.PlaceSearch;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.SearchException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SearchActivity extends ExpressiveScreen {
    private static final Provider[] ROLE_CHOICES = {Provider.SAMPLE, Provider.AMAP, Provider.BAIDU, Provider.OSM};
    private static final String MAPS_PKG = "com.google.android.apps.maps";

    private MapsPhoneIllustrationView illustration;
    private View basemapRestartBanner;

    // Group 1: Place Search
    private LinearLayout searchGroup;
    private ImageView searchBadge;
    private View searchLeftAction;
    private TextView defaultSourceSummary;
    private M3Switch providerSearch;
    private View nearbyRow;
    private M3Switch preferNearby;
    private View suggestionsRow;
    private M3Switch providerSuggestions;

    // Group 2: Route Planning & Navigation
    private LinearLayout routesGroup;
    private ImageView routesBadge;
    private View routesLeftAction;
    private TextView routeSourceText;
    private TextView routesHintText;
    private M3Switch providerRoutes;
    private View drivingNavRow;
    private TextView drivingHintText;
    private M3Switch drivingNavigation;
    private View walkingNavRow;
    private M3Switch walkingNavigation;
    private View transitNavRow;
    private M3Switch transitNavigation;

    // Group 3: Map Display & Map Places
    private LinearLayout mapGroup;
    private ImageView mapBadge;
    private View mapLeftAction;
    private TextView mapSourceText;
    private TextView basemapHintText;
    private M3Switch providerBasemap;
    private View mapPlacesRow;
    private TextView mapPlacesHintText;
    private M3Switch mapPlaces;
    private View osmCreditRow;
    private TextView osmServicesText;

    // Section 2: Default Place Source Profile
    private TextView profileHeaderView;
    private LinearLayout profileGroup;
    private final TextView[] providerChips = new TextView[4];
    private static final Provider[] CHIP_ORDER = {Provider.AMAP, Provider.BAIDU, Provider.OSM, Provider.SAMPLE};
    private ChangeImpactView changeImpact;
    private TextView providerModeHint;

    private LinearLayout cityCard;
    private EditText city;
    private LinearLayout keyCard;
    private TextView keyLabel;
    private EditText key;
    private TextView keyErrorView;
    private LinearLayout signingKeyCard;
    private EditText signingKey;

    private LinearLayout savedKeyRow;
    private TextView savedKeyStatusText;
    private TextView changeCredentialsChip;
    private View profileActionsWrap;
    private Button saveSourceBtn;
    private TextView forgetSourceBtn;

    // Section 3: Place Search Test
    private LinearLayout testGroup;
    private LinearLayout keywordCard;
    private TextView testSourceBadge;
    private EditText keyword;
    private TextView keywordErrorView;
    private Button submitSearchBtn;

    private LinearLayout testStatusCard;
    private ProgressBar searchProgress;
    private TextView statusText;
    private LinearLayout alignImageryCard;
    private M3Switch alignPinToImagery;
    private LinearLayout resultsGroup;

    private SearchSession session;
    private boolean suppressFieldWatch;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        SourceAccess.grantToMaps(this);

        session = (SearchSession) getLastNonConfigurationInstance();
        if (session == null) {
            session = new SearchSession(getApplication());
            if (saved != null) session.restoredCity = saved.getString("city");
        }
        session.screen = this;

        scaffold();
        LayoutTransition lt = new LayoutTransition();
        lt.enableTransitionType(LayoutTransition.CHANGING);
        lt.setDuration(220);
        page.setLayoutTransition(lt);

        largeTitle(getString(R.string.search_title));
        pageSubtitle(getString(R.string.engines_subtitle));

        // 1. Pixel Settings Animated Phone Storyboard Illustration
        illustration = new MapsPhoneIllustrationView(this);
        if (saved != null && saved.getString("scene") != null) {
            try {
                session.scene = Scene.valueOf(saved.getString("scene"));
            } catch (IllegalArgumentException ignored) {
                session.scene = Scene.SEARCH;
            }
            illustration.setScene(session.scene, false);
        }
        page.addView(illustration, new LinearLayout.LayoutParams(-1, -2));

        basemapRestartBanner = buildBasemapRestartBanner();
        basemapRestartBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams bannerLp = new LinearLayout.LayoutParams(-1, -2);
        bannerLp.topMargin = dp(12);
        page.addView(basemapRestartBanner, bannerLp);

        // 2. Capabilities & Sources Section (3 Segmented Card Groups)
        sectionHeader(R.string.capabilities_section);
        buildSearchCapabilityGroup();
        buildRoutesCapabilityGroup();
        buildMapCapabilityGroup();

        // 3. Default Source & Credentials Section
        profileHeaderView = sectionHeader(R.string.profile_title);
        buildProfileSection();

        // 4. Place Search Test Section ("地点搜索测试")
        sectionHeader(R.string.test_search_title);
        buildTestSearchSection();

        // Restore state
        Provider initialProvider;
        if (saved != null && saved.getString("source_name") != null) {
            initialProvider = parseProvider(saved.getString("source_name"), Provider.AMAP);
        } else if (session.provider != null) {
            initialProvider = session.provider;
        } else if (session.defaultProvider != null) {
            initialProvider = session.defaultProvider;
        } else {
            initialProvider = Provider.AMAP;
        }

        suppressFieldWatch = true;
        city.setText(saved == null ? "" : saved.getString("city", ""));
        keyword.setText(saved == null ? getString(R.string.search_default_query) : saved.getString("query", ""));
        if (saved != null) {
            alignPinToImagery.setCheckedSilent(saved.getBoolean("align_imagery", false), false);
        }
        suppressFieldWatch = false;

        selectEditingProvider(initialProvider);

        suppressFieldWatch = true;
        if (!session.keyAtRotation.isEmpty()) {
            key.setText(session.keyAtRotation);
            session.keyAtRotation = "";
        }
        if (!session.signingKeyAtRotation.isEmpty()) {
            signingKey.setText(session.signingKeyAtRotation);
            session.signingKeyAtRotation = "";
        }
        suppressFieldWatch = false;

        if (session.applyProfileOnAttach) showStoredProfile();
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        showPreferences(null);
    }

    private View buildBasemapRestartBanner() {
        LinearLayout banner = column();
        banner.setBackground(shape(card, 24f));
        banner.setPadding(dp(16), dp(16), dp(16), dp(16));

        LinearLayout topRow = row();
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_restart_hint);
        icon.setImageTintList(ColorStateList.valueOf(onSecondaryContainer));
        icon.setBackground(shape(secondaryContainer, 12f));
        icon.setPadding(dp(8), dp(8), dp(8), dp(8));
        topRow.addView(icon, dp(40), dp(40));

        TextView desc = text(getString(R.string.basemap_restart_notice), 13.5f, fg);
        desc.setLineSpacing(0f, 1.18f);
        desc.setPadding(dp(14), 0, 0, 0);
        weight(topRow, desc);
        banner.addView(topRow);

        Intent mapsLaunch = getPackageManager().getLaunchIntentForPackage(MAPS_PKG);
        if (mapsLaunch != null) {
            LinearLayout actions = row();
            actions.setGravity(Gravity.END);
            actions.setPadding(0, dp(10), 0, 0);
            TextView openChip = mediumText(getString(R.string.open_google_maps), 13.5f, onSecondaryContainer);
            openChip.setBackground(rippleBg(shape(secondaryContainer, 18f)));
            openChip.setPadding(dp(14), dp(8), dp(14), dp(8));
            openChip.setClickable(true);
            openChip.setFocusable(true);
            openChip.setOnClickListener(v -> {
                try {
                    startActivity(mapsLaunch);
                } catch (RuntimeException ignored) { }
            });
            actions.addView(openChip);
            banner.addView(actions);
        }
        return banner;
    }

    private void buildSearchCapabilityGroup() {
        searchGroup = cardGroup();

        // Split primary row: Left scrolls to default source editor; Right toggles Place Search
        searchBadge = squircleBadge(R.drawable.ic_search_pin, false);
        defaultSourceSummary = mediumText("", 13f, accent);
        providerSearch = new M3Switch(false);
        providerSearch.setContentDescription(getString(R.string.provider_search));

        LinearLayout headerCard = buildSplitHeaderCard(
                searchBadge,
                R.string.provider_search,
                defaultSourceSummary,
                text(getString(R.string.provider_search_help), 13f, muted),
                providerSearch,
                this::scrollToProfileEditor);
        searchLeftAction = headerCard.getChildAt(0);
        addGroupItem(searchGroup, headerCard);

        preferNearby = new M3Switch(false);
        nearbyRow = buildSubSwitchCard(
                R.string.search_prefer_nearby,
                text(getString(R.string.search_nearby_help), 13f, muted),
                preferNearby);
        addGroupItem(searchGroup, nearbyRow);

        providerSuggestions = new M3Switch(false);
        suggestionsRow = buildSubSwitchCard(
                R.string.search_provider_suggestions,
                text(getString(R.string.search_provider_suggestions_help), 13f, muted),
                providerSuggestions);
        addGroupItem(searchGroup, suggestionsRow);

        refreshGroupShapes(searchGroup);
        page.addView(searchGroup);
    }

    private void buildRoutesCapabilityGroup() {
        routesGroup = cardGroup();
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(-1, -2);
        groupLp.topMargin = dp(12);

        routesBadge = squircleBadge(R.drawable.ic_route, false);
        routeSourceText = mediumText("", 13f, accent);
        routesHintText = text("", 13f, muted);
        providerRoutes = new M3Switch(false);
        providerRoutes.setContentDescription(getString(R.string.provider_routes));

        LinearLayout headerCard = buildSplitHeaderCard(
                routesBadge,
                R.string.provider_routes,
                routeSourceText,
                routesHintText,
                providerRoutes,
                () -> pickRoleSource(Engine.ROUTES));
        routesLeftAction = headerCard.getChildAt(0);
        addGroupItem(routesGroup, headerCard);

        drivingNavigation = new M3Switch(false);
        drivingHintText = text(getString(R.string.driving_navigation_help), 13f, muted);
        drivingNavRow = buildSubSwitchCard(R.string.driving_navigation, drivingHintText, drivingNavigation);
        addGroupItem(routesGroup, drivingNavRow);

        walkingNavigation = new M3Switch(false);
        walkingNavRow = buildSubSwitchCard(R.string.walking_navigation, null, walkingNavigation);
        addGroupItem(routesGroup, walkingNavRow);

        transitNavigation = new M3Switch(false);
        transitNavRow = buildSubSwitchCard(
                R.string.transit_navigation,
                text(getString(R.string.navigation_location_help), 13f, muted),
                transitNavigation);
        addGroupItem(routesGroup, transitNavRow);

        refreshGroupShapes(routesGroup);
        page.addView(routesGroup, groupLp);
    }

    private void buildMapCapabilityGroup() {
        mapGroup = cardGroup();
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(-1, -2);
        groupLp.topMargin = dp(12);

        mapBadge = squircleBadge(R.drawable.ic_map_layers, false);
        mapSourceText = mediumText("", 13f, accent);
        basemapHintText = text("", 13f, muted);
        providerBasemap = new M3Switch(false);
        providerBasemap.setContentDescription(getString(R.string.provider_basemap));

        LinearLayout headerCard = buildSplitHeaderCard(
                mapBadge,
                R.string.provider_basemap,
                mapSourceText,
                basemapHintText,
                providerBasemap,
                () -> pickRoleSource(Engine.BASEMAP));
        mapLeftAction = headerCard.getChildAt(0);
        addGroupItem(mapGroup, headerCard);

        mapPlaces = new M3Switch(false);
        mapPlacesHintText = text("", 13f, muted);
        mapPlacesRow = buildSubSwitchCard(R.string.map_places, mapPlacesHintText, mapPlaces);
        addGroupItem(mapGroup, mapPlacesRow);

        // Contextual OpenStreetMap attribution segment inside Map/Capabilities group
        LinearLayout creditCard = column();
        creditCard.setPadding(dp(18), dp(14), dp(18), dp(16));
        creditCard.addView(mediumText(getString(R.string.search_osm), 14f, accent));
        osmServicesText = text("", 13f, muted);
        osmServicesText.setLineSpacing(0f, 1.18f);
        osmServicesText.setPadding(0, dp(4), 0, dp(10));
        creditCard.addView(osmServicesText);

        LinearLayout linkRow1 = row();
        linkRow1.addView(buildExternalLinkChip(R.string.osm_link_copyright, "https://www.openstreetmap.org/copyright"));
        creditCard.addView(linkRow1);

        LinearLayout linkRow2 = row();
        linkRow2.setPadding(0, dp(8), 0, 0);
        linkRow2.addView(buildExternalLinkChip(R.string.osm_link_openmaptiles, "https://openmaptiles.org/"));
        View gap = new View(this);
        linkRow2.addView(gap, dp(8), dp(1));
        linkRow2.addView(buildExternalLinkChip(R.string.osm_link_fixmap, "https://www.openstreetmap.org/fixthemap"));
        creditCard.addView(linkRow2);

        osmCreditRow = creditCard;
        addGroupItem(mapGroup, osmCreditRow);

        refreshGroupShapes(mapGroup);
        page.addView(mapGroup, groupLp);
    }

    /**
     * Pixel Settings Split-Action Header Card:
     * Left tap zone (icon badge + title + source subtitle + description + chevron) | vertical divider | M3Switch.
     */
    private LinearLayout buildSplitHeaderCard(ImageView badge, int titleRes, TextView sourceLine,
                                              TextView helpLine, M3Switch toggle, Runnable onLeftClick) {
        LinearLayout cardRow = row();
        cardRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout leftZone = row();
        leftZone.setClickable(true);
        leftZone.setFocusable(true);
        leftZone.setGravity(Gravity.CENTER_VERTICAL);
        leftZone.setPadding(dp(16), dp(16), dp(10), dp(16));
        leftZone.setBackground(rippleBg(shape(Color.TRANSPARENT, 18f)));
        leftZone.setOnClickListener(v -> onLeftClick.run());

        leftZone.addView(badge, dp(44), dp(44));

        LinearLayout textCol = column();
        textCol.setPadding(dp(14), 0, dp(6), 0);
        textCol.addView(mediumText(getString(titleRes), 16.5f, fg));

        sourceLine.setPadding(0, dp(2), 0, 0);
        textCol.addView(sourceLine);

        helpLine.setLineSpacing(0f, 1.16f);
        helpLine.setPadding(0, dp(4), 0, 0);
        textCol.addView(helpLine);
        weight(leftZone, textCol);

        leftZone.addView(chevronView(), dp(22), dp(22));
        weight(cardRow, leftZone);

        View divider = new View(this);
        divider.setBackgroundColor(outlineVariant);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(dp(1), dp(32));
        divLp.setMargins(dp(2), 0, dp(12), 0);
        cardRow.addView(divider, divLp);

        FrameLayout switchZone = new FrameLayout(this);
        switchZone.setPadding(0, dp(16), dp(16), dp(16));
        switchZone.addView(toggle, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        cardRow.addView(switchZone);

        return cardRow;
    }

    private LinearLayout buildSubSwitchCard(int titleRes, TextView subtitleView, M3Switch toggle) {
        LinearLayout r = row();
        r.setClickable(true);
        r.setFocusable(true);
        r.setMinimumHeight(dp(68));
        r.setPadding(dp(18), dp(14), dp(16), dp(14));

        LinearLayout labels = column();
        labels.setPadding(0, 0, dp(16), 0);
        labels.addView(mediumText(getString(titleRes), 15.5f, fg));
        if (subtitleView != null) {
            subtitleView.setLineSpacing(0f, 1.16f);
            subtitleView.setPadding(0, dp(3), 0, 0);
            labels.addView(subtitleView);
        }
        weight(r, labels);

        toggle.setClickable(false);
        toggle.setFocusable(false);
        r.addView(toggle);
        r.setOnClickListener(v -> {
            if (toggle.isEnabled()) toggle.toggle();
        });
        r.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Switch.class.getName());
                info.setCheckable(true);
                info.setChecked(toggle.isChecked());
                info.setEnabled(toggle.isEnabled());
            }
        });
        return r;
    }

    private void buildProfileSection() {
        profileGroup = cardGroup();

        // Segment 1: Provider Chips + Live Change-Impact Diagram
        LinearLayout selectorCard = column();
        selectorCard.setPadding(dp(18), dp(16), dp(18), dp(16));

        TextView help = text(getString(R.string.profile_help), 13.5f, muted);
        help.setLineSpacing(0f, 1.16f);
        selectorCard.addView(help);

        // 2x2 Tactile Provider Chips
        for (int rowIdx = 0; rowIdx < 2; rowIdx++) {
            LinearLayout chipRow = row();
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            rowLp.topMargin = dp(rowIdx == 0 ? 12 : 8);
            for (int colIdx = 0; colIdx < 2; colIdx++) {
                int idx = rowIdx * 2 + colIdx;
                final Provider candidate = CHIP_ORDER[idx];
                TextView chip = mediumText(providerName(candidate), 14f, fg);
                chip.setGravity(Gravity.CENTER);
                chip.setSingleLine(true);
                chip.setEllipsize(TextUtils.TruncateAt.END);
                chip.setMinimumHeight(dp(44));
                chip.setPadding(dp(10), dp(8), dp(10), dp(8));
                chip.setClickable(true);
                chip.setFocusable(true);
                chip.setOnClickListener(v -> selectEditingProvider(candidate));
                providerChips[idx] = chip;

                LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (colIdx > 0) chipLp.setMarginStart(dp(8));
                chipRow.addView(chip, chipLp);
            }
            selectorCard.addView(chipRow, rowLp);
        }

        // Animated Change-Impact Diagram
        TextView impactOverline = mediumText(getString(R.string.impact_heading), 12.5f, accent);
        impactOverline.setPadding(0, dp(16), 0, dp(8));
        selectorCard.addView(impactOverline);

        changeImpact = new ChangeImpactView(this);
        selectorCard.addView(changeImpact, new LinearLayout.LayoutParams(-1, -2));

        providerModeHint = text("", 13f, muted);
        providerModeHint.setLineSpacing(0f, 1.16f);
        providerModeHint.setPadding(0, dp(10), 0, 0);
        providerModeHint.setVisibility(View.GONE);
        selectorCard.addView(providerModeHint);

        addGroupItem(profileGroup, selectorCard);

        // Segment 2: Search City Embedded Input Card
        city = createBorderlessInput(R.string.search_city_hint, false);
        cityCard = wrapInputCard(getString(R.string.search_city), city, null, true);
        addGroupItem(profileGroup, cityCard);

        // Segment 3: API Key / AK Embedded Password Card
        keyLabel = mediumText(getString(R.string.search_amap_key), 12.5f, accent);
        key = createBorderlessInput(0, true);
        keyErrorView = text(getString(R.string.search_missing_key), 12.5f, error);
        keyErrorView.setPadding(0, dp(4), 0, 0);
        keyErrorView.setVisibility(View.GONE);
        keyCard = wrapCustomLabelInputCard(keyLabel, key, keyErrorView);
        addGroupItem(profileGroup, keyCard);

        // Segment 4: Baidu Signing Key (SK) Embedded Password Card
        signingKey = createBorderlessInput(0, true);
        signingKeyCard = wrapInputCard(getString(R.string.search_baidu_signing_key), signingKey, null, false);
        addGroupItem(profileGroup, signingKeyCard);

        // Segment 5: Saved Credentials Status Row
        savedKeyRow = row();
        savedKeyRow.setPadding(dp(18), dp(14), dp(16), dp(14));
        savedKeyStatusText = mediumText(getString(R.string.saved_key_status), 14f, accent);
        weight(savedKeyRow, savedKeyStatusText);

        changeCredentialsChip = mediumText(getString(R.string.search_change_key), 13.5f, onSecondaryContainer);
        changeCredentialsChip.setBackground(rippleBg(shape(secondaryContainer, 18f)));
        changeCredentialsChip.setPadding(dp(14), dp(8), dp(14), dp(8));
        changeCredentialsChip.setClickable(true);
        changeCredentialsChip.setFocusable(true);
        changeCredentialsChip.setOnClickListener(v -> {
            if (session.busy) return;
            session.editingKeys = !session.editingKeys;
            clearKeyFields();
            render();
            if (session.editingKeys) focusInput(key);
        });
        savedKeyRow.addView(changeCredentialsChip);
        addGroupItem(profileGroup, savedKeyRow);

        TextWatcher impactWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (suppressFieldWatch) return;
                if (!key.getText().toString().trim().isEmpty()) clearCardError(keyCard, keyErrorView, profileGroup);
                updateImpactDiagram();
            }
        };
        city.addTextChangedListener(impactWatcher);
        key.addTextChangedListener(impactWatcher);
        signingKey.addTextChangedListener(impactWatcher);

        refreshGroupShapes(profileGroup);
        page.addView(profileGroup);

        // Primary Save Button & Forget Button below profileGroup
        LinearLayout actions = column();
        actions.setGravity(Gravity.CENTER_HORIZONTAL);
        actions.setPadding(0, dp(14), 0, 0);

        saveSourceBtn = filledButton(R.string.search_save_source, 0, this::saveSource);
        actions.addView(saveSourceBtn, new LinearLayout.LayoutParams(-1, -2));

        forgetSourceBtn = mediumText("", 13.5f, error);
        forgetSourceBtn.setGravity(Gravity.CENTER);
        forgetSourceBtn.setMinimumHeight(dp(44));
        forgetSourceBtn.setPadding(dp(18), dp(10), dp(18), dp(10));
        forgetSourceBtn.setBackground(rippleBg(shape(Color.TRANSPARENT, 22f)));
        forgetSourceBtn.setClickable(true);
        forgetSourceBtn.setFocusable(true);
        LinearLayout.LayoutParams forgetLp = new LinearLayout.LayoutParams(-2, -2);
        forgetLp.topMargin = dp(4);
        forgetSourceBtn.setOnClickListener(v -> confirmForgetSource());
        actions.addView(forgetSourceBtn, forgetLp);

        profileActionsWrap = actions;
        page.addView(profileActionsWrap);
    }

    private void buildTestSearchSection() {
        testGroup = cardGroup();

        // Segment 1: Place Search Test Input Card
        keywordCard = column();
        keywordCard.setClickable(true);
        keywordCard.setFocusable(false);
        keywordCard.setPadding(dp(18), dp(16), dp(18), dp(16));

        LinearLayout headerRow = row();
        TextView kwOverline = mediumText(getString(R.string.search_keyword), 12.5f, accent);
        weight(headerRow, kwOverline);

        testSourceBadge = mediumText("", 12f, onSecondaryContainer);
        testSourceBadge.setBackground(shape(secondaryContainer, 14f));
        testSourceBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        headerRow.addView(testSourceBadge);
        keywordCard.addView(headerRow);

        LinearLayout inputRow = row();
        inputRow.setPadding(0, dp(4), 0, 0);
        keyword = createBorderlessInput(R.string.search_hint, false);
        keyword.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        keyword.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            search();
            return true;
        });
        weight(inputRow, keyword);

        ImageButton clearKw = circleIconButton(
                R.drawable.ic_close, getString(R.string.clear_input), Color.TRANSPARENT, muted,
                () -> keyword.setText(""));
        clearKw.setVisibility(View.GONE);
        inputRow.addView(clearKw, dp(36), dp(36));
        keywordCard.addView(inputRow);

        keyword.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                clearKw.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                if (!s.toString().trim().isEmpty()) {
                    clearCardError(keywordCard, keywordErrorView, testGroup);
                }
            }
        });

        keywordErrorView = text(getString(R.string.search_missing_keyword), 12.5f, error);
        keywordErrorView.setPadding(0, dp(4), 0, 0);
        keywordErrorView.setVisibility(View.GONE);
        keywordCard.addView(keywordErrorView);

        TextView testHelp = text(getString(R.string.test_search_help), 13f, muted);
        testHelp.setLineSpacing(0f, 1.16f);
        testHelp.setPadding(0, dp(8), 0, dp(12));
        keywordCard.addView(testHelp);

        submitSearchBtn = tonalButton(R.string.search_run, R.drawable.ic_search, this::search);
        keywordCard.addView(submitSearchBtn, new LinearLayout.LayoutParams(-1, -2));
        keywordCard.setOnClickListener(v -> focusInput(keyword));
        addGroupItem(testGroup, keywordCard);

        // Segment 2: Search Progress & Summary Status
        testStatusCard = column();
        testStatusCard.setPadding(dp(18), dp(14), dp(18), dp(14));
        searchProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        searchProgress.setIndeterminate(true);
        searchProgress.setIndeterminateTintList(ColorStateList.valueOf(accent));
        testStatusCard.addView(searchProgress, new LinearLayout.LayoutParams(-1, -2));

        statusText = mediumText("", 13.5f, fg);
        statusText.setLineSpacing(0f, 1.16f);
        statusText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        testStatusCard.addView(statusText);
        addGroupItem(testGroup, testStatusCard);

        // Segment 3: Align Pin to Imagery Toggle
        alignPinToImagery = new M3Switch(false);
        alignImageryCard = buildSubSwitchCard(R.string.search_align_pin_to_imagery, null, alignPinToImagery);
        addGroupItem(testGroup, alignImageryCard);

        refreshGroupShapes(testGroup);
        page.addView(testGroup);

        // Segmented Results Card Group
        resultsGroup = cardGroup();
        LinearLayout.LayoutParams resLp = new LinearLayout.LayoutParams(-1, -2);
        resLp.topMargin = dp(10);
        page.addView(resultsGroup, resLp);
    }

    private EditText createBorderlessInput(int hintRes, boolean secret) {
        EditText input = new EditText(this);
        input.setBackground(null);
        input.setSingleLine(true);
        if (hintRes != 0) input.setHint(hintRes);
        input.setHintTextColor(withAlpha(muted, 0xB0));
        input.setTextColor(fg);
        input.setTextSize(16f);
        input.setPadding(0, dp(6), 0, dp(2));
        input.setSaveEnabled(false);
        if (secret) {
            input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            input.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            input.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        } else {
            input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            input.setInputType(InputType.TYPE_CLASS_TEXT);
            input.setSelectAllOnFocus(true);
        }
        return input;
    }

    private LinearLayout wrapInputCard(String labelText, EditText input, TextView errView, boolean showClear) {
        TextView lbl = mediumText(labelText, 12.5f, accent);
        LinearLayout box = column();
        box.setClickable(true);
        box.setFocusable(false);
        box.setPadding(dp(18), dp(14), dp(18), dp(14));
        box.addView(lbl);

        if (showClear) {
            LinearLayout inputRow = row();
            weight(inputRow, input);
            ImageButton clearBtn = circleIconButton(
                    R.drawable.ic_close, getString(R.string.clear_input), Color.TRANSPARENT, muted,
                    () -> input.setText(""));
            clearBtn.setVisibility(View.GONE);
            inputRow.addView(clearBtn, dp(36), dp(36));
            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
                @Override public void afterTextChanged(Editable s) {
                    clearBtn.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                }
            });
            box.addView(inputRow);
        } else {
            box.addView(input, new LinearLayout.LayoutParams(-1, -2));
        }

        if (errView != null) box.addView(errView);
        box.setOnClickListener(v -> focusInput(input));
        return box;
    }

    private LinearLayout wrapCustomLabelInputCard(TextView labelView, EditText input, TextView errView) {
        LinearLayout box = column();
        box.setClickable(true);
        box.setFocusable(false);
        box.setPadding(dp(18), dp(14), dp(18), dp(14));
        box.addView(labelView);
        box.addView(input, new LinearLayout.LayoutParams(-1, -2));
        if (errView != null) box.addView(errView);
        box.setOnClickListener(v -> focusInput(input));
        return box;
    }

    private void focusInput(EditText input) {
        if (!input.isEnabled()) return;
        input.requestFocus();
        input.setSelection(input.getText().length());
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
    }

    private void flagCardError(LinearLayout cardView, TextView errView, LinearLayout group, EditText field) {
        cardView.setTag(R.id.tag_card_error, Boolean.TRUE);
        errView.setVisibility(View.VISIBLE);
        refreshGroupShapes(group);
        focusInput(field);
        scrollView.smoothScrollTo(0, Math.max(0, group.getTop() - dp(16)));
    }

    private void clearCardError(LinearLayout cardView, TextView errView, LinearLayout group) {
        if (Boolean.TRUE.equals(cardView.getTag(R.id.tag_card_error))) {
            cardView.setTag(R.id.tag_card_error, null);
            errView.setVisibility(View.GONE);
            refreshGroupShapes(group);
        }
    }

    private static Provider parseProvider(String name, Provider fallback) {
        for (Provider p : Provider.values()) {
            if (p.name().equals(name)) return p;
        }
        return fallback;
    }

    private void scrollToProfileEditor() {
        if (session.busy) return;
        illustration.setScene(Scene.SEARCH, true);
        scrollView.smoothScrollTo(0, Math.max(0, profileHeaderView.getTop() - dp(8)));
        if (ValueAnimator.areAnimatorsEnabled()) {
            ObjectAnimator pulse = ObjectAnimator.ofPropertyValuesHolder(profileGroup,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.016f, 1f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.016f, 1f));
            pulse.setDuration(300);
            pulse.setInterpolator(M3_EMPHASIZED);
            pulse.start();
        }
    }

    private String followLabel(SearchSettings.Engines engines) {
        return engines.search() == null ? getString(R.string.follow_search)
                : getString(R.string.follow_search_current, providerName(engines.search()));
    }

    /** Expressive Material 3 Radio Picker Dialog for Route / Map Engine. */
    private void pickRoleSource(Engine engine) {
        if (session.savingEngine || session.busy) return;
        illustration.setScene(engine == Engine.ROUTES ? Scene.ROUTES : Scene.MAP, true);
        SearchSettings.Engines engines = session.settings.engines();

        String[] labels = new String[ROLE_CHOICES.length];
        labels[0] = followLabel(engines);
        for (int i = 1; i < ROLE_CHOICES.length; i++) {
            Provider p = ROLE_CHOICES[i];
            labels[i] = p.needsKey() && !engines.saved(p)
                    ? getString(R.string.engine_setup, providerName(p)) : providerName(p);
        }
        int current = engines.follows(engine) ? 0 : Arrays.asList(ROLE_CHOICES).indexOf(engines.selected(engine));

        LinearLayout listWrap = column();
        listWrap.setPadding(dp(12), dp(12), dp(12), dp(4));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(engine == Engine.ROUTES ? R.string.route_source_title : R.string.map_source_title)
                .setView(listWrap)
                .setNegativeButton(R.string.cancel_choice, null)
                .create();

        for (int i = 0; i < labels.length; i++) {
            final int which = i;
            boolean isCurrent = (i == current);
            LinearLayout item = row();
            item.setClickable(true);
            item.setFocusable(true);
            item.setMinimumHeight(dp(52));
            item.setPadding(dp(14), dp(10), dp(14), dp(10));
            item.setBackground(rippleBg(shape(isCurrent ? secondaryContainer : Color.TRANSPARENT, 16f)));

            M3Radio radio = new M3Radio(isCurrent);
            item.addView(radio, dp(24), dp(24));

            TextView lbl = mediumText(labels[i], 15.5f, isCurrent ? onSecondaryContainer : fg);
            lbl.setPadding(dp(14), 0, 0, 0);
            weight(item, lbl);

            item.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override
                public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(RadioButton.class.getName());
                    info.setCheckable(true);
                    info.setChecked(isCurrent);
                }
            });
            item.setOnClickListener(v -> {
                dialog.dismiss();
                if (which == current) return;
                Provider selected = which == 0 ? null : ROLE_CHOICES[which];
                if (selected != null && selected.needsKey() && !engines.saved(selected)) {
                    setupRoleCredentialsDialog(engine, selected);
                } else {
                    session.select(engine, selected, null);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) lp.topMargin = dp(4);
            listWrap.addView(item, lp);
        }

        dialog.show();
        styleDialog(dialog);
    }

    private void setupRoleCredentialsDialog(Engine engine, Provider selected) {
        LinearLayout wrap = column();
        wrap.setPadding(dp(20), dp(12), dp(20), dp(4));

        LinearLayout dialogGroup = cardGroup();
        EditText apiInput = createBorderlessInput(0, true);
        TextView apiErr = text(getString(R.string.search_missing_key), 12.5f, error);
        apiErr.setPadding(0, dp(4), 0, 0);
        apiErr.setVisibility(View.GONE);
        String apiLabelText = getString(selected == Provider.BAIDU ? R.string.search_baidu_key : R.string.search_amap_key);
        LinearLayout apiBox = wrapInputCard(apiLabelText, apiInput, apiErr, false);
        addGroupItem(dialogGroup, apiBox);

        EditText skInput = createBorderlessInput(0, true);
        if (selected == Provider.BAIDU) {
            LinearLayout skBox = wrapInputCard(getString(R.string.search_baidu_signing_key), skInput, null, false);
            addGroupItem(dialogGroup, skBox);
        }
        refreshGroupShapes(dialogGroup, dark ? cardHighest : bg);
        wrap.addView(dialogGroup);

        String name = providerName(selected);
        String role = getString(engine == Engine.ROUTES ? R.string.provider_routes : R.string.provider_basemap);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.engine_key_title, role, name))
                .setMessage(getString(R.string.engine_key_role, name, role))
                .setView(wrap)
                .setPositiveButton(R.string.search_save_source, null)
                .setNegativeButton(R.string.cancel_choice, null)
                .show();
        styleDialog(dialog);

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String apiVal = apiInput.getText().toString().trim();
            if (apiVal.isEmpty()) {
                apiBox.setTag(R.id.tag_card_error, Boolean.TRUE);
                apiErr.setVisibility(View.VISIBLE);
                refreshGroupShapes(dialogGroup, dark ? cardHighest : bg);
                focusInput(apiInput);
                return;
            }
            String sk = selected == Provider.BAIDU ? skInput.getText().toString().trim() : "";
            session.select(engine, selected, new SearchSettings.Profile("", apiVal, sk));
            dialog.dismiss();
        });
    }

    private void confirmForgetSource() {
        if (session.busy || session.profile == null) return;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.search_forget_title, providerName(session.provider)))
                .setMessage(session.provider == Provider.OSM ? R.string.osm_forget_help : R.string.search_forget_help)
                .setPositiveButton(R.string.search_forget_confirm,
                        (d, w) -> session.updateProfile(SettingsAction.FORGET, null))
                .setNegativeButton(R.string.cancel_choice, null)
                .show();
        styleDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(error);
    }

    private void showRoleSummary(TextView labelView, View clickTarget, Engine engine, SearchSettings.Engines engines) {
        Provider selected = engines.selected(engine);
        String display = engines.follows(engine) ? followLabel(engines)
                : selected == null ? getString(R.string.engine_unavailable) : providerName(selected);
        labelView.setText(display);
        clickTarget.setContentDescription(getString(R.string.engine_choice_description,
                getString(engine == Engine.ROUTES ? R.string.route_source_title : R.string.map_source_title), display));
        clickTarget.setEnabled(!session.savingEngine && session.savingPreference == null);
    }

    private void showPreferences(Scene focusScene) {
        SearchSettings.Engines engines = session.settings.engines();
        Provider routes = engines.selected(Engine.ROUTES);
        Provider map = engines.selected(Engine.BASEMAP);

        // 1. Place Search Group
        bindSwitch(providerSearch, SearchSettings.Preference.SEARCH, engines,
                engines.search() != null, Scene.SEARCH);
        boolean searchChecked = providerSearch.isChecked();
        styleSquircleBadge(searchBadge, searchChecked);
        nearbyRow.setVisibility(searchChecked ? View.VISIBLE : View.GONE);
        suggestionsRow.setVisibility(searchChecked ? View.VISIBLE : View.GONE);
        bindSwitch(preferNearby, SearchSettings.Preference.NEARBY, engines, searchChecked, Scene.SEARCH);
        bindSwitch(providerSuggestions, SearchSettings.Preference.SUGGESTIONS, engines, searchChecked, Scene.SEARCH);
        refreshGroupShapes(searchGroup);

        // 2. Route Planning Group
        showRoleSummary(routeSourceText, routesLeftAction, Engine.ROUTES, engines);
        bindSwitch(providerRoutes, SearchSettings.Preference.ROUTES, engines, routes != null, Scene.ROUTES);
        boolean routesChecked = providerRoutes.isChecked();
        styleSquircleBadge(routesBadge, routesChecked);
        routesHintText.setText(routes == Provider.OSM
                ? R.string.osm_routes_help : routes == null ? R.string.engine_no_selection : R.string.provider_routes_help);

        boolean guide = routes != null && routes.supportsNavigation() && routesChecked;
        drivingNavRow.setVisibility(guide ? View.VISIBLE : View.GONE);
        walkingNavRow.setVisibility(guide ? View.VISIBLE : View.GONE);
        transitNavRow.setVisibility(guide ? View.VISIBLE : View.GONE);
        drivingHintText.setVisibility(routes == Provider.BAIDU ? View.VISIBLE : View.GONE);
        bindSwitch(drivingNavigation, SearchSettings.Preference.NAVIGATION, engines, guide, Scene.ROUTES);
        bindSwitch(walkingNavigation, SearchSettings.Preference.WALKING_NAVIGATION, engines, guide, Scene.ROUTES);
        bindSwitch(transitNavigation, SearchSettings.Preference.TRANSIT_NAVIGATION, engines, guide, Scene.ROUTES);
        refreshGroupShapes(routesGroup);

        // 3. Map Display Group
        showRoleSummary(mapSourceText, mapLeftAction, Engine.BASEMAP, engines);
        bindSwitch(providerBasemap, SearchSettings.Preference.BASEMAP, engines, map != null, Scene.MAP);
        styleSquircleBadge(mapBadge, providerBasemap.isChecked());
        basemapHintText.setText(map == Provider.OSM
                ? R.string.osm_map_help : map == null ? R.string.engine_no_selection : R.string.provider_basemap_help);

        boolean canMark = engines.basemap() && engines.searching() && engines.search().needsKey();
        bindSwitch(mapPlaces, SearchSettings.Preference.MAP_PLACES, engines, canMark, Scene.MAP);
        mapPlacesRow.setEnabled(mapPlaces.isEnabled());
        mapPlacesHintText.setText(canMark
                ? getString(map == Provider.OSM ? R.string.map_places_osm : R.string.map_places_raster,
                        providerName(engines.search()))
                : getString(mapPlaces.isChecked() ? R.string.map_places_paused : R.string.map_places_unavailable));

        List<String> credits = new ArrayList<>();
        if (engines.search() == Provider.OSM || session.provider == Provider.OSM) {
            credits.add(getString(R.string.osm_search_service));
        }
        if (routes == Provider.OSM) credits.add(getString(R.string.osm_route_service));
        if (map == Provider.OSM) credits.add(getString(R.string.osm_map_service));
        osmCreditRow.setVisibility(credits.isEmpty() ? View.GONE : View.VISIBLE);
        osmServicesText.setText(String.join("\n", credits));
        refreshGroupShapes(mapGroup);

        basemapRestartBanner.setVisibility(session.basemapTouched ? View.VISIBLE : View.GONE);
        illustration.bindState(engines, session.defaultSavedCity, focusScene);
        session.scene = illustration.scene();
        updateImpactDiagram();
    }

    private void bindSwitch(M3Switch toggle, SearchSettings.Preference preference,
                            SearchSettings.Engines engines, boolean available, Scene targetScene) {
        toggle.setOnCheckedChanged(null);
        boolean checked = session.savingPreference == preference
                ? session.requestedValue : engines.enabled(preference);
        toggle.setCheckedSilent(checked, true);
        toggle.setEnabled((available || checked) && session.savingPreference == null && !session.savingEngine);
        toggle.setOnCheckedChanged(enabled -> {
            session.scene = targetScene;
            session.savePreference(preference, enabled, targetScene);
        });
    }

    private void updateImpactDiagram() {
        if (session == null || changeImpact == null) return;
        boolean dirty = false;
        if (session.provider != null && session.provider != Provider.SAMPLE) {
            String typedCity = city.getText().toString().trim();
            String savedCity = session.profile == null ? "" : session.profile.city;
            boolean keyTyped = !key.getText().toString().trim().isEmpty()
                    || !signingKey.getText().toString().trim().isEmpty();
            dirty = session.profile == null
                    || session.editingKeys
                    || keyTyped
                    || !Objects.equals(typedCity, savedCity);
        }
        changeImpact.bindImpact(session.provider, session.settings.engines(), dirty);
    }

    private void selectEditingProvider(Provider selected) {
        if (session.busy) return;
        if (session.provider != selected) {
            clearKeyFields();
            clearCardError(keyCard, keyErrorView, profileGroup);
            session.keyAtRotation = "";
            session.signingKeyAtRotation = "";
            session.provider = selected;
            session.profile = null;
            session.editingKeys = false;
            session.places = Collections.emptyList();
            session.message = "";
            if (selected != Provider.SAMPLE) {
                session.updateProfile(SettingsAction.LOAD, null);
            } else {
                suppressFieldWatch = true;
                city.setText("");
                suppressFieldWatch = false;
                session.restoredCity = null;
                showPreferences(null);
            }
        }
        render();
    }

    private void clearKeyFields() {
        suppressFieldWatch = true;
        key.setText("");
        signingKey.setText("");
        suppressFieldWatch = false;
        clearCardError(keyCard, keyErrorView, profileGroup);
    }

    private String providerName(Provider provider) {
        return getString(switch (provider) {
            case AMAP -> R.string.search_amap;
            case BAIDU -> R.string.search_baidu;
            case OSM -> R.string.search_osm;
            case SAMPLE -> R.string.search_sample;
        });
    }

    private void showStoredProfile() {
        session.applyProfileOnAttach = false;
        session.editingKeys = false;
        clearKeyFields();
        suppressFieldWatch = true;
        if (session.restoredCity != null) {
            city.setText(session.restoredCity);
            session.restoredCity = null;
        } else if (session.profile != null) {
            city.setText(session.profile.city);
        } else {
            city.setText("");
        }
        suppressFieldWatch = false;
        render();
        showPreferences(null);
    }

    private void renderProfile() {
        Provider selected = session.provider == null ? Provider.AMAP : session.provider;
        boolean live = selected != Provider.SAMPLE;
        boolean saved = session.profile != null;
        boolean showKeys = selected.needsKey() && (!saved || session.editingKeys);

        for (int i = 0; i < CHIP_ORDER.length; i++) {
            Provider candidate = CHIP_ORDER[i];
            TextView chip = providerChips[i];
            boolean active = selected == candidate;
            String label = providerName(candidate);
            if (candidate != Provider.SAMPLE && candidate == session.defaultProvider) {
                label = getString(R.string.chip_default_badge, label);
            }
            chip.setText(label);
            chip.setEnabled(!session.busy);
            if (active) {
                chip.setTextColor(onSecondaryContainer);
                chip.setBackground(shape(secondaryContainer, 14f));
            } else {
                chip.setTextColor(muted);
                chip.setBackground(rippleBg(shape(bg, 14f)));
            }
        }

        defaultSourceSummary.setText(session.defaultProvider == null
                ? getString(R.string.search_setup_needed)
                : getString(R.string.search_default_summary, providerName(session.defaultProvider)));
        searchLeftAction.setEnabled(!session.busy);

        testSourceBadge.setText(getString(R.string.test_search_badge, providerName(selected)));

        if (selected == Provider.OSM) {
            providerModeHint.setText(R.string.osm_search_hint);
            providerModeHint.setVisibility(View.VISIBLE);
        } else if (selected == Provider.SAMPLE) {
            providerModeHint.setText(R.string.search_sample_hint);
            providerModeHint.setVisibility(View.VISIBLE);
        } else {
            providerModeHint.setVisibility(View.GONE);
        }

        cityCard.setVisibility(live ? View.VISIBLE : View.GONE);
        keyLabel.setText(selected == Provider.BAIDU ? R.string.search_baidu_key : R.string.search_amap_key);
        keyCard.setVisibility(live && showKeys ? View.VISIBLE : View.GONE);
        signingKeyCard.setVisibility(live && showKeys && selected == Provider.BAIDU ? View.VISIBLE : View.GONE);

        if (live && saved && selected.needsKey()) {
            savedKeyRow.setVisibility(View.VISIBLE);
            savedKeyStatusText.setVisibility(session.editingKeys ? View.INVISIBLE : View.VISIBLE);
            changeCredentialsChip.setEnabled(!session.busy);
            changeCredentialsChip.setText(session.editingKeys
                    ? R.string.search_use_saved_key : R.string.search_change_key);
        } else {
            savedKeyRow.setVisibility(View.GONE);
        }
        refreshGroupShapes(profileGroup);

        profileActionsWrap.setVisibility(live ? View.VISIBLE : View.GONE);
        saveSourceBtn.setEnabled(!session.busy);
        saveSourceBtn.setAlpha(session.busy ? 0.5f : 1f);
        forgetSourceBtn.setVisibility(live && saved ? View.VISIBLE : View.GONE);
        forgetSourceBtn.setEnabled(!session.busy);
        forgetSourceBtn.setText(getString(R.string.search_forget, providerName(selected)));

        updateImpactDiagram();
    }

    private SearchSettings.Profile currentProfile() {
        if (session.provider == Provider.SAMPLE) {
            return new SearchSettings.Profile(getString(R.string.search_sample_city), "", "");
        }
        String targetCity = city.getText().toString().trim();
        if (session.provider == Provider.OSM) return new SearchSettings.Profile(targetCity, "", "");
        if (session.profile != null && !session.editingKeys) {
            return new SearchSettings.Profile(targetCity, session.profile.key, session.profile.signingKey);
        }
        String apiVal = key.getText().toString().trim();
        if (apiVal.isEmpty()) {
            flagCardError(keyCard, keyErrorView, profileGroup, key);
            return null;
        }
        String sk = session.provider == Provider.BAIDU ? signingKey.getText().toString().trim() : "";
        return new SearchSettings.Profile(targetCity, apiVal, sk);
    }

    private void saveSource() {
        if (session.busy || session.provider == Provider.SAMPLE) return;
        SearchSettings.Profile profile = currentProfile();
        if (profile != null) session.updateProfile(SettingsAction.SAVE, profile);
    }

    private void search() {
        if (session.busy) return;
        String kw = keyword.getText().toString().trim();
        if (kw.isEmpty()) {
            flagCardError(keywordCard, keywordErrorView, testGroup, keyword);
            return;
        }
        SearchSettings.Profile profile = currentProfile();
        if (profile == null) return;
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(keyword.getWindowToken(), 0);
        session.search(profile.city, kw, profile.key, profile.signingKey);
    }

    private void render() {
        renderProfile();
        city.setEnabled(!session.busy);
        key.setEnabled(!session.busy);
        signingKey.setEnabled(!session.busy);
        keyword.setEnabled(!session.busy);
        submitSearchBtn.setEnabled(!session.busy);
        submitSearchBtn.setAlpha(session.busy ? 0.55f : 1f);

        boolean hasStatus = session.searching || !session.message.isEmpty();
        testStatusCard.setVisibility(hasStatus ? View.VISIBLE : View.GONE);
        searchProgress.setVisibility(session.searching ? View.VISIBLE : View.GONE);
        statusText.setText(session.message);
        statusText.setVisibility(session.message.isEmpty() ? View.GONE : View.VISIBLE);
        statusText.setPadding(0, session.searching ? dp(8) : 0, 0, 0);

        alignImageryCard.setVisibility(session.places.isEmpty() ? View.GONE : View.VISIBLE);
        refreshGroupShapes(testGroup);

        resultsGroup.removeAllViews();
        resultsGroup.setVisibility(session.places.isEmpty() ? View.GONE : View.VISIBLE);
        for (Place place : session.places) {
            addGroupItem(resultsGroup, buildPlaceResultCard(place));
        }
        if (!session.places.isEmpty()) {
            refreshGroupShapes(resultsGroup);
        }
    }

    private View buildPlaceResultCard(Place place) {
        LinearLayout r = row();
        r.setClickable(true);
        r.setFocusable(true);
        r.setMinimumHeight(dp(68));
        r.setPadding(dp(16), dp(14), dp(16), dp(14));

        r.addView(squircleBadge(R.drawable.ic_search_pin, true), dp(44), dp(44));

        LinearLayout labels = column();
        labels.setPadding(dp(14), 0, dp(10), 0);
        TextView title = mediumText(place.name, 15.5f, fg);
        labels.addView(title);

        if (!place.address.isEmpty()) {
            TextView addr = text(place.address, 13f, muted);
            addr.setLineSpacing(0f, 1.15f);
            addr.setPadding(0, dp(2), 0, 0);
            labels.addView(addr);
        }
        weight(r, labels);

        ImageView arrow = new ImageView(this);
        arrow.setImageResource(R.drawable.ic_open_in_maps);
        arrow.setImageTintList(ColorStateList.valueOf(accent));
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        r.addView(arrow, dp(20), dp(20));

        String description = place.address.isEmpty() ? place.name : place.name + "，" + place.address;
        r.setContentDescription(getString(R.string.search_open_place, description));
        r.setOnClickListener(v -> openPin(place));
        return r;
    }

    private LinearLayout buildExternalLinkChip(int labelRes, String url) {
        LinearLayout chip = row();
        chip.setClickable(true);
        chip.setFocusable(true);
        chip.setMinimumHeight(dp(36));
        chip.setPadding(dp(12), dp(6), dp(10), dp(6));
        chip.setBackground(rippleBg(shape(bg, 18f)));

        TextView lbl = mediumText(getString(labelRes), 12.5f, accent);
        lbl.setSingleLine(true);
        lbl.setEllipsize(TextUtils.TruncateAt.END);
        chip.addView(lbl);

        ImageView ext = new ImageView(this);
        ext.setImageResource(R.drawable.ic_open_in_maps);
        ext.setImageTintList(ColorStateList.valueOf(accent));
        ext.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(14), dp(14));
        icLp.setMarginStart(dp(4));
        chip.addView(ext, icLp);

        chip.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                Toast.makeText(this, R.string.link_unavailable, Toast.LENGTH_SHORT).show();
            }
        });
        return chip;
    }

    private void openPin(Place place) {
        try {
            Uri pin = Uri.parse(place.mainlandMapsPinUri(alignPinToImagery.isChecked()));
            Intent view = new Intent(Intent.ACTION_VIEW, pin);
            view.setPackage(MAPS_PKG);
            startActivity(view);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(this, R.string.search_maps_unavailable, Toast.LENGTH_LONG).show();
        } catch (IllegalArgumentException invalidPoint) {
            Toast.makeText(this, R.string.search_invalid_point, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (session.provider != null) state.putString("source_name", session.provider.name());
        state.putString("city", city.getText().toString());
        state.putString("query", keyword.getText().toString());
        state.putBoolean("align_imagery", alignPinToImagery.isChecked());
        state.putString("scene", illustration.scene().name());
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        session.keyAtRotation = key.getText().toString();
        session.signingKeyAtRotation = signingKey.getText().toString();
        return session;
    }

    @Override
    protected void onDestroy() {
        session.screen = null;
        if (!isChangingConfigurations()) session.worker.shutdownNow();
        super.onDestroy();
    }

    private enum SettingsAction { LOAD, SAVE, FORGET }

    /** Keep a request in flight across rotation, without storing a key in saved instance state. */
    private static final class SearchSession {
        // Finish an explicit preference change even if the user immediately returns to Maps.
        static final ExecutorService preferenceWrites = Executors.newSingleThreadExecutor();
        final Application app;
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        final Handler main = new Handler(Looper.getMainLooper());
        SearchActivity screen;
        final SearchSettings settings;
        Provider provider;
        Provider defaultProvider;
        String defaultSavedCity = "";
        SearchSettings.Profile profile;
        String restoredCity;
        boolean editingKeys;
        boolean applyProfileOnAttach;
        String keyAtRotation = "";
        String signingKeyAtRotation = "";
        String message = "";
        List<Place> places = Collections.emptyList();
        boolean busy;
        boolean searching;
        boolean basemapTouched;
        Scene scene = Scene.SEARCH;
        SearchSettings.Preference savingPreference;
        boolean requestedValue;
        boolean savingEngine;

        SearchSession(Application app) {
            this.app = app;
            settings = new SearchSettings(app);
            defaultProvider = settings.defaultProvider();
            refreshDefaultCityAsync();
        }

        private void refreshDefaultCityAsync() {
            preferenceWrites.execute(() -> {
                Provider active = settings.defaultProvider();
                String savedCity = readSavedCity(active);
                main.post(() -> {
                    defaultProvider = active;
                    defaultSavedCity = savedCity;
                    if (screen != null) screen.showPreferences(null);
                });
            });
        }

        private String readSavedCity(Provider source) {
            if (source == null) return "";
            try {
                SearchSettings.Profile p = settings.load(source);
                return p == null || p.city == null ? "" : p.city.trim();
            } catch (IOException unreadable) {
                return "";
            }
        }

        void select(Engine engine, Provider selected, SearchSettings.Profile firstSetup) {
            savingEngine = true;
            Scene target = engine == Engine.ROUTES ? Scene.ROUTES : Scene.MAP;
            writePreference(target, () -> {
                if (firstSetup == null) {
                    settings.select(engine, selected);
                    return;
                }
                settings.save(selected, firstSetup, engine);
                main.post(() -> {
                    if (provider != selected) return;
                    profile = firstSetup;
                    editingKeys = false;
                    if (screen != null) {
                        screen.clearKeyFields();
                        screen.render();
                    }
                });
            });
        }

        void savePreference(SearchSettings.Preference preference, boolean enabled, Scene targetScene) {
            savingPreference = preference;
            requestedValue = enabled;
            writePreference(targetScene, () -> settings.setEnabled(preference, enabled));
        }

        private interface PreferenceChange { void apply() throws IOException; }

        private void writePreference(Scene focusScene, PreferenceChange change) {
            if (screen != null) screen.showPreferences(focusScene);
            preferenceWrites.execute(() -> {
                boolean mapChanged = false;
                try {
                    SearchSettings.Engines before = settings.engines();
                    change.apply();
                    SearchSettings.Engines after = settings.engines();
                    mapChanged = before.basemap() != after.basemap()
                            || before.selected(Engine.BASEMAP) != after.selected(Engine.BASEMAP);
                    SourceAccess.notifyChanged(app, before);
                } catch (IOException failed) {
                    main.post(() -> Toast.makeText(app, R.string.search_store_error, Toast.LENGTH_LONG).show());
                }
                final boolean markBasemap = mapChanged;
                main.post(() -> {
                    if (markBasemap) basemapTouched = true;
                    savingPreference = null;
                    savingEngine = false;
                    if (screen != null) screen.showPreferences(focusScene);
                });
            });
        }

        void updateProfile(SettingsAction action, SearchSettings.Profile next) {
            Provider selected = provider;
            busy = true;
            if (screen != null) screen.render();
            preferenceWrites.execute(() -> {
                try {
                    SearchSettings.Engines before = settings.engines();
                    if (action == SettingsAction.SAVE) {
                        settings.save(selected, next, null);
                        SourceAccess.grantToMaps(app);
                    }
                    if (action == SettingsAction.FORGET) settings.forget(selected);
                    boolean mapChanged = false;
                    if (action != SettingsAction.LOAD) {
                        SearchSettings.Engines after = settings.engines();
                        mapChanged = before.basemap() != after.basemap()
                                || before.selected(Engine.BASEMAP) != after.selected(Engine.BASEMAP);
                        SourceAccess.notifyChanged(app, before);
                    }
                    SearchSettings.Profile stored = settings.load(selected);
                    Provider active = settings.defaultProvider();
                    String activeCity = readSavedCity(active);
                    final boolean markBasemap = mapChanged;
                    main.post(() -> {
                        busy = false;
                        if (markBasemap) basemapTouched = true;
                        profile = stored;
                        defaultProvider = active;
                        defaultSavedCity = activeCity;
                        if (action == SettingsAction.SAVE) {
                            message = "";
                            Toast.makeText(app, R.string.search_saved, Toast.LENGTH_SHORT).show();
                        }
                        if (action == SettingsAction.FORGET) {
                            message = "";
                            Toast.makeText(app, R.string.search_forgotten, Toast.LENGTH_SHORT).show();
                        }
                        applyProfileOnAttach = true;
                        if (screen != null) screen.showStoredProfile();
                    });
                } catch (IOException failed) {
                    String error = app.getString(action == SettingsAction.LOAD
                            ? R.string.search_load_error : R.string.search_store_error);
                    main.post(() -> {
                        busy = false;
                        restoredCity = null;
                        message = error;
                        if (screen != null) screen.render();
                    });
                }
            });
        }

        void search(String city, String keyword, String key, String signingKey) {
            Provider selected = provider;
            busy = true;
            searching = true;
            places = Collections.emptyList();
            message = app.getString(R.string.search_busy);
            if (screen != null) screen.render();
            worker.execute(() -> {
                try {
                    PlaceSearch engine = new PlaceSearch();
                    List<Place> matches = city.isEmpty() ? engine.searchMainland(selected, keyword, key, signingKey)
                            : engine.search(selected, city, keyword, key, signingKey);
                    String region = city.isEmpty() ? app.getString(R.string.search_mainland) : city;
                    String summary = matches.isEmpty() ? app.getString(R.string.search_empty, region, keyword)
                            : app.getString(R.string.search_found, region, matches.size(), keyword);
                    finish(matches, summary);
                } catch (SearchException e) {
                    finish(Collections.emptyList(), e.getMessage());
                } catch (IOException e) {
                    finish(Collections.emptyList(), app.getString(R.string.search_network_error));
                } catch (IllegalArgumentException e) {
                    finish(Collections.emptyList(), app.getString(R.string.search_invalid_input));
                }
            });
        }

        private void finish(List<Place> matches, String summary) {
            main.post(() -> {
                busy = false;
                searching = false;
                places = matches;
                message = summary;
                if (screen != null) screen.render();
            });
        }
    }
}

package cn.mapsbridge.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.method.LinkMovementMethod;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import cn.mapsbridge.R;
import cn.mapsbridge.ipc.SourceAccess;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SearchActivity extends Activity {
    private static final Provider[] SOURCES = {Provider.SAMPLE, Provider.AMAP, Provider.BAIDU, Provider.OSM};

    private Spinner source;
    private EditText city;
    private EditText keyword;
    private EditText key;
    private EditText signingKey;
    private TextView status;
    private Button submit;
    private Switch providerSearch;
    private Switch preferNearby;
    private Switch providerSuggestions;
    private Switch providerBasemap;
    private Switch mapPlaces;
    private Switch providerRoutes;
    private Switch drivingNavigation;
    private Switch walkingNavigation;
    private Switch transitNavigation;
    private CheckBox alignPinToImagery;
    private LinearLayout results;
    private SearchSession session;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        SourceAccess.grantToMaps(this);
        setContentView(R.layout.place_search);
        ScrollView page = findViewById(R.id.search_page);
        if (Build.VERSION.SDK_INT >= 30) {
            page.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets edges = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(edges.left, edges.top, edges.right, edges.bottom);
                return insets;
            });
            // The layout uses a light background behind the transparent system bars.
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(Color.TRANSPARENT);
            int appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            getWindow().getInsetsController().setSystemBarsAppearance(appearance, appearance);
            getWindow().setDecorFitsSystemWindows(false);
            page.requestApplyInsets();
        } else {
            page.setFitsSystemWindows(true);
        }

        source = findViewById(R.id.search_source);
        city = findViewById(R.id.search_city_picker);
        keyword = findViewById(R.id.search_query);
        key = findViewById(R.id.search_key);
        signingKey = findViewById(R.id.search_signing_key);
        status = findViewById(R.id.search_status);
        submit = findViewById(R.id.submit_search);
        providerSearch = findViewById(R.id.provider_search);
        preferNearby = findViewById(R.id.prefer_nearby);
        providerSuggestions = findViewById(R.id.provider_suggestions);
        providerBasemap = findViewById(R.id.provider_basemap);
        mapPlaces = findViewById(R.id.map_places);
        providerRoutes = findViewById(R.id.provider_routes);
        drivingNavigation = findViewById(R.id.driving_navigation);
        walkingNavigation = findViewById(R.id.walking_navigation);
        transitNavigation = findViewById(R.id.transit_navigation);
        alignPinToImagery = findViewById(R.id.align_pin_to_imagery);
        results = findViewById(R.id.search_results);

        session = (SearchSession) getLastNonConfigurationInstance();
        if (session == null) {
            session = new SearchSession(getApplication());
            if (saved != null) session.restoredCity = saved.getString("city");
        }
        session.screen = this;

        String[] labels = new String[SOURCES.length];
        for (int i = 0; i < SOURCES.length; i++) labels[i] = providerName(SOURCES[i]);
        ArrayAdapter<String> choices = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, labels);
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        source.setAdapter(choices);
        if (saved != null) {
            source.setSelection(saved.getInt("source"));
        } else if (session.defaultProvider != null) {
            source.setSelection(Arrays.asList(SOURCES).indexOf(session.defaultProvider));
        }
        city.setText(saved == null ? "" : saved.getString("city"));
        keyword.setText(saved == null ? getString(R.string.search_default_query) : saved.getString("query"));
        configureSource();
        key.setText(session.keyAtRotation);
        session.keyAtRotation = "";
        signingKey.setText(session.signingKeyAtRotation);
        session.signingKeyAtRotation = "";
        if (session.applyProfileOnAttach) showStoredProfile();
        source.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                configureSource();
            }

            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        findViewById(R.id.default_source_summary).setOnClickListener(v -> editProfile());
        findViewById(R.id.route_source).setOnClickListener(v -> pick(Engine.ROUTES));
        findViewById(R.id.map_source).setOnClickListener(v -> pick(Engine.BASEMAP));
        ((TextView) findViewById(R.id.osm_links)).setMovementMethod(LinkMovementMethod.getInstance());
        submit.setOnClickListener(v -> search());
        findViewById(R.id.save_source).setOnClickListener(v -> saveSource());
        findViewById(R.id.change_credentials).setOnClickListener(v -> {
            session.editingKeys = !session.editingKeys;
            clearKeyFields();
            render();
            if (session.editingKeys) key.requestFocus();
        });
        findViewById(R.id.forget_source).setOnClickListener(v -> {
            if (session.busy || session.profile == null) return;
            new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.search_forget_title, providerName(session.provider)))
                    .setMessage(session.provider == Provider.OSM ? R.string.osm_forget_help : R.string.search_forget_help)
                    .setPositiveButton(R.string.search_forget_confirm,
                            (dialog, which) -> session.updateProfile(SettingsAction.FORGET, null))
                    .setNegativeButton(R.string.cancel_choice, null).show();
        });
        keyword.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            search();
            return true;
        });
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        showPreferences();
    }

    private void editProfile() {
        if (session.busy) return;
        ScrollView page = findViewById(R.id.search_page);
        page.scrollTo(0, findViewById(R.id.profile_card).getTop());
        source.performClick();
    }

    private String followLabel(SearchSettings.Engines engines) {
        return engines.search() == null ? getString(R.string.follow_search)
                : getString(R.string.follow_search_current, providerName(engines.search()));
    }

    private void pick(Engine engine) {
        if (session.savingEngine || session.busy) return;
        SearchSettings.Engines engines = session.settings.engines();
        String[] labels = new String[SOURCES.length];
        labels[0] = followLabel(engines);
        for (int i = 1; i < SOURCES.length; i++) {
            Provider p = SOURCES[i];
            labels[i] = p.needsKey() && !engines.saved(p)
                    ? getString(R.string.engine_setup, providerName(p)) : providerName(p);
        }
        int current = engines.follows(engine) ? 0 : Arrays.asList(SOURCES).indexOf(engines.selected(engine));
        new AlertDialog.Builder(this)
                .setTitle(engine == Engine.ROUTES ? R.string.route_source_title : R.string.map_source_title)
                .setSingleChoiceItems(labels, current, (dialog, which) -> {
                    dialog.dismiss();
                    if (which == current) return;
                    Provider selected = which == 0 ? null : SOURCES[which];
                    if (selected != null && selected.needsKey() && !engines.saved(selected)) {
                        setupEngine(engine, selected);
                    } else {
                        session.select(engine, selected, null);
                    }
                })
                .setNegativeButton(R.string.cancel_choice, null).show();
    }

    private void setupEngine(Engine engine, Provider selected) {
        View fields = getLayoutInflater().inflate(R.layout.engine_keys, null);
        int inset = Math.round(getResources().getDisplayMetrics().density * 24);
        fields.setPadding(inset, 0, inset, 0);
        showKeys(fields, selected, true);
        EditText api = fields.findViewById(R.id.search_key);
        EditText signing = fields.findViewById(R.id.search_signing_key);
        String name = providerName(selected);
        String role = getString(engine == Engine.ROUTES ? R.string.provider_routes : R.string.provider_basemap);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.engine_key_title, role, name))
                .setMessage(getString(R.string.engine_key_role, name, role))
                .setView(fields)
                .setPositiveButton(R.string.search_save_source, null)
                .setNegativeButton(R.string.cancel_choice, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (missing(api, R.string.search_missing_key)) return;
            String sk = selected == Provider.BAIDU ? signing.getText().toString().trim() : "";
            session.select(engine, selected, new SearchSettings.Profile("", api.getText().toString().trim(), sk));
            dialog.dismiss();
        });
    }

    private static void showKeys(View fields, Provider selected, boolean show) {
        int signing = selected == Provider.BAIDU && show ? View.VISIBLE : View.GONE;
        fields.findViewById(R.id.signing_key_label).setVisibility(signing);
        fields.findViewById(R.id.search_signing_key).setVisibility(signing);
        TextView label = fields.findViewById(R.id.key_label);
        label.setText(selected == Provider.BAIDU ? R.string.search_baidu_key : R.string.search_amap_key);
        label.setVisibility(show ? View.VISIBLE : View.GONE);
        fields.findViewById(R.id.search_key).setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void showChoice(int view, Engine engine, SearchSettings.Engines engines) {
        Button choice = findViewById(view);
        Provider selected = engines.selected(engine);
        choice.setText(engines.follows(engine) ? followLabel(engines)
                : selected == null ? getString(R.string.engine_unavailable) : providerName(selected));
        choice.setContentDescription(getString(R.string.engine_choice_description,
                getString(engine == Engine.ROUTES ? R.string.route_source_title : R.string.map_source_title), choice.getText()));
        choice.setEnabled(!session.savingEngine && session.savingPreference == null);
    }

    private void showPreferences() {
        SearchSettings.Engines engines = session.settings.engines();
        Provider routes = engines.selected(Engine.ROUTES), map = engines.selected(Engine.BASEMAP);
        showChoice(R.id.route_source, Engine.ROUTES, engines);
        showChoice(R.id.map_source, Engine.BASEMAP, engines);
        showPreference(providerSearch, SearchSettings.Preference.SEARCH, engines, engines.search() != null);
        findViewById(R.id.search_options).setVisibility(providerSearch.isChecked() ? View.VISIBLE : View.GONE);
        showPreference(preferNearby, SearchSettings.Preference.NEARBY, engines, providerSearch.isChecked());
        showPreference(providerSuggestions, SearchSettings.Preference.SUGGESTIONS, engines, providerSearch.isChecked());
        showPreference(providerBasemap, SearchSettings.Preference.BASEMAP, engines, map != null);
        boolean canMark = engines.basemap() && engines.searching() && engines.search().needsKey();
        showPreference(mapPlaces, SearchSettings.Preference.MAP_PLACES, engines, canMark);
        ((TextView) findViewById(R.id.map_places_hint)).setText(canMark
                ? getString(map == Provider.OSM ? R.string.map_places_osm : R.string.map_places_raster,
                        providerName(engines.search()))
                : getString(mapPlaces.isChecked() ? R.string.map_places_paused : R.string.map_places_unavailable));
        showPreference(providerRoutes, SearchSettings.Preference.ROUTES, engines, routes != null);
        boolean guide = routes != null && routes.supportsNavigation() && providerRoutes.isChecked();
        findViewById(R.id.navigation_options).setVisibility(guide ? View.VISIBLE : View.GONE);
        findViewById(R.id.driving_hint).setVisibility(routes == Provider.BAIDU ? View.VISIBLE : View.GONE);
        showPreference(drivingNavigation, SearchSettings.Preference.NAVIGATION, engines, guide);
        showPreference(walkingNavigation, SearchSettings.Preference.WALKING_NAVIGATION, engines, guide);
        showPreference(transitNavigation, SearchSettings.Preference.TRANSIT_NAVIGATION, engines, guide);
        ((TextView) findViewById(R.id.routes_hint)).setText(routes == Provider.OSM
                ? R.string.osm_routes_help : routes == null ? R.string.engine_no_selection : R.string.provider_routes_help);
        ((TextView) findViewById(R.id.basemap_hint)).setText(map == Provider.OSM
                ? R.string.osm_map_help : map == null ? R.string.engine_no_selection : R.string.provider_basemap_help);

        List<String> credits = new ArrayList<>();
        if (engines.search() == Provider.OSM || session.provider == Provider.OSM) credits.add(getString(R.string.osm_search_service));
        if (routes == Provider.OSM) credits.add(getString(R.string.osm_route_service));
        if (map == Provider.OSM) credits.add(getString(R.string.osm_map_service));
        findViewById(R.id.osm_credit).setVisibility(credits.isEmpty() ? View.GONE : View.VISIBLE);
        ((TextView) findViewById(R.id.osm_services)).setText(String.join("\n", credits));
    }

    private void showPreference(Switch toggle, SearchSettings.Preference preference,
                                SearchSettings.Engines engines, boolean available) {
        toggle.setOnCheckedChangeListener(null);
        toggle.setChecked(session.savingPreference == preference
                ? session.requestedValue : engines.enabled(preference));
        toggle.setEnabled((available || toggle.isChecked()) && session.savingPreference == null && !session.savingEngine);
        toggle.setOnCheckedChangeListener((button, enabled) -> session.savePreference(preference, enabled));
    }

    private void configureSource() {
        Provider selected = SOURCES[source.getSelectedItemPosition()];
        if (session.provider != selected) {
            clearKeyFields();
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
                session.restoredCity = null;
                showPreferences();
            }
        }
        render();
    }

    private void clearKeyFields() {
        key.setText("");
        key.setError(null);
        signingKey.setText("");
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
        if (session.restoredCity != null) {
            city.setText(session.restoredCity);
            session.restoredCity = null;
        } else if (session.profile != null) {
            city.setText(session.profile.city);
        } else {
            city.setText("");
        }
        render();
        showPreferences();
    }

    private void renderProfile() {
        Provider selected = session.provider;
        boolean live = selected != Provider.SAMPLE;
        boolean saved = session.profile != null;
        boolean showKeys = selected.needsKey() && (!saved || session.editingKeys);
        TextView summary = findViewById(R.id.default_source_summary);
        summary.setText(session.defaultProvider == null ? getString(R.string.search_setup_needed)
                : getString(R.string.search_default_summary, providerName(session.defaultProvider)));
        summary.setEnabled(!session.busy);
        findViewById(R.id.osm_hint).setVisibility(selected == Provider.OSM ? View.VISIBLE : View.GONE);
        findViewById(R.id.live_fields).setVisibility(live ? View.VISIBLE : View.GONE);
        findViewById(R.id.sample_hint).setVisibility(live ? View.GONE : View.VISIBLE);
        showKeys(findViewById(R.id.live_fields), selected, showKeys);
        Button replace = findViewById(R.id.change_credentials);
        replace.setVisibility(saved && selected.needsKey() ? View.VISIBLE : View.GONE);
        replace.setEnabled(!session.busy);
        replace.setText(session.editingKeys ? R.string.search_use_saved_key : R.string.search_change_key);
        Button forget = findViewById(R.id.forget_source);
        forget.setVisibility(saved ? View.VISIBLE : View.GONE);
        forget.setEnabled(!session.busy);
        forget.setText(getString(R.string.search_forget, providerName(selected)));
        findViewById(R.id.save_source).setEnabled(!session.busy);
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
        if (missing(key, R.string.search_missing_key)) return null;
        String sk = session.provider == Provider.BAIDU ? signingKey.getText().toString().trim() : "";
        return new SearchSettings.Profile(targetCity, key.getText().toString().trim(), sk);
    }

    private void saveSource() {
        if (session.busy || session.provider == Provider.SAMPLE) return;
        SearchSettings.Profile profile = currentProfile();
        if (profile != null) session.updateProfile(SettingsAction.SAVE, profile);
    }

    private void search() {
        if (session.busy) return;
        configureSource();
        if (missing(keyword, R.string.search_missing_keyword)) return;
        SearchSettings.Profile profile = currentProfile();
        if (profile == null) return;
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(keyword.getWindowToken(), 0);
        session.search(profile.city, keyword.getText().toString().trim(), profile.key, profile.signingKey);
    }

    private static boolean missing(EditText field, int error) {
        if (!field.getText().toString().trim().isEmpty()) return false;
        field.setError(field.getContext().getString(error));
        field.requestFocus();
        return true;
    }

    private void render() {
        renderProfile();
        source.setEnabled(!session.busy);
        city.setEnabled(!session.busy);
        key.setEnabled(!session.busy);
        signingKey.setEnabled(!session.busy);
        keyword.setEnabled(!session.busy);
        submit.setEnabled(!session.busy);
        status.setText(session.message);
        alignPinToImagery.setVisibility(session.places.isEmpty() ? View.GONE : View.VISIBLE);
        results.removeAllViews();
        for (Place place : session.places) {
            View row = LayoutInflater.from(this).inflate(android.R.layout.simple_list_item_2, results, false);
            ((TextView) row.findViewById(android.R.id.text1)).setText(place.name);
            TextView address = row.findViewById(android.R.id.text2);
            address.setText(place.address);
            address.setVisibility(place.address.isEmpty() ? View.GONE : View.VISIBLE);
            android.util.TypedValue ripple = new android.util.TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
            row.setBackgroundResource(ripple.resourceId);
            row.setMinimumHeight(Math.round(56 * getResources().getDisplayMetrics().density));
            String description = place.address.isEmpty() ? place.name : place.name + "，" + place.address;
            row.setContentDescription(getString(R.string.search_open_place, description));
            row.setFocusable(true);
            row.setOnClickListener(v -> openPin(place));
            results.addView(row);
        }
    }

    private void openPin(Place place) {
        try {
            Uri pin = Uri.parse(place.mainlandMapsPinUri(alignPinToImagery.isChecked()));
            Intent view = new Intent(Intent.ACTION_VIEW, pin);
            view.setPackage("com.google.android.apps.maps");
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
        state.putInt("source", source.getSelectedItemPosition());
        state.putString("city", city.getText().toString());
        state.putString("query", keyword.getText().toString());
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
        SearchSettings.Profile profile;
        String restoredCity;
        boolean editingKeys;
        boolean applyProfileOnAttach;
        String keyAtRotation = "";
        String signingKeyAtRotation = "";
        String message = "";
        List<Place> places = Collections.emptyList();
        boolean busy;
        SearchSettings.Preference savingPreference;
        boolean requestedValue;
        boolean savingEngine;

        SearchSession(Application app) {
            this.app = app;
            settings = new SearchSettings(app);
            defaultProvider = settings.defaultProvider();
        }

        void select(Engine engine, Provider selected, SearchSettings.Profile firstSetup) {
            savingEngine = true;
            writePreference(() -> {
                if (firstSetup == null) {
                    settings.select(engine, selected);
                    return;
                }
                settings.save(selected, firstSetup, engine);
                main.post(() -> {
                    // A profile can also be visible in the independent test form.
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

        void savePreference(SearchSettings.Preference preference, boolean enabled) {
            savingPreference = preference;
            requestedValue = enabled;
            writePreference(() -> settings.setEnabled(preference, enabled));
        }

        private interface PreferenceChange { void apply() throws IOException; }

        private void writePreference(PreferenceChange change) {
            screen.showPreferences();
            preferenceWrites.execute(() -> {
                try {
                    SearchSettings.Engines before = settings.engines();
                    change.apply();
                    SourceAccess.notifyChanged(app, before);
                } catch (IOException failed) {
                    main.post(() -> Toast.makeText(app, R.string.search_store_error, Toast.LENGTH_LONG).show());
                }
                main.post(() -> {
                    savingPreference = null;
                    savingEngine = false;
                    if (screen != null) screen.showPreferences();
                });
            });
        }

        void updateProfile(SettingsAction action, SearchSettings.Profile next) {
            Provider selected = provider;
            busy = true;
            screen.render();
            preferenceWrites.execute(() -> {
                try {
                    SearchSettings.Engines before = settings.engines();
                    if (action == SettingsAction.SAVE) {
                        settings.save(selected, next, null);
                        SourceAccess.grantToMaps(app);
                    }
                    if (action == SettingsAction.FORGET) settings.forget(selected);
                    if (action != SettingsAction.LOAD) SourceAccess.notifyChanged(app, before);
                    SearchSettings.Profile stored = settings.load(selected);
                    Provider active = settings.defaultProvider();
                    main.post(() -> {
                        busy = false;
                        profile = stored;
                        defaultProvider = active;
                        if (action == SettingsAction.SAVE) message = app.getString(R.string.search_saved);
                        if (action == SettingsAction.FORGET) message = app.getString(R.string.search_forgotten);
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
            places = Collections.emptyList();
            message = app.getString(R.string.search_busy);
            screen.render();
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
                places = matches;
                message = summary;
                if (screen != null) screen.render();
            });
        }
    }
}

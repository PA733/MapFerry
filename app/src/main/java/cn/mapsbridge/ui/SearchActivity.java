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
import dev.mapsbridge.core.Place;
import dev.mapsbridge.core.PlaceSearch;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.SearchException;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SearchActivity extends Activity {
    private static final Provider[] SOURCES = {Provider.SAMPLE, Provider.AMAP, Provider.BAIDU};

    private Spinner source;
    private EditText city;
    private EditText keyword;
    private EditText key;
    private EditText signingKey;
    private TextView status;
    private Button submit;
    private Switch preferNearby;
    private Switch providerSuggestions;
    private Switch providerBasemap;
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
        preferNearby = findViewById(R.id.prefer_nearby);
        providerSuggestions = findViewById(R.id.provider_suggestions);
        providerBasemap = findViewById(R.id.provider_basemap);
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

        String[] labels = {getString(R.string.search_sample), getString(R.string.search_amap),
                getString(R.string.search_baidu)};
        ArrayAdapter<String> choices = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, labels);
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        source.setAdapter(choices);
        if (saved != null) {
            source.setSelection(saved.getInt("source"));
        } else if (session.defaultProvider != null) {
            source.setSelection(java.util.Arrays.asList(SOURCES).indexOf(session.defaultProvider));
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
                    .setPositiveButton(R.string.search_forget_confirm,
                            (dialog, which) -> session.updateProfile(SettingsAction.FORGET, null))
                    .setNegativeButton(android.R.string.cancel, null).show();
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

    private void showPreferences() {
        showPreference(preferNearby, SearchSettings.Preference.NEARBY);
        showPreference(providerSuggestions, SearchSettings.Preference.SUGGESTIONS);
        showPreference(providerBasemap, SearchSettings.Preference.BASEMAP);
        showPreference(providerRoutes, SearchSettings.Preference.ROUTES);
        showPreference(drivingNavigation, SearchSettings.Preference.NAVIGATION);
        showPreference(walkingNavigation, SearchSettings.Preference.WALKING_NAVIGATION);
        showPreference(transitNavigation, SearchSettings.Preference.TRANSIT_NAVIGATION);
    }

    private void showPreference(Switch toggle, SearchSettings.Preference preference) {
        toggle.setOnCheckedChangeListener(null);
        toggle.setChecked(session.savingPreference == preference
                ? session.requestedValue : session.settings.isEnabled(preference));
        boolean available = preference == SearchSettings.Preference.BASEMAP
                ? session.defaultProvider != null || toggle.isChecked()
                : preference.mode == null || providerRoutes.isChecked() && session.defaultProvider != null;
        toggle.setEnabled(available && session.savingPreference == null);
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
        return getString(provider == Provider.BAIDU ? R.string.search_baidu : R.string.search_amap);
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
        boolean showKeys = !saved || session.editingKeys;
        TextView summary = findViewById(R.id.default_source_summary);
        summary.setText(session.defaultProvider == null ? getString(R.string.search_setup_needed)
                : getString(R.string.search_default_summary, providerName(session.defaultProvider)));
        findViewById(R.id.live_fields).setVisibility(live ? View.VISIBLE : View.GONE);
        findViewById(R.id.sample_hint).setVisibility(live ? View.GONE : View.VISIBLE);
        int signingVisibility = selected == Provider.BAIDU && showKeys ? View.VISIBLE : View.GONE;
        findViewById(R.id.signing_key_label).setVisibility(signingVisibility);
        signingKey.setVisibility(signingVisibility);
        ((TextView) findViewById(R.id.key_label)).setText(selected == Provider.BAIDU
                ? R.string.search_baidu_key : R.string.search_amap_key);
        findViewById(R.id.key_label).setVisibility(showKeys ? View.VISIBLE : View.GONE);
        key.setVisibility(showKeys ? View.VISIBLE : View.GONE);
        Button replace = findViewById(R.id.change_credentials);
        replace.setVisibility(saved ? View.VISIBLE : View.GONE);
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

        SearchSession(Application app) {
            this.app = app;
            settings = new SearchSettings(app);
            defaultProvider = settings.defaultProvider();
        }

        void savePreference(SearchSettings.Preference preference, boolean enabled) {
            savingPreference = preference;
            requestedValue = enabled;
            screen.showPreferences();
            preferenceWrites.execute(() -> {
                try {
                    settings.setEnabled(preference, enabled);
                    SourceAccess.notifyChanged(app);
                } catch (IOException failed) {
                    main.post(() -> Toast.makeText(app, R.string.search_store_error, Toast.LENGTH_LONG).show());
                }
                main.post(() -> {
                    savingPreference = null;
                    if (screen != null) screen.showPreferences();
                });
            });
        }

        void updateProfile(SettingsAction action, SearchSettings.Profile next) {
            Provider selected = provider;
            busy = true;
            screen.render();
            worker.execute(() -> {
                try {
                    if (action == SettingsAction.SAVE) {
                        settings.save(selected, next.city, next.key, next.signingKey);
                        SourceAccess.grantToMaps(app);
                    }
                    if (action == SettingsAction.FORGET) settings.forget(selected);
                    if (action != SettingsAction.LOAD) SourceAccess.notifyChanged(app);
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

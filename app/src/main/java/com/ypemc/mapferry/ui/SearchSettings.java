package com.ypemc.mapferry.ui;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.ProviderException;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Accessed only in the module process. One atomic file holds engine choices and encrypted profiles. */
public final class SearchSettings {
    public static final class Profile {
        public final String city;
        public final String key;
        public final String signingKey;

        Profile(String city, String key, String signingKey) {
            this.city = city;
            this.key = key;
            this.signingKey = signingKey;
        }
    }

    private static final Object LOCK = new Object();
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String ALIAS = "com.ypemc.mapferry.search.v1";
    private static final int IV_BYTES = 12;
    private final Path file;

    public SearchSettings(Context context) {
        file = context.getNoBackupFilesDir().toPath().resolve("search-profiles-v1");
    }

    /** Absence of an override preserves the original follow-search behavior on upgrade. */
    public enum Engine {
        ROUTES("routeSource"), BASEMAP("mapSource");
        private final String key;
        Engine(String key) { this.key = key; }
    }

    public static final class Engines {
        private final Properties values;
        private Engines(Properties values) { this.values = values; }

        public boolean saved(Provider source) {
            return Provider.online(source) && !values.getProperty(source.name(), "").isEmpty();
        }

        public Provider search() {
            Provider source = Provider.onlineNamed(values.getProperty("default"));
            return saved(source) ? source : null;
        }

        public boolean follows(Engine engine) { return !values.containsKey(engine.key); }

        public Provider selected(Engine engine) {
            if (follows(engine)) return search();
            Provider source = Provider.onlineNamed(values.getProperty(engine.key));
            // A missing independent profile must never silently switch the recipient.
            return source == Provider.OSM || saved(source) ? source : null;
        }

        public boolean followTrip() {
            return follows(Engine.ROUTES) && follows(Engine.BASEMAP);
        }

        boolean enabled(Preference preference) {
            if (preference == Preference.SEARCH) {
                return search() != null && "true".equals(values.getProperty(preference.key, "true"));
            }
            return "true".equals(values.getProperty(preference.key));
        }

        public boolean routes() { return enabled(Preference.ROUTES) && selected(Engine.ROUTES) != null; }
        public boolean basemap() { return enabled(Preference.BASEMAP) && selected(Engine.BASEMAP) != null; }
        public boolean searching() { return enabled(Preference.SEARCH); }
        public boolean suggestions() { return enabled(Preference.SUGGESTIONS) && searching(); }
        public Provider markers() {
            Provider source = search();
            return enabled(Preference.MAP_PLACES) && basemap() && searching() && source.needsKey() ? source : null;
        }

        public boolean allowsMarkers(Provider map, Provider places) {
            return places != null && markers() == places && selected(Engine.BASEMAP) == map;
        }

        private boolean sameProfile(Engines other, Provider source) {
            return source == null || Objects.equals(values.getProperty(source.name()), other.values.getProperty(source.name()));
        }

        /** Only compare encrypted blobs inside the module. Nothing about a credential goes over IPC. */
        public boolean sameSearch(Engines other) {
            return search() == other.search() && sameProfile(other, search()) && searching() == other.searching()
                    && suggestions() == other.suggestions() && enabled(Preference.NEARBY) == other.enabled(Preference.NEARBY);
        }

        public boolean sameRoutes(Engines other) {
            Provider source = selected(Engine.ROUTES);
            return source == other.selected(Engine.ROUTES) && routes() == other.routes()
                    && (source == Provider.OSM || sameProfile(other, source)) && navigation().equals(other.navigation());
        }

        public boolean sameMap(Engines other) {
            Provider source = selected(Engine.BASEMAP);
            return source == other.selected(Engine.BASEMAP) && basemap() == other.basemap()
                    && markers() == other.markers() && sameProfile(other, markers())
                    && (source == Provider.OSM || sameProfile(other, source))
                    && followTrip() == other.followTrip() && (!followTrip() || navigation().equals(other.navigation()));
        }

        public Set<RoutePlan.Mode> navigation() {
            EnumSet<RoutePlan.Mode> enabled = EnumSet.noneOf(RoutePlan.Mode.class);
            if (routes() && selected(Engine.ROUTES).supportsNavigation()) {
                for (Preference preference : Preference.values()) {
                    if (preference.mode != null && enabled(preference)) enabled.add(preference.mode);
                }
            }
            return enabled;
        }
    }

    public Engines engines() {
        synchronized (LOCK) {
            try {
                return new Engines(read());
            } catch (IOException unreadable) {
                return new Engines(new Properties());
            }
        }
    }

    public Provider defaultProvider() { return engines().search(); }
    public Provider routeProvider() { return engines().selected(Engine.ROUTES); }

    /** An explicit choice changes only this role. It cannot create credentials or grant permission. */
    void select(Engine engine, Provider source) throws IOException {
        synchronized (LOCK) {
            Properties values = read();
            if (source == null) values.remove(engine.key);
            else {
                if (source != Provider.OSM && !new Engines(values).saved(source)) {
                    throw new IOException("Missing engine profile");
                }
                values.setProperty(engine.key, source.name());
            }
            if (new Engines(values).selected(engine) == null) disable(values, engine);
            write(values);
        }
    }

    /** Applies to the selected search provider. A missing or unreadable preference does not grant location use. */
    public boolean nearbyEnabled() {
        return isEnabled(Preference.NEARBY);
    }

    /** Typing may trigger provider requests only after explicit opt-in. */
    public boolean suggestionsEnabled() {
        return engines().suggestions();
    }

    public boolean basemapEnabled() {
        return isEnabled(Preference.BASEMAP);
    }

    /** Only the original all-bound configuration can keep an already authorized navigation map. */
    public boolean mayLoadTiles(Provider provider, RoutePlan.Mode navigation) {
        Engines current = engines();
        if (!Provider.online(provider) || !current.basemap()) return false;
        if (provider == current.selected(Engine.BASEMAP)) return true;
        return current.followTrip() && navigation != null && provider.supportsNavigation() && current.saved(provider)
                && current.navigation().contains(navigation);
    }

    public boolean routesEnabled() {
        return engines().routes();
    }

    /** Older callers only requested driving navigation. */
    public boolean navigationEnabled() {
        return navigationEnabled(RoutePlan.Mode.DRIVING);
    }

    public boolean navigationEnabled(RoutePlan.Mode mode) {
        return navigationModes().contains(mode);
    }

    public Set<RoutePlan.Mode> navigationModes() { return engines().navigation(); }

    enum Preference {
        SEARCH("providerSearch"),
        NEARBY("nearby"), SUGGESTIONS("providerSuggestions"), BASEMAP("providerBasemap"),
        MAP_PLACES("mapPlaces"), ROUTES("providerRoutes"),
        NAVIGATION("drivingNavigation", RoutePlan.Mode.DRIVING),
        WALKING_NAVIGATION("walkingNavigation", RoutePlan.Mode.WALKING),
        TRANSIT_NAVIGATION("transitNavigation", RoutePlan.Mode.TRANSIT);
        final String key;
        final RoutePlan.Mode mode;

        Preference(String key) { this(key, null); }

        Preference(String key, RoutePlan.Mode mode) {
            this.key = key;
            this.mode = mode;
        }
    }

    boolean isEnabled(Preference preference) {
        return engines().enabled(preference);
    }

    void setEnabled(Preference preference, boolean enabled) throws IOException {
        synchronized (LOCK) {
            Properties settings = read();
            if (preference == Preference.MAP_PLACES && enabled) {
                Engines current = new Engines(settings);
                if (!current.basemap() || !current.searching() || !current.search().needsKey()) return;
            }
            if (preference.mode != null && enabled) {
                Engines current = new Engines(settings);
                if (!current.routes() || !current.selected(Engine.ROUTES).supportsNavigation()) return;
            }
            if (preference == Preference.ROUTES && !enabled) {
                disable(settings, Engine.ROUTES);
            }
            settings.setProperty(preference.key, Boolean.toString(enabled));
            write(settings);
        }
    }

    private static void disable(Properties settings, Engine engine) {
        if (engine == Engine.BASEMAP) settings.remove(Preference.BASEMAP.key);
        else {
            settings.remove(Preference.ROUTES.key);
            for (Preference p : Preference.values()) if (p.mode != null) settings.remove(p.key);
        }
    }

    /** OpenStreetMap routing needs neither a search profile nor access to its saved city. */
    public Profile routeProfile(Provider provider) throws IOException {
        return provider == Provider.OSM ? new Profile("", "", "") : load(provider);
    }

    public Profile load(Provider provider) throws IOException {
        if (!Provider.online(provider)) return null;
        synchronized (LOCK) {
            String value = read().getProperty(provider.name());
            if (value == null) return null;
            try {
                byte[] packed = Base64.getDecoder().decode(value);
                if (packed.length < IV_BYTES + 16) throw new IOException("Invalid search profile");
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, encryptionKey(false), new GCMParameterSpec(128, packed, 0, IV_BYTES));
                cipher.updateAAD(provider.name().getBytes(StandardCharsets.US_ASCII));
                byte[] plain = cipher.doFinal(packed, IV_BYTES, packed.length - IV_BYTES);
                try (DataInputStream data = new DataInputStream(new ByteArrayInputStream(plain))) {
                    return new Profile(data.readUTF(), data.readUTF(), data.readUTF());
                } finally {
                    Arrays.fill(plain, (byte) 0);
                }
            } catch (IllegalArgumentException | GeneralSecurityException | ProviderException e) {
                throw new IOException("Cannot read saved search profile");
            }
        }
    }

    void save(Provider provider, Profile profile, Engine role) throws IOException {
        String city = profile.city, key = profile.key, signingKey = profile.signingKey;
        if (!Provider.online(provider) || city == null
                || provider.needsKey() && (key == null || key.trim().isEmpty())) {
            throw new IOException("Incomplete search profile");
        }
        synchronized (LOCK) {
            Properties profiles = read();
            // A role-only dialog is for the first setup. Never replace an existing
            // search profile with an empty city from a stale setup dialog.
            if (role != null && profiles.containsKey(provider.name())) throw new IOException("Profile already saved");
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (DataOutputStream data = new DataOutputStream(bytes)) {
                    data.writeUTF(city.trim());
                    data.writeUTF(provider.needsKey() ? key.trim() : "");
                    data.writeUTF(provider == Provider.BAIDU && signingKey != null ? signingKey.trim() : "");
                }
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, encryptionKey(true)); // Keystore generates a fresh IV.
                cipher.updateAAD(provider.name().getBytes(StandardCharsets.US_ASCII));
                byte[] iv = cipher.getIV();
                if (iv.length != IV_BYTES) throw new IOException("Unsupported GCM IV");
                byte[] plain = bytes.toByteArray();
                byte[] encrypted;
                try {
                    encrypted = cipher.doFinal(plain);
                } finally {
                    Arrays.fill(plain, (byte) 0);
                }
                byte[] packed = Arrays.copyOf(iv, iv.length + encrypted.length);
                System.arraycopy(encrypted, 0, packed, iv.length, encrypted.length);
                profiles.setProperty(provider.name(), Base64.getEncoder().encodeToString(packed));
            } catch (GeneralSecurityException | ProviderException e) {
                throw new IOException("Cannot protect search profile");
            }
            profiles.setProperty(role == null ? "default" : role.key, provider.name());
            write(profiles);
        }
    }

    void forget(Provider provider) throws IOException {
        if (!Provider.online(provider)) return;
        synchronized (LOCK) {
            Properties profiles = read();
            Engines engines = new Engines(profiles);
            for (Engine engine : Engine.values()) {
                if (engines.selected(engine) != provider) continue;
                if (!engines.follows(engine) && !provider.needsKey()) continue;
                profiles.remove(engine.key);
                disable(profiles, engine);
            }
            profiles.remove(provider.name());
            if (provider.name().equals(profiles.getProperty("default"))) {
                profiles.remove("default");
                profiles.remove(Preference.MAP_PLACES.key);
            }
            write(profiles);
        }
    }

    private static SecretKey encryptionKey(boolean create) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;
        if (!create) throw new IOException("Search encryption key unavailable");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }

    private Properties read() throws IOException {
        Properties profiles = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            profiles.load(in);
        } catch (NoSuchFileException firstRun) {
            return profiles;
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Invalid search settings");
        }
        return profiles;
    }

    private void write(Properties profiles) throws IOException {
        Path temporary = file.resolveSibling("search-profiles-v1.tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(temporary.toFile())) {
                profiles.store(out, null);
                out.getFD().sync();
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}

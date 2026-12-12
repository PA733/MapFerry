package cn.mapsbridge.ui;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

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
import java.util.Properties;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Accessed only in the module process. One atomic file holds the default and encrypted profiles. */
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
    private static final String ALIAS = "cn.mapsbridge.search.v1";
    private static final int IV_BYTES = 12;
    private final Path file;

    public SearchSettings(Context context) {
        file = context.getNoBackupFilesDir().toPath().resolve("search-profiles-v1");
    }

    public Provider defaultProvider() {
        synchronized (LOCK) {
            try {
                String selected = read().getProperty("default", "");
                if (Provider.AMAP.name().equals(selected)) return Provider.AMAP;
                if (Provider.BAIDU.name().equals(selected)) return Provider.BAIDU;
            } catch (IOException unreadable) {
                // The first-run screen also lets the user configure a new default.
            }
            return null;
        }
    }

    /** Applies to both providers. A missing or unreadable preference does not grant location use. */
    public boolean nearbyEnabled() {
        return isEnabled(Preference.NEARBY);
    }

    /** Typing may trigger provider requests only after explicit opt-in. */
    public boolean suggestionsEnabled() {
        return isEnabled(Preference.SUGGESTIONS);
    }

    public boolean basemapEnabled() {
        return isEnabled(Preference.BASEMAP);
    }

    /** A switch is independent of search. A live authorized trip may retain its original source. */
    public boolean mayLoadTiles(Provider provider, RoutePlan.Mode navigation) {
        if (provider != Provider.AMAP && provider != Provider.BAIDU) return false;
        synchronized (LOCK) {
            try {
                Properties settings = read();
                String selected = settings.getProperty("default");
                if (!Boolean.parseBoolean(settings.getProperty(Preference.BASEMAP.key))
                        || selected == null || !settings.containsKey(selected) || !settings.containsKey(provider.name())) return false;
                if (provider.name().equals(selected)) return true;
                if (navigation == null || !Boolean.parseBoolean(settings.getProperty(Preference.ROUTES.key))) return false;
                for (Preference preference : Preference.values()) {
                    if (preference.mode == navigation) {
                        return Boolean.parseBoolean(settings.getProperty(preference.key));
                    }
                }
            } catch (IOException unreadable) {
                // No map requests without readable preferences.
            }
            return false;
        }
    }

    public boolean routesEnabled() {
        return isEnabled(Preference.ROUTES);
    }

    /** Older callers only requested driving navigation. */
    public boolean navigationEnabled() {
        return navigationEnabled(RoutePlan.Mode.DRIVING);
    }

    public boolean navigationEnabled(RoutePlan.Mode mode) {
        return navigationModes().contains(mode);
    }

    public Set<RoutePlan.Mode> navigationModes() {
        synchronized (LOCK) {
            EnumSet<RoutePlan.Mode> enabled = EnumSet.noneOf(RoutePlan.Mode.class);
            try {
                Properties settings = read();
                if (Boolean.parseBoolean(settings.getProperty(Preference.ROUTES.key))) {
                    for (Preference preference : Preference.values()) {
                        if (preference.mode != null && Boolean.parseBoolean(settings.getProperty(preference.key))) {
                            enabled.add(preference.mode);
                        }
                    }
                }
            } catch (IOException unreadable) {
                // Without a readable set of preferences no mode is authorized.
            }
            return enabled;
        }
    }

    enum Preference {
        NEARBY("nearby"), SUGGESTIONS("providerSuggestions"), BASEMAP("providerBasemap"),
        ROUTES("providerRoutes"),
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
        synchronized (LOCK) {
            try {
                return "true".equals(read().getProperty(preference.key));
            } catch (IOException unreadable) {
                return false;
            }
        }
    }

    void setEnabled(Preference preference, boolean enabled) throws IOException {
        synchronized (LOCK) {
            Properties settings = read();
            if (preference.mode != null && enabled && !Boolean.parseBoolean(settings.getProperty(Preference.ROUTES.key))) {
                return;
            }
            if (preference == Preference.ROUTES && !enabled) {
                for (Preference option : Preference.values()) {
                    if (option.mode != null) settings.remove(option.key);
                }
            }
            settings.setProperty(preference.key, Boolean.toString(enabled));
            write(settings);
        }
    }

    public Profile load(Provider provider) throws IOException {
        if (provider != Provider.AMAP && provider != Provider.BAIDU) return null;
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

    void save(Provider provider, String city, String key, String signingKey) throws IOException {
        if ((provider != Provider.AMAP && provider != Provider.BAIDU)
                || city == null || key == null || key.trim().isEmpty()) {
            throw new IOException("Incomplete search profile");
        }
        synchronized (LOCK) {
            Properties profiles = read();
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (DataOutputStream data = new DataOutputStream(bytes)) {
                    data.writeUTF(city.trim());
                    data.writeUTF(key.trim());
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
            profiles.setProperty("default", provider.name());
            write(profiles);
        }
    }

    void forget(Provider provider) throws IOException {
        if (provider != Provider.AMAP && provider != Provider.BAIDU) return;
        synchronized (LOCK) {
            Properties profiles = read();
            profiles.remove(provider.name());
            if (provider.name().equals(profiles.getProperty("default"))) profiles.remove("default");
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

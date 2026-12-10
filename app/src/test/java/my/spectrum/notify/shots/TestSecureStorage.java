package my.spectrum.notify.shots;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

import java.lang.reflect.Constructor;

/**
 * UI review only: Robolectric has no Android Keystore, so the app's encrypted storage (login token, AI key) would always
 * be empty and every screen would say "Not logged in". These test shadows hand the app plain storage instead.
 */
public final class TestSecureStorage {
    private TestSecureStorage() {}

    @Implements(value = MasterKey.Builder.class, isInAndroidSdk = false)
    public static class ShadowMasterKeyBuilder {
        @Implementation
        protected MasterKey build() throws Exception {
            Constructor<MasterKey> c = MasterKey.class.getDeclaredConstructor(String.class, Object.class);
            c.setAccessible(true);
            return c.newInstance("ui-review", null);
        }
    }

    @Implements(value = EncryptedSharedPreferences.class, isInAndroidSdk = false)
    public static class ShadowEncryptedSharedPreferences {
        @Implementation
        protected static SharedPreferences create(Context context, String fileName, MasterKey masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme k, EncryptedSharedPreferences.PrefValueEncryptionScheme v) {
            return context.getSharedPreferences(fileName + "-plain", Context.MODE_PRIVATE);
        }
    }
}

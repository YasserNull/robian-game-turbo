package top.niunaijun.blackbox.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Which content providers are Google's, and which of those every app may read. */
public class GmsCoreTest {
    @Test
    public void knowsGooglesProviders() {
        assertTrue(GmsCore.isGoogleProvider("com.google.android.gsf.gservices"));
        assertTrue(GmsCore.isGoogleProvider("com.google.android.gms.phenotype"));
        assertTrue(GmsCore.isGoogleProvider("com.android.vending.billing"));
        assertFalse(GmsCore.isGoogleProvider("settings"));
        // A library names the provider it adds to a game after the game.
        assertFalse(GmsCore.isGoogleProvider("com.example.game.com.google.android.gms.games"));
    }

    @Test
    public void onlyModulesAndFontsAreOpenToEveryApp() {
        assertTrue(GmsCore.isPublicModuleProvider("com.google.android.gms.chimera"));
        assertTrue(GmsCore.isPublicModuleProvider("com.google.android.gms.fonts"));
        assertFalse(GmsCore.isPublicModuleProvider("com.google.android.gsf.gservices"));
    }
}

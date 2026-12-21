package com.atakmap.android.mapdepot;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Tool Preferences must not hold a dialog preference. EditTextPreference and
 * its kin build their dialog on the context that inflated the screen, which is
 * the plugin's, and ATAK dies with a BadTokenException the moment the row is
 * tapped (found on ATAK 5.8.0.5 with the CARTO key row, ops #595). A row that
 * needs a dialog is a plain Preference whose click builds an AlertDialog on the
 * fragment's host activity.
 */
public class PreferencesScreenTest {

    private static String screen() throws Exception {
        final File f = new File("src/main/res/xml/preferences.xml");
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)
                .replaceAll("(?s)<!--.*?-->", "");
    }

    @Test
    public void noDialogPreferenceOnTheSettingsScreen() throws Exception {
        final String xml = screen();
        for (String bad : new String[] { "EditTextPreference",
                "ListPreference", "MultiSelectListPreference",
                "DialogPreference" })
            assertFalse(bad + " builds its dialog on the plugin context",
                    xml.contains("<" + bad));
    }

    @Test
    public void theCartoKeyRowIsStillThere() throws Exception {
        assertTrue(screen().contains("android:key=\"key_carto\""));
    }

    private static final String[] MANAGED = { "mapdepot.baseUrl",
            "mapdepot.nifcRoot", "mapdepot.uaswfcRoot", "mapdepot.provision",
            "mapdepot.provisionAnyNetwork" };

    /** The row element that carries {@code key}, as one string. */
    private static String row(String xml, String key) {
        final int at = xml.indexOf("android:key=\"" + key + "\"");
        if (at < 0)
            return null;
        final int open = xml.lastIndexOf('<', at);
        return xml.substring(open, xml.indexOf("/>", at) + 2);
    }

    /**
     * An MDM reads each managed setting's type from the screen, and an
     * undeclared key comes through as a String (ops #2527).
     */
    @Test
    public void everyManagedSettingIsDeclared() throws Exception {
        for (String key : MANAGED)
            assertTrue(key + " is not declared", row(screen(), key) != null);
    }

    /** A person must never be able to tap or save one of these rows. */
    @Test
    public void managedRowsAreHiddenUnselectableAndNotStored() throws Exception {
        for (String key : MANAGED) {
            final String r = row(screen(), key);
            assertTrue(key + " must use the hidden layout",
                    r.contains("android:layout=\"@layout/pref_hidden\""));
            assertTrue(key + " must not be selectable",
                    r.contains("android:selectable=\"false\""));
            assertTrue(key + " must not be persistent",
                    r.contains("android:persistent=\"false\""));
        }
    }

    @Test
    public void theAnyNetworkSettingIsABoolean() throws Exception {
        final String r = row(screen(), "mapdepot.provisionAnyNetwork");
        assertTrue(r.startsWith("<CheckBoxPreference"));
        assertTrue(r.contains("android:defaultValue=\"false\""));
    }

    /** The declared defaults must be the addresses the code really uses. */
    @Test
    public void declaredAddressesMatchTheCode() throws Exception {
        assertTrue(row(screen(), "mapdepot.baseUrl").contains(
                "android:defaultValue=\"" + DepotClient.DEFAULT_BASE_URL + "\""));
        assertTrue(row(screen(), "mapdepot.nifcRoot").contains(
                "android:defaultValue=\"" + NifcClient.DEFAULT_ROOT + "\""));
        assertTrue(row(screen(), "mapdepot.uaswfcRoot").contains(
                "android:defaultValue=\"" + UaswfcClient.DEFAULT_ROOT + "\""));
    }

    @Test
    public void theSettingKeysInTheCodeAreTheDeclaredOnes() {
        assertTrue(DepotClient.PREF_BASE_URL.equals("mapdepot.baseUrl"));
        assertTrue(NifcClient.PREF_ROOT.equals("mapdepot.nifcRoot"));
        assertTrue(UaswfcClient.PREF_ROOT.equals("mapdepot.uaswfcRoot"));
        assertTrue(Provision.PREF_CONTENT.equals("mapdepot.provision"));
        assertTrue(Provision.PREF_ANY_NETWORK
                .equals("mapdepot.provisionAnyNetwork"));
    }
}

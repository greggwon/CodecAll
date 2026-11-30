package org.wonderly.vocals.app;

import java.util.prefs.Preferences;

/** App-wide settings (CodecAll's @AppStorage values), kept in java.util.prefs. */
public final class Settings {
    static final Preferences PREFS = Preferences.userRoot().node("org/wonderly/vocals/app");

    private Settings() {}

    public static boolean flag(String key, boolean def) { return PREFS.getBoolean(key, def); }

    public static void setFlag(String key, boolean v) { PREFS.putBoolean(key, v); }

    public static double number(String key, double def) { return PREFS.getDouble(key, def); }

    public static void setNumber(String key, double v) { PREFS.putDouble(key, v); }

    public static final String TX_HIGH_PASS = "txHighPass", TX_LOW_MID_CUT = "txLowMidCut",
            TX_VOICE_EQ = "txVoiceEQ", TX_COMPRESSOR = "txCompressor", RECORD_TX = "recordTransmissions",
            OUT_GAIN = "outputGainDB", OUT_HIGH_PASS = "outputHighPass", OUT_LOW_MID_CUT = "outputLowMidCut",
            OUT_LOW_PASS = "outputLowPass", MUTE = "muted",
            PLAY_OWN = "playOwnID";
}

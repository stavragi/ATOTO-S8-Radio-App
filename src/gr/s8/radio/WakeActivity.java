package gr.s8.radio;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;

/**
 * Invisible step between our screen and the factory radio's. Android 10 lets an app come back to the front by
 * itself only within 10 seconds of opening or closing a screen of its own, and this one restarts that clock.
 */
public class WakeActivity extends Activity {
    static final ComponentName FACTORY = new ComponentName("com.syu.radio", "com.syu.radio.act.ActRadio");

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b == null) {
            try {
                startActivity(new Intent(Intent.ACTION_MAIN).setComponent(FACTORY)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
            } catch (ActivityNotFoundException | SecurityException ignored) {
                // MainActivity reports that the tuner does not answer
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }
}

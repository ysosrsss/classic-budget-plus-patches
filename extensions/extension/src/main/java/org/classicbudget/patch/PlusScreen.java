package org.classicbudget.patch;

import android.app.ActionBar;
import android.app.Activity;
import android.os.Bundle;

/** A Plus screen with a title bar: the arrow in the bar does exactly what the Back button does. */
public abstract class PlusScreen extends Activity {
    @Override protected void onPostCreate(Bundle state) {
        super.onPostCreate(state);
        ActionBar bar = getActionBar();
        // Opened on its own (first setup, a widget, a notification) there is no screen to go back to.
        if (bar != null && !isTaskRoot()) bar.setDisplayHomeAsUpEnabled(true);
    }

    @Override public boolean onNavigateUp() {
        onBackPressed();
        return true;
    }
}

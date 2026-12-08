package org.communitycomms.app;

import android.app.Activity;
import android.os.Bundle;

/** Everyone heard, on its own page (see ContactsPanel). */
public final class ContactsActivity extends Activity {
    private ContactsPanel panel;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String me = new Prefs(this).callsign();
        // "Contacts for ALPHA83": whose list this is (the title bar shortens it with ... on a small screen)
        setTitle(me == null || me.trim().isEmpty() ? getString(R.string.contacts) : getString(R.string.contacts) + " for " + me.trim());
        panel = new ContactsPanel(this);
        setContentView(panel.view());
    }

    @Override
    protected void onResume() {
        super.onResume();
        panel.start();
    }

    @Override
    protected void onPause() {
        panel.stop();
        super.onPause();
    }
}

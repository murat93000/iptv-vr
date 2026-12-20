package fr.kinovra.quest;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;

/** Démarre le relais local (127.0.0.1) dès que l'appli se lance : le site l'utilise pour lire les flux « http » du fournisseur. */
public class RelayInit extends ContentProvider {
    @Override public boolean onCreate() {
        try {
            Intent i = new Intent(getContext(), ProxyService.class);
            if (Build.VERSION.SDK_INT >= 26) getContext().startForegroundService(i); else getContext().startService(i);
        } catch (Throwable t) { try { LocalServer.ensureStarted(); } catch (Throwable ignore) { } }
        return true;
    }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}

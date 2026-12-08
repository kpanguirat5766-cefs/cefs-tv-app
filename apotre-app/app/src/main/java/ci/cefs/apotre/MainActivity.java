package ci.cefs.apotre;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

public class MainActivity extends Activity {
    // Le site en ligne : toute modification publiée ici apparaît dans l'application sans réinstallation.
    private static final String SITE = "https://kpanguirat5766-cefs.github.io/cefs-tv-app/apotre/";
    // Copie enregistrée dans l'application, utilisée sans connexion.
    private static final String LOCAL = "file:///android_asset/site/index.html";
    private static final String HOST = "kpanguirat5766-cefs.github.io";
    private WebView web;
    private boolean offline = false;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        // Toujours la dernière version du site quand il y a Internet
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return open(r.getUrl());
            }
            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return open(Uri.parse(url));
            }
            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) fallback(v);
            }
            @Override
            @SuppressWarnings("deprecation")
            public void onReceivedError(WebView v, int code, String desc, String url) {
                if (url != null && url.startsWith(SITE)) fallback(v);
            }
        });
        if (state != null) web.restoreState(state);
        else web.loadUrl(SITE + "?v=" + System.currentTimeMillis());
    }

    private void fallback(WebView v) {
        if (offline) return;
        offline = true;
        v.loadUrl(LOCAL);
    }

    // Le site et CEFS TV restent dans l'application ; WhatsApp, RadioKing, etc. s'ouvrent dans leur application.
    private boolean open(Uri uri) {
        if ("file".equals(uri.getScheme())) return false;
        if (HOST.equals(uri.getHost())) return false;
        try { startActivity(new Intent(Intent.ACTION_VIEW, uri)); } catch (Exception e) { }
        return true;
    }

    private long pausedAt = 0;

    @Override
    protected void onPause() {
        super.onPause();
        pausedAt = System.currentTimeMillis();
    }

    // Retour dans l'application après plus de 30 minutes : recharger la dernière version
    @Override
    protected void onResume() {
        super.onResume();
        if (pausedAt > 0 && System.currentTimeMillis() - pausedAt > 30 * 60 * 1000L) {
            offline = false;
            web.loadUrl(SITE + "?v=" + System.currentTimeMillis());
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }
}

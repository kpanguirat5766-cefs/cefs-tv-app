package ci.cefs.apotre;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.content.ClipData;
import android.os.Bundle;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

public class MainActivity extends Activity {
    // Le site en ligne : toute modification publiée ici apparaît dans l'application sans réinstallation.
    private static final String SITE = "https://kpanguirat5766-cefs.github.io/cefs-tv-app/apotre/";
    // Copie enregistrée dans l'application, utilisée sans connexion.
    private static final String LOCAL = "file:///android_asset/site/index.html";
    private static final String HOST = "kpanguirat5766-cefs.github.io";
    private WebView web;
    private SwipeRefreshLayout swipe;
    private boolean offline = false;
    // Choix de fichiers (gestionnaire de fichiers, galerie) pour « Importer des fichiers »
    private ValueCallback<Uri[]> fileCb;
    private static final int PICK = 41;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        // Glisser vers le bas pour actualiser
        swipe = new SwipeRefreshLayout(this);
        swipe.setColorSchemeColors(0xFF5A1634, 0xFFF2A516);
        swipe.addView(web);
        swipe.setOnRefreshListener(() -> reload());
        setContentView(swipe);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        // La page est toujours demandée à nouveau (adresse unique) ; les images restent en cache
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent get = new Intent(Intent.ACTION_GET_CONTENT);
                get.addCategory(Intent.CATEGORY_OPENABLE);
                get.setType("*/*");
                get.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);
                try {
                    startActivityForResult(Intent.createChooser(get, "Choisir des fichiers"), PICK);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });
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
            public void onPageFinished(WebView v, String url) {
                swipe.setRefreshing(false);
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
        reload();
    }

    // Charge la dernière version en ligne, en gardant la page (rubrique) ouverte
    private void reload() {
        offline = false;
        String cur = web.getUrl();
        String hash = "";
        if (cur != null && cur.contains("#")) hash = cur.substring(cur.indexOf('#'));
        web.loadUrl(SITE + "?v=" + System.currentTimeMillis() + hash);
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

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK || fileCb == null) return;
        pausedAt = 0; // ne pas recharger la page au retour de la galerie

        Uri[] out = null;
        if (res == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                out = new Uri[clip.getItemCount()];
                for (int i = 0; i < clip.getItemCount(); i++) out[i] = clip.getItemAt(i).getUri();
            } else if (data.getData() != null) {
                out = new Uri[]{data.getData()};
            }
        }
        fileCb.onReceiveValue(out);
        fileCb = null;
    }

    private long pausedAt = 0;

    @Override
    protected void onPause() {
        super.onPause();
        pausedAt = System.currentTimeMillis();
    }

    // Retour dans l'application après plus d'une minute : recharger la dernière version
    @Override
    protected void onResume() {
        super.onResume();
        if (fileCb == null && pausedAt > 0 && System.currentTimeMillis() - pausedAt > 60 * 1000L) {
            // Ne pas couper la radio si elle joue
            web.evaluateJavascript("(function(){var a=document.getElementById('radio');return !!(a&&!a.paused);})()",
                v -> { if (!"true".equals(v)) reload(); });
        }
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }
}

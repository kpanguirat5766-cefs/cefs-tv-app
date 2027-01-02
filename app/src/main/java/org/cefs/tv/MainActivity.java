package org.cefs.tv;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.window.OnBackInvokedDispatcher;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

/**
 * CEFS TV : ouvre la page publique de la chaîne dans un lecteur plein écran,
 * avec écran d'accueil, plein écran vidéo et écran « pas de connexion ».
 */
public class MainActivity extends Activity {

    private static final long SPLASH_MIN_MS = 1800;
    private static final long SPLASH_MAX_MS = 9000;

    private WebView web;
    private View splash;
    private View error;
    private FrameLayout fullscreen;
    private View customView;
    private WebChromeClient.CustomViewCallback customCallback;
    private long startedAt;
    private boolean splashHidden = false;
    private boolean mainFrameFailed = false;
    private long lastBackPress = 0;
    private static final int FILE_REQUEST = 42;
    private ValueCallback<Uri[]> filePathCallback;
    private View radio;
    private android.widget.ImageButton radioBouton;
    private android.widget.TextView radioEtat, ongletTv, ongletRadio;
    private boolean surRadio = false;
    // Surveillance du chargement : une page qui ne répond pas est relancée, puis l'écran « Réessayer » s'affiche.
    private static final long ATTENTE_MS = 20000;
    private static final int RELANCES_MAX = 2;
    private int relances = 0;
    private String demandee;
    private final Runnable surveillance = this::pageBloquee;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // Android 15+ : l'affichage va jusqu'aux bords, on garde le contenu hors des barres du système.
        final View root = ((ViewGroup) findViewById(android.R.id.content)).getChildAt(0);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (customView != null) { v.setPadding(0, 0, 0, 0); return insets; }
            int l, t, r, b;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                l = i.left; t = i.top; r = i.right; b = i.bottom;
            } else {
                l = insets.getSystemWindowInsetLeft(); t = insets.getSystemWindowInsetTop();
                r = insets.getSystemWindowInsetRight(); b = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(l, t, r, b);
            return insets;
        });

        // Android 13+ : bouton Retour (obligatoire à partir d'Android 16).
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // Notifications : rappels des émissions et alertes de direct.
        try { Rappels.demarrer(this); } catch (Exception ignored) {}
        if (Build.VERSION.SDK_INT >= 33 && savedInstanceState == null
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 7);
        }

        web = findViewById(R.id.web);
        splash = findViewById(R.id.splash);
        error = findViewById(R.id.error);
        fullscreen = findViewById(R.id.fullscreen);
        startedAt = SystemClock.uptimeMillis();

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportMultipleWindows(false);
        s.setUserAgentString(s.getUserAgentString() + " CEFSTV/1.5");

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web, true);

        web.setBackgroundColor(getResources().getColor(R.color.studio, getTheme()));
        web.setWebViewClient(new CefsClient());
        web.setWebChromeClient(new CefsChrome());

        findViewById(R.id.retry).setOnClickListener(v -> {
            mainFrameFailed = false;
            error.setVisibility(View.GONE);
            if (!surRadio) web.setVisibility(View.VISIBLE);
            relances = 0;
            charger(demandee != null ? demandee : getString(R.string.cefs_url));
        });

        radio = findViewById(R.id.radio);
        radioBouton = findViewById(R.id.radioBouton);
        radioEtat = findViewById(R.id.radioEtat);
        ongletTv = findViewById(R.id.ongletTv);
        ongletRadio = findViewById(R.id.ongletRadio);
        ongletTv.setOnClickListener(v -> afficher(false));
        ongletRadio.setOnClickListener(v -> afficher(true));
        radioBouton.setOnClickListener(v -> {
            if (Radio.etat == Radio.LECTURE || Radio.etat == Radio.CONNEXION) Radio.stop(this);
            else Radio.jouer(this);
        });
        findViewById(R.id.radioStats).setOnClickListener(v -> startActivity(new Intent(this, Statistiques.class)));
        Radio.ecouteur = this::etatRadio;
        etatRadio(Radio.etat);
        // Radio déjà en écoute (ou ouverte depuis sa notification) : on reste sur la radio.
        afficher(Radio.etat == Radio.LECTURE || Radio.etat == Radio.CONNEXION || getIntent().getBooleanExtra("radio", false)
                || (savedInstanceState != null && savedInstanceState.getBoolean("surRadio")));

        // Application recréée avant la fin du premier chargement : rien à restaurer, on charge la chaîne.
        android.webkit.WebBackForwardList page = savedInstanceState == null ? null : web.restoreState(savedInstanceState);
        if (page != null && page.getSize() > 0) {
            demandee = getString(R.string.cefs_url);
            hideSplash();
        } else {
            relances = 0;
            charger(startUrl(getIntent()));
            // Filet de sécurité : l'écran d'accueil ne reste jamais bloqué.
            splash.postDelayed(this::hideSplash, SPLASH_MAX_MS);
        }
    }

    /** Un seul son à la fois : la TV se met en pause sur la radio, la radio s'arrête sur la TV. */
    private void afficher(boolean versRadio) {
        surRadio = versRadio;
        radio.setVisibility(versRadio ? View.VISIBLE : View.GONE);
        if (versRadio) web.onPause();
        else { Radio.stop(this); web.onResume(); }
        if (!mainFrameFailed) web.setVisibility(versRadio ? View.INVISIBLE : View.VISIBLE);
        colorer(ongletTv, !versRadio);
        colorer(ongletRadio, versRadio);
    }

    private void colorer(android.widget.TextView onglet, boolean actif) {
        int c = getColor(actif ? R.color.gold : R.color.on_studio_muted);
        onglet.setTextColor(c);
        onglet.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(c));
        onglet.setSelected(actif);
    }

    private void etatRadio(int e) {
        boolean actif = e == Radio.LECTURE || e == Radio.CONNEXION;
        radioBouton.setImageResource(actif ? R.drawable.ic_stop : R.drawable.ic_play);
        radioBouton.setContentDescription(getString(actif ? R.string.radio_arreter : R.string.radio_ecouter));
        radioEtat.setText(e == Radio.LECTURE ? R.string.radio_lecture_aide : e == Radio.CONNEXION ? R.string.radio_connexion
                : e == Radio.ERREUR ? R.string.radio_erreur : R.string.radio_pret);
    }

    /** Adresse à ouvrir : le lien partagé reçu, sinon la chaîne. */
    private String startUrl(Intent intent) {
        String home = getString(R.string.cefs_url);
        if (intent == null || intent.getData() == null) return home;
        Uri u = intent.getData();
        if ("cefstv".equals(u.getScheme())) return home;
        if ("https".equals(u.getScheme()) && isInternal(u)) return u.toString();
        return home;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra("radio", false)) {
            if (customView != null) exitFullscreen();
            afficher(true);
            return;
        }
        if (intent != null && intent.getData() != null) {
            if (customView != null) exitFullscreen();
            afficher(false);
            relances = 0;
            charger(startUrl(intent));
        }
    }

    private void hideSplash() {
        if (splashHidden) return;
        splashHidden = true;
        long wait = Math.max(0, SPLASH_MIN_MS - (SystemClock.uptimeMillis() - startedAt));
        splash.postDelayed(() -> splash.animate()
                .alpha(0f)
                .setDuration(400)
                .withEndAction(() -> splash.setVisibility(View.GONE))
                .start(), wait);
    }

    private void charger(String url) {
        demandee = url;
        web.removeCallbacks(surveillance);
        web.postDelayed(surveillance, ATTENTE_MS);
        web.loadUrl(url);
    }

    private void pageBloquee() {
        if (mainFrameFailed) return;
        android.util.Log.i("CEFSTV", "page sans reponse, relance " + (relances + 1));
        web.stopLoading();
        if (relances++ < RELANCES_MAX) charger(demandee);
        else showError();
    }

    private void showError() {
        web.removeCallbacks(surveillance);
        mainFrameFailed = true;
        web.setVisibility(View.INVISIBLE);
        error.setVisibility(View.VISIBLE);
        hideSplash();
    }

    private static boolean isInternal(Uri uri) {
        String host = uri.getHost();
        if (host == null) return true;
        return host.equals("kpanguirat5766-cefs.github.io");
    }

    private void openOutside(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, uri.toString(), Toast.LENGTH_LONG).show();
        }
    }

    private class CefsClient extends WebViewClient {
        /** Version d'essai : les visites ne sont pas comptées. */
        @Override
        public android.webkit.WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            if (Radio.essai(MainActivity.this) && r.getUrl().toString().contains("abacus.jasoncameron.dev/hit/"))
                return new android.webkit.WebResourceResponse("text/plain", "utf-8", new java.io.ByteArrayInputStream(new byte[0]));
            return null;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            String scheme = uri.getScheme();
            // Version Play Store : aucune application ne se télécharge hors du Play Store.
            if (uri.toString().contains(".apk")) return true;
            if (uri.toString().endsWith("/statistiques.html")) {
                startActivity(new Intent(MainActivity.this, Statistiques.class));
                return true;
            }
            // La page caméra du direct s'ouvre dans Chrome (caméra et micro du téléphone).
            String path = uri.getPath();
            if (("http".equals(scheme) || "https".equals(scheme)) && isInternal(uri)
                    && !(path != null && path.endsWith("/camera.html"))) {
                return false;
            }
            // YouTube, WhatsApp, téléphone, e-mail… s'ouvrent dans l'application adaptée.
            openOutside(uri);
            return true;
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            web.removeCallbacks(surveillance);
            android.util.Log.i("CEFSTV", "page affichee, relances " + relances);
        }

        /** Le moteur d'affichage s'est arrêté (mémoire pleine) : on repart proprement au lieu de planter. */
        @Override
        public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
            if (isFinishing()) return true;
            finish();
            startActivity(new Intent(MainActivity.this, MainActivity.class).putExtra("radio", surRadio));
            return true;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            view.evaluateJavascript("(function(){var s=document.createElement('style');"
                    + "s.textContent='a[href*=\".apk\"],#shApk,#openApp,#liveAdm,#addAdm{display:none!important}';"
                    + "document.head.appendChild(s);"
                    + "document.querySelectorAll('footer a[href=\"confidentialite.html\"]').forEach(function(a){a.href='apotre/confidentialite.html'})"
                    + "})()", null);
            if (!mainFrameFailed) hideSplash();
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError err) {
            if (request.isForMainFrame()) showError();
        }
    }

    private class CefsChrome extends WebChromeClient {
        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (customView != null) {
                callback.onCustomViewHidden();
                return;
            }
            customView = view;
            customCallback = callback;
            fullscreen.addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            fullscreen.setVisibility(View.VISIBLE);
            web.setVisibility(View.INVISIBLE);
            fullscreen.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            ((ViewGroup) findViewById(android.R.id.content)).getChildAt(0).requestApplyInsets();
        }

        @Override
        public void onHideCustomView() {
            exitFullscreen();
        }

        // Bouton « Choisir un fichier » des pages : ouvre la galerie ou les fichiers du téléphone.
        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            if (filePathCallback != null) filePathCallback.onReceiveValue(null);
            filePathCallback = callback;
            Intent pick;
            try {
                pick = params.createIntent();
            } catch (Exception e) {
                pick = new Intent(Intent.ACTION_GET_CONTENT);
                pick.setType("*/*");
            }
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            try {
                startActivityForResult(Intent.createChooser(pick, "Choisir une vidéo"), FILE_REQUEST);
            } catch (ActivityNotFoundException e) {
                filePathCallback = null;
                Toast.makeText(MainActivity.this, "Aucune application pour choisir un fichier", Toast.LENGTH_LONG).show();
                return false;
            }
            return true;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_REQUEST) {
            if (filePathCallback != null) {
                filePathCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
                filePathCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private void exitFullscreen() {
        if (customView == null) return;
        fullscreen.removeView(customView);
        fullscreen.setVisibility(View.GONE);
        fullscreen.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        web.setVisibility(View.VISIBLE);
        customView = null;
        if (customCallback != null) customCallback.onCustomViewHidden();
        customCallback = null;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        ((ViewGroup) findViewById(android.R.id.content)).getChildAt(0).requestApplyInsets();
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    private void handleBack() {
        if (customView != null) {
            exitFullscreen();
        } else if (surRadio) {
            quitter();
        } else if (web.canGoBack() && !mainFrameFailed) {
            web.goBack();
        } else {
            quitter();
        }
    }

    private void quitter() {
        if (SystemClock.uptimeMillis() - lastBackPress < 2000) {
            finish();
        } else {
            lastBackPress = SystemClock.uptimeMillis();
            Toast.makeText(this, R.string.exit_hint, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
        outState.putBoolean("surRadio", surRadio);
    }

    @Override
    protected void onPause() {
        super.onPause();
        web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!surRadio) web.onResume();
        etatRadio(Radio.etat);
    }

    @Override
    protected void onDestroy() {
        Radio.ecouteur = null;
        web.removeCallbacks(surveillance);
        web.destroy();
        super.onDestroy();
    }
}

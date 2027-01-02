package org.cefs.tv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/** « La Voix du Bon Berger » : lecture du flux RadioKing, même écran éteint, avec commandes dans la notification. */
public class Radio extends Service {

    static final int ARRET = 0, CONNEXION = 1, LECTURE = 2, ERREUR = 3;
    static final String JOUER = "org.cefs.tv.RADIO_JOUER", STOP = "org.cefs.tv.RADIO_STOP";
    private static final String CANAL = "cefs_radio";
    private static final int NOTIF = 50, ESSAIS_MAX = 5;

    interface Ecouteur { void radio(int etat); }
    static int etat = ARRET;
    static Ecouteur ecouteur;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable relance = this::connecter;
    private final Runnable comptage = this::compter;
    private static String tranche = "";
    private MediaPlayer mp;
    private MediaSession session;
    private AudioManager audio;
    private AudioFocusRequest demande;
    private boolean recepteurActif = false;
    private int essais = 0;
    private android.graphics.Bitmap pochette;

    private final BroadcastReceiver casque = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { arreter(ARRET); }
    };

    private final AudioManager.OnAudioFocusChangeListener focus = f -> {
        if (f == AudioManager.AUDIOFOCUS_LOSS) { arreter(ARRET); return; }
        if (mp == null || etat != LECTURE) return;
        try {
            if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) mp.pause();
            else if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) mp.setVolume(0.25f, 0.25f);
            else if (f == AudioManager.AUDIOFOCUS_GAIN) { mp.setVolume(1f, 1f); mp.start(); }
        } catch (IllegalStateException ignored) {}
    };

    static void jouer(Context c) {
        Intent i = new Intent(c, Radio.class).setAction(JOUER);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    static void stop(Context c) {
        if (etat == CONNEXION || etat == LECTURE) c.startService(new Intent(c, Radio.class).setAction(STOP));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CANAL, getString(R.string.radio_nom), NotificationManager.IMPORTANCE_LOW);
            ch.setDescription(getString(R.string.radio_canal));
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
        session = new MediaSession(this, "CEFS Radio");
        pochette = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.radio_pochette);
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, getString(R.string.radio_nom))
                .putString(MediaMetadata.METADATA_KEY_ARTIST, getString(R.string.app_name))
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, pochette).build());
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (etat == ARRET || etat == ERREUR) jouer(Radio.this); }
            @Override public void onPause() { arreter(ARRET); }
            @Override public void onStop() { arreter(ARRET); }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || STOP.equals(intent.getAction())) { arreter(ARRET); return START_NOT_STICKY; }
        publier(CONNEXION);
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(NOTIF, notification());
        if (!prendreLeSon()) { arreter(ERREUR); return START_NOT_STICKY; }
        if (!recepteurActif) {
            IntentFilter f = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(casque, f, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(casque, f);
            recepteurActif = true;
        }
        session.setActive(true);
        essais = 0;
        connecter();
        return START_NOT_STICKY;
    }

    private static AudioAttributes attributs() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    }

    @SuppressWarnings("deprecation")
    private boolean prendreLeSon() {
        int r;
        if (Build.VERSION.SDK_INT >= 26) {
            if (demande == null) demande = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attributs()).setOnAudioFocusChangeListener(focus, h).build();
            r = audio.requestAudioFocus(demande);
        } else r = audio.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        return r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void connecter() {
        h.removeCallbacks(relance);
        liberer();
        publier(CONNEXION);
        mp = new MediaPlayer();
        mp.setAudioAttributes(attributs());
        mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        mp.setOnPreparedListener(p -> { if (p != mp) return; essais = 0; p.start(); publier(LECTURE); });
        mp.setOnErrorListener((p, a, b) -> { if (p == mp) reessayer(); return true; });
        mp.setOnCompletionListener(p -> { if (p == mp) reessayer(); });
        try {
            mp.setDataSource(this, Uri.parse(getString(R.string.radio_url)));
            mp.prepareAsync();
        } catch (Exception e) { reessayer(); }
    }

    /** Comptage anonyme des auditeurs : un appareil, un jour, une tranche de 5 minutes. */
    private void compter() {
        h.removeCallbacks(comptage);
        if (etat != LECTURE) return;
        h.postDelayed(comptage, 60000);
        java.util.Calendar c = Rappels.abidjan();
        String jour = String.format(java.util.Locale.ROOT, "%04d%02d%02d", c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH));
        String t = jour + String.format(java.util.Locale.ROOT, "%02d%02d", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE) / 5 * 5);
        if (t.equals(tranche)) return;
        tranche = t;
        android.content.SharedPreferences p = Rappels.prefs(this);
        java.util.List<String> cles = new java.util.ArrayList<>();
        if (!p.getBoolean("radioVu", false)) cles.add("appareils");
        if (!jour.equals(p.getString("radioJour", ""))) cles.add("jour-" + jour);
        cles.add("ecoute-" + t);
        cles.add("temps-" + jour);
        p.edit().putBoolean("radioVu", true).putString("radioJour", jour).apply();
        boolean lieu = !jour.equals(p.getString("radioLieu", ""));
        new Thread(() -> {
            for (String k : cles) compte(this, k);
            if (lieu) lieu(jour);
        }).start();
    }

    private static final java.util.List<String> PAYS = java.util.Arrays.asList(
            "CI BF ML SN GN TG BJ NE GH LR NG CM GA CG CD CF TD MA TN DZ FR BE CH IT ES DE GB CA US".split(" "));
    private static final java.util.List<String> VILLES = java.util.Arrays.asList(
            "abidjan yamoussoukro bouake daloa man biankouma danane zouan-hounien duekoue guiglo san-pedro korhogo gagnoa divo soubre abengourou odienne seguela bondoukou touba".split(" "));

    /** Pays et grande ville approximatifs, une fois par jour : seuls des compteurs augmentent. */
    private void lieu(String jour) {
        try {
            java.net.HttpURLConnection x = (java.net.HttpURLConnection) new java.net.URL("https://get.geojs.io/v1/ip/geo.json").openConnection();
            x.setConnectTimeout(8000); x.setReadTimeout(8000);
            java.util.Scanner lecture = new java.util.Scanner(x.getInputStream(), "UTF-8").useDelimiter("\\A");
            org.json.JSONObject g = new org.json.JSONObject(lecture.next());
            x.disconnect();
            String pays = g.optString("country_code");
            if (pays.isEmpty()) return;
            Rappels.prefs(this).edit().putString("radioLieu", jour).apply();
            if (!PAYS.contains(pays)) pays = "XX";
            compte(this, "pays-" + pays); compte(this, "pays-" + jour + "-" + pays);
            if (pays.equals("CI")) {
                String v = java.text.Normalizer.normalize(g.optString("city"), java.text.Normalizer.Form.NFD)
                        .replaceAll("\\p{M}", "").toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
                if (!VILLES.contains(v)) v = "autres";
                compte(this, "ville-" + v); compte(this, "ville-" + jour + "-" + v);
            }
        } catch (Exception ignored) {}
    }

    /** Version d'essai : rien n'est envoyé, pour ne pas fausser les statistiques. */
    static boolean essai(Context c) {
        return (c.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    }

    private static void compte(Context c, String k) {
        if (essai(c)) { android.util.Log.i("CEFSTV", "essai, non envoye : radio-" + k); return; }
        try {
            java.net.HttpURLConnection x = (java.net.HttpURLConnection) new java.net.URL("https://abacus.jasoncameron.dev/hit/cefstv-kpan/radio-" + k).openConnection();
            x.setConnectTimeout(8000); x.setReadTimeout(8000);
            x.getResponseCode();
            x.disconnect();
        } catch (Exception ignored) {}
    }

    /** Réseau coupé : quelques nouvelles tentatives, de plus en plus espacées, puis message d'erreur. */
    private void reessayer() {
        if (++essais > ESSAIS_MAX) { arreter(ERREUR); return; }
        publier(CONNEXION);
        h.removeCallbacks(relance);
        h.postDelayed(relance, essais * 2000L);
    }

    private void liberer() {
        if (mp == null) return;
        MediaPlayer p = mp; mp = null;
        p.setOnPreparedListener(null); p.setOnErrorListener(null); p.setOnCompletionListener(null);
        p.release();
    }

    @SuppressWarnings("deprecation")
    private void arreter(int fin) {
        h.removeCallbacks(relance);
        liberer();
        if (Build.VERSION.SDK_INT >= 26) { if (demande != null) audio.abandonAudioFocusRequest(demande); }
        else audio.abandonAudioFocus(focus);
        if (recepteurActif) { unregisterReceiver(casque); recepteurActif = false; }
        publier(fin);
        session.setActive(false);
        stopForeground(true);
        stopSelf();
    }

    private void publier(int e) {
        etat = e;
        int s = e == LECTURE ? PlaybackState.STATE_PLAYING : e == CONNEXION ? PlaybackState.STATE_BUFFERING : PlaybackState.STATE_STOPPED;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_STOP | PlaybackState.ACTION_PLAY_PAUSE)
                .setState(s, PlaybackState.PLAYBACK_POSITION_UNKNOWN, e == LECTURE ? 1f : 0f).build());
        if (e == LECTURE) compter(); else h.removeCallbacks(comptage);
        if (e == LECTURE) getSystemService(NotificationManager.class).notify(NOTIF, notification());
        if (ecouteur != null) ecouteur.radio(e);
    }

    @SuppressWarnings("deprecation")
    private Notification notification() {
        PendingIntent ouvrir = PendingIntent.getActivity(this, 51, new Intent(this, MainActivity.class)
                .putExtra("radio", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent couper = PendingIntent.getService(this, 52, new Intent(this, Radio.class).setAction(STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CANAL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_radio).setLargeIcon(pochette).setColor(0xFFD3352A)
                .setContentTitle(getString(R.string.radio_nom))
                .setContentText(getString(etat == LECTURE ? R.string.radio_lecture : R.string.radio_connexion))
                .setContentIntent(ouvrir).setOngoing(true).setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stop), getString(R.string.radio_arreter), couper).build())
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0));
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    @Override
    public void onDestroy() {
        h.removeCallbacks(relance);
        liberer();
        if (recepteurActif) { unregisterReceiver(casque); recepteurActif = false; }
        session.release();
        if (etat == LECTURE || etat == CONNEXION) { etat = ARRET; if (ecouteur != null) ecouteur.radio(ARRET); }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}

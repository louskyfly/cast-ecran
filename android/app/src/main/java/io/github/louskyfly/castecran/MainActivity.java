package io.github.louskyfly.castecran;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

/**
 * Émetteur Cast Écran : saisie du code de la tablette, demande
 * MediaProjection, puis le service au premier plan fait le reste.
 */
public class MainActivity extends Activity {

    private static final int REQUEST_CAPTURE = 1001;
    /** Réveil automatique : la tablette cherche ce téléphone. */
    public static final String EXTRA_AUTO_WAKE = "auto-wake";

    private EditText codeInput;
    private TextView statusView;
    private Button shareButton;
    private Button veilButton;
    private Button stopButton;
    private Button controlButton;
    private Button forgetButton;
    private Button listenButton;
    private TextView controlStatusView;
    private TextView updateStatusView;
    private Button updateButton;
    private Button checkUpdateButton;
    private Updater updater;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private String pendingUpdateUrl;
    private long pendingUpdateVersionCode = -1;
    /** Vérification périodique tant que l'app est ouverte : 6 heures. */
    private static final long UPDATE_CHECK_PERIOD_MS = 6L * 60 * 60 * 1000;
    private final Runnable periodicUpdateCheck = new Runnable() {
        @Override
        public void run() {
            checkForUpdate(false);
            mainHandler.postDelayed(this, UPDATE_CHECK_PERIOD_MS);
        }
    };

    private static final String PREFS = "cast-ecran";
    private static final String PREF_CODE = "code-appairage";
    private FrameLayout veil;
    private PowerManager.WakeLock veilWakeLock;
    private boolean casting = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF050505);
        int pad = dp(24);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Cast Écran");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(32);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Envoie l'écran de ce téléphone vers la tablette, "
                + "et laisse la tablette le contrôler au toucher. "
                + "La première fois, tape le code à 6 chiffres affiché sur la tablette. "
                + "Ensuite il est mémorisé : plus rien à taper.");
        sub.setTextColor(0xFFA8A8A8);
        sub.setTextSize(16);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(10);
        subLp.bottomMargin = dp(26);
        root.addView(sub, subLp);

        codeInput = new EditText(this);
        codeInput.setHint("000000");
        codeInput.setHintTextColor(0xFF555555);
        codeInput.setTextColor(0xFFFFFFFF);
        codeInput.setTextSize(38);
        codeInput.setGravity(Gravity.CENTER);
        codeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        codeInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        codeInput.setBackgroundColor(0xFF141414);
        codeInput.setPadding(dp(12), dp(16), dp(12), dp(16));
        String savedCode = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(PREF_CODE, null);
        if (savedCode != null && savedCode.length() == 6) {
            codeInput.setText(savedCode);
        }
        root.addView(codeInput);

        statusView = new TextView(this);
        statusView.setText(savedCode != null
                ? "Appairé à ta tablette : touche « Partager mon écran », "
                        + "la connexion se fait toute seule."
                : "Tape le code affiché sur la tablette, une seule fois.");
        statusView.setTextColor(0xFFC9C9C9);
        statusView.setTextSize(16);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = dp(18);
        statusLp.bottomMargin = dp(18);
        root.addView(statusView, statusLp);

        shareButton = makeButton("Partager mon écran", true);
        shareButton.setOnClickListener(v -> askCapture());
        root.addView(shareButton);

        veilButton = makeButton("🌑 Écran noir total", false);
        veilButton.setVisibility(View.GONE);
        veilButton.setOnClickListener(v -> toggleBlackTotal());
        root.addView(veilButton, topMargin());

        stopButton = makeButton("Arrêter le partage", false);
        stopButton.setVisibility(View.GONE);
        stopButton.setOnClickListener(v -> stopCast());
        root.addView(stopButton, topMargin());

        controlStatusView = new TextView(this);
        controlStatusView.setTextColor(0xFFC9C9C9);
        controlStatusView.setTextSize(16);
        LinearLayout.LayoutParams controlLp = topMargin();
        controlLp.topMargin = dp(26);
        root.addView(controlStatusView, controlLp);

        controlButton = makeButton("Activer le contrôle depuis la tablette", false);
        controlButton.setOnClickListener(v -> openAccessibilitySettings());
        root.addView(controlButton, topMargin());

        TextView controlHelp = new TextView(this);
        controlHelp.setText("Le contrôle se fait par l'accessibilité Android, "
                + "à activer une seule fois : touche le bouton ci-dessus, "
                + "cherche « Cast Écran » dans la liste (souvent dans "
                + "« Applications installées »), puis active l'interrupteur. "
                + "Ensuite, toucher l'image sur la tablette touchera ce téléphone. "
                + "Sans cette activation, la tablette voit l'écran mais ne peut pas le contrôler.");
        controlHelp.setTextColor(0xFF8A8A8A);
        controlHelp.setTextSize(14);
        root.addView(controlHelp, topMargin());

        listenButton = makeButton("", false);
        listenButton.setOnClickListener(v -> toggleListening());
        LinearLayout.LayoutParams listenLp = topMargin();
        listenLp.topMargin = dp(26);
        root.addView(listenButton, listenLp);

        TextView listenHelp = new TextView(this);
        listenHelp.setText("Réveil automatique : quand tu ouvres le site sur la "
                + "tablette, ce téléphone réagit tout seul, l'app s'ouvre et la "
                + "demande de partage d'écran apparaît. Android impose quand même "
                + "de toucher « Commencer » sur sa fenêtre : aucune app ne peut "
                + "accepter à ta place, c'est une protection du système. "
                + "Si le cast tourne déjà, la reconnexion est immédiate, sans "
                + "rien toucher. L'écoute est légère (notification discrète "
                + "« Cast Écran prêt ») et se coupe ici ou dans la notification. "
                + "Téléphone verrouillé ou app fermée de force par Android : "
                + "tu recevras la notification de réveil, un toucher dessus "
                + "lance la même chose.");
        listenHelp.setTextColor(0xFF8A8A8A);
        listenHelp.setTextSize(14);
        root.addView(listenHelp, topMargin());

        forgetButton = makeButton("Oublier l'appairage", false);
        forgetButton.setVisibility(savedCode != null ? View.VISIBLE : View.GONE);
        forgetButton.setOnClickListener(v -> forgetPairing());
        root.addView(forgetButton, topMargin());

        updater = new Updater(this);

        updateStatusView = new TextView(this);
        updateStatusView.setText("Version installée : " + updater.installedVersionName()
                + ". L'app vérifie toute seule si une nouvelle version existe "
                + "(au lancement, puis toutes les 6 heures tant qu'elle est ouverte).");
        updateStatusView.setTextColor(0xFFC9C9C9);
        updateStatusView.setTextSize(16);
        LinearLayout.LayoutParams updateLp = topMargin();
        updateLp.topMargin = dp(26);
        root.addView(updateStatusView, updateLp);

        updateButton = makeButton("⬆️ Mettre à jour", true);
        updateButton.setVisibility(View.GONE);
        updateButton.setOnClickListener(v -> startUpdateDownload());
        root.addView(updateButton, topMargin());

        checkUpdateButton = makeButton("Vérifier les mises à jour", false);
        checkUpdateButton.setOnClickListener(v -> checkForUpdate(true));
        root.addView(checkUpdateButton, topMargin());

        TextView updateHelp = new TextView(this);
        updateHelp.setText("Mise à jour sans repasser par le navigateur : quand une "
                + "nouvelle version est publiée, le bouton « Mettre à jour » apparaît "
                + "ici, le téléchargement se fait dans l'app, et Android ouvre sa "
                + "fenêtre d'installation. Vérité : hors Play Store, aucune app ne "
                + "peut se mettre à jour en silence, Android te demandera toujours "
                + "de confirmer, et la première fois d'autoriser Cast Écran à "
                + "installer des applis. L'appairage et le contrôle activé sont "
                + "conservés après la mise à jour. Le site de la tablette, lui, se "
                + "met à jour tout seul à chaque ouverture.");
        updateHelp.setTextColor(0xFF8A8A8A);
        updateHelp.setTextSize(14);
        root.addView(updateHelp, topMargin());

        TextView security = new TextView(this);
        security.setText("🔒 Sécurité : le code ne sert qu'une fois, ensuite "
                + "tes appareils se reconnaissent tout seuls. Mais qui a ce code "
                + "peut voir et contrôler ce téléphone : ne le partage avec personne. "
                + "Le contrôle ne marche que si tu l'actives toi-même ci-dessus.");
        security.setTextColor(0xFF8A8A8A);
        security.setTextSize(14);
        root.addView(security, topMargin());

        TextView note = new TextView(this);
        note.setText("Écran noir total : luminosité physique au minimum, touches de ce "
                + "téléphone bloquées, et la tablette continue de voir et contrôler. "
                + "Double touche l'écran pour ressortir, ou ressors depuis la tablette. "
                + "Un vrai écran éteint pendant le cast est impossible sans root : "
                + "Android coupe la capture quand l'écran s'éteint.");
        note.setTextColor(0xFF8A8A8A);
        note.setTextSize(14);
        LinearLayout.LayoutParams noteLp = topMargin();
        noteLp.topMargin = dp(26);
        root.addView(note, noteLp);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF050505);
        scroll.addView(root);

        FrameLayout frame = new FrameLayout(this);
        frame.addView(scroll);

        veil = new FrameLayout(this);
        veil.setBackgroundColor(0xFF000000);
        veil.setVisibility(View.GONE);
        TextView veilHint = new TextView(this);
        veilHint.setText("Écran noir total\ndouble toucher pour ressortir");
        veilHint.setTextColor(0xFF1C1C1C);
        veilHint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams hintLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        veil.addView(veilHint, hintLp);
        veil.setOnClickListener(v -> hideVeil());
        frame.addView(veil, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        setContentView(frame);
        refreshListenButton();
        // Mise à jour intégrée : vérification au lancement, puis périodique.
        checkForUpdate(false);
        mainHandler.postDelayed(periodicUpdateCheck, UPDATE_CHECK_PERIOD_MS);
        ListenerService.startIfEnabled(this);
        handleAutoWake(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAutoWake(intent);
    }

    /**
     * Réveil automatique : la tablette cherche ce téléphone, on lance
     * directement la demande de partage. Reste le toucher « Commencer »
     * sur la fenêtre Android, imposé par le système.
     */
    private void handleAutoWake(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_AUTO_WAKE, false)) return;
        intent.removeExtra(EXTRA_AUTO_WAKE);
        if (CastService.isRunning()) {
            setStatus("Cast déjà en cours : la tablette se reconnecte toute seule.");
            return;
        }
        String code = ListenerService.savedCode(this);
        if (code == null) {
            setStatus("Ta tablette cherche ce téléphone, mais aucun appairage "
                    + "n'est mémorisé : tape le code affiché sur la tablette.");
            return;
        }
        codeInput.setText(code);
        setStatus("Ta tablette cherche ce téléphone : touche « Commencer » "
                + "sur la fenêtre Android pour lancer le cast.");
        askCapture();
    }

    /** Vérifie la release GitHub ; manual = bouton touché par Lou. */
    private void checkForUpdate(boolean manual) {
        if (updater == null) return;
        if (manual) {
            updateStatusView.setText("Vérification des mises à jour…");
        }
        updater.checkForUpdate(mainHandler, (available, remoteCode, downloadUrl, message) -> {
            if (isFinishing() || isDestroyed()) return;
            pendingUpdateUrl = available ? downloadUrl : null;
            pendingUpdateVersionCode = available ? remoteCode : -1;
            updateButton.setVisibility(available ? View.VISIBLE : View.GONE);
            // En vérification automatique, on n'écrase pas un message de
            // cast en cours pour dire « à jour » ; on ne parle que si une
            // nouvelle version existe, ou si Lou a demandé la vérification.
            if (available || manual) {
                updateStatusView.setText(message);
            }
        });
    }

    private void startUpdateDownload() {
        if (pendingUpdateUrl == null) {
            checkForUpdate(true);
            return;
        }
        updateButton.setEnabled(false);
        updateStatusView.setText("Téléchargement de la mise à jour…");
        updater.downloadUpdate(pendingUpdateUrl, pendingUpdateVersionCode, mainHandler,
                new Updater.ProgressCallback() {
                    @Override
                    public void onProgress(int percent, String message) {
                        updateStatusView.setText(message);
                    }

                    @Override
                    public void onDone(File apkFile) {
                        updateButton.setEnabled(true);
                        boolean launched = updater.installUpdate(apkFile);
                        updateStatusView.setText(launched
                                ? "Mise à jour téléchargée : confirme l'installation "
                                        + "dans la fenêtre Android. L'app redémarrera "
                                        + "sur la nouvelle version, appairage conservé."
                                : "Mise à jour téléchargée. Android demande d'abord "
                                        + "d'autoriser Cast Écran à installer des applis : "
                                        + "active l'autorisation dans l'écran qui s'ouvre, "
                                        + "reviens ici et retouche « Mettre à jour » "
                                        + "(pas de nouveau téléchargement).");
                    }

                    @Override
                    public void onError(String message) {
                        updateButton.setEnabled(true);
                        updateStatusView.setText(message);
                    }
                });
    }

    private void toggleListening() {
        boolean target = !ListenerService.isListenEnabled(this);
        ListenerService.setListenEnabled(this, target);
        if (target) {
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(
                        new String[]{"android.permission.POST_NOTIFICATIONS"}, 1002);
            }
            ListenerService.startIfEnabled(this);
            setStatus(ListenerService.savedCode(this) != null
                    ? "Réveil automatique activé : ouvre le site sur la tablette, "
                            + "ce téléphone réagira tout seul. Il restera à toucher "
                            + "« Commencer » sur la fenêtre Android."
                    : "Réveil automatique activé. Il marchera dès le premier "
                            + "appairage avec le code de la tablette.");
        } else {
            ListenerService.stop(this);
            setStatus("Réveil automatique coupé. Pour caster, ouvre cette app "
                    + "et touche « Partager mon écran ».");
        }
        refreshListenButton();
    }

    private void refreshListenButton() {
        if (listenButton == null) return;
        listenButton.setText(ListenerService.isListenEnabled(this)
                ? "⏰ Réveil automatique : activé (couper)"
                : "⏰ Réveil automatique : coupé (activer)");
    }

    private Button makeButton(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(17);
        b.setAllCaps(false);
        if (primary) {
            b.setBackgroundColor(0xFFFFFFFF);
            b.setTextColor(0xFF000000);
        } else {
            b.setBackgroundColor(0xFF1A1A1A);
            b.setTextColor(0xFFFFFFFF);
        }
        b.setPadding(dp(16), dp(14), dp(16), dp(14));
        return b;
    }

    private LinearLayout.LayoutParams topMargin() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        return lp;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void askCapture() {
        String code = codeInput.getText().toString().trim();
        if (code.length() != 6) {
            setStatus("Le code fait 6 chiffres, comme celui affiché sur la tablette.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1002);
        }
        MediaProjectionManager manager =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            setStatus("Partage refusé ou annulé. Retouche « Partager mon écran » et accepte.");
            return;
        }
        String code = codeInput.getText().toString().trim();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(PREF_CODE, code).apply();
        forgetButton.setVisibility(View.VISIBLE);
        Intent service = new Intent(this, CastService.class);
        service.putExtra(CastService.EXTRA_CODE, code);
        service.putExtra(CastService.EXTRA_RESULT_CODE, resultCode);
        service.putExtra(CastService.EXTRA_DATA, data);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(service);
        } else {
            startService(service);
        }
        casting = true;
        // Pendant le cast, c'est CastService qui écoute : l'écoute de
        // réveil se coupe pour économiser la batterie.
        ListenerService.stop(this);
        shareButton.setEnabled(false);
        veilButton.setVisibility(View.VISIBLE);
        stopButton.setVisibility(View.VISIBLE);
        setStatus("Connexion à ta tablette…");
    }

    private void stopCast() {
        stopService(new Intent(this, CastService.class));
        casting = false;
        hideVeil();
        veilButton.setText("🌑 Écran noir total");
        shareButton.setEnabled(true);
        veilButton.setVisibility(View.GONE);
        stopButton.setVisibility(View.GONE);
        // L'écoute de réveil repart pour la prochaine ouverture tablette.
        ListenerService.startIfEnabled(this);
        setStatus("Partage arrêté. Tu peux relancer quand tu veux.");
    }

    /**
     * Écran noir total via le service : voile d'accessibilité transparent
     * (luminosité minimum + touches bloquées) si le contrôle est activé,
     * sinon luminosité système si Lou l'a autorisée. Sans ni l'un ni
     * l'autre, on ouvre l'autorisation « modifier les réglages système ».
     */
    private void toggleBlackTotal() {
        if (!casting) return;
        boolean target = !CastService.isBlackTotal();
        if (target && !isControlEnabled() && !Settings.System.canWrite(this)) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.parse("package:" + getPackageName()));
                startActivity(intent);
                setStatus("Autorise « Modifier les réglages système » pour Cast Écran, "
                        + "puis reviens et retouche « Écran noir total ». "
                        + "Ou active le contrôle ci-dessous, c'est encore mieux.");
            } catch (Exception e) {
                setStatus("Active le contrôle ci-dessous pour l'écran noir total.");
            }
            return;
        }
        Intent service = new Intent(this, CastService.class)
                .setAction(target ? CastService.ACTION_BLACK_ON : CastService.ACTION_BLACK_OFF);
        startService(service);
    }

    private void syncCastUi() {
        casting = CastService.isRunning();
        shareButton.setEnabled(!casting);
        veilButton.setVisibility(casting ? View.VISIBLE : View.GONE);
        stopButton.setVisibility(casting ? View.VISIBLE : View.GONE);
        veilButton.setText(CastService.isBlackTotal()
                ? "☀️ Sortir de l'écran noir total" : "🌑 Écran noir total");
        if (!casting) hideVeil();
    }

    private void showVeil() {
        veil.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams attrs = getWindow().getAttributes();
        attrs.screenBrightness = 0.01f;
        getWindow().setAttributes(attrs);
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            veilWakeLock = pm.newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK, "CastEcran:veil");
            veilWakeLock.acquire(4 * 60 * 60 * 1000L);
        } catch (Exception ignored) {
        }
    }

    private void hideVeil() {
        veil.setVisibility(View.GONE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams attrs = getWindow().getAttributes();
        attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        getWindow().setAttributes(attrs);
        if (veilWakeLock != null && veilWakeLock.isHeld()) veilWakeLock.release();
        veilWakeLock = null;
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            setStatus("Dans les réglages : cherche « Cast Écran » "
                    + "(souvent « Applications installées »), ouvre-le et active l'interrupteur. "
                    + "Puis reviens ici.");
        } catch (Exception e) {
            setStatus("Impossible d'ouvrir les réglages d'accessibilité. "
                    + "Va dans Réglages > Accessibilité > Applications installées > Cast Écran.");
        }
    }

    /** État réel du service d'accessibilité, lu dans les réglages Android. */
    private boolean isControlEnabled() {
        if (ControlService.isEnabled()) return true;
        try {
            String enabled = Settings.Secure.getString(
                    getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return enabled != null && enabled.contains(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    private void refreshControlStatus() {
        boolean enabled = isControlEnabled();
        controlStatusView.setText(enabled
                ? "🟢 Contrôle depuis la tablette : activé."
                : "⚪ Contrôle depuis la tablette : pas encore activé.");
        controlButton.setText(enabled
                ? "Contrôle activé (ouvrir les réglages)"
                : "Activer le contrôle depuis la tablette");
    }

    private void forgetPairing() {
        ListenerService.stop(this);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .remove(PREF_CODE).apply();
        codeInput.setText("");
        forgetButton.setVisibility(View.GONE);
        setStatus("Appairage oublié. Pour reconnecter, tape le nouveau code "
                + "affiché sur la tablette (bouton « Changer d'appareil » là-bas).");
    }

    private void setStatus(String text) {
        runOnUiThread(() -> statusView.setText(text));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshControlStatus();
        refreshListenButton();
        syncCastUi();
        CastService.setStatusListener(text -> {
            setStatus(text);
            runOnUiThread(this::syncCastUi);
        });
    }

    @Override
    protected void onPause() {
        CastService.setStatusListener(null);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacks(periodicUpdateCheck);
        hideVeil();
        super.onDestroy();
    }
}

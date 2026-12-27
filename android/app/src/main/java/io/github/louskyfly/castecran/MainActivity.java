package io.github.louskyfly.castecran;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Émetteur Cast Écran : saisie du code de la tablette, demande
 * MediaProjection, puis le service au premier plan fait le reste.
 */
public class MainActivity extends Activity {

    private static final int REQUEST_CAPTURE = 1001;

    private EditText codeInput;
    private TextView statusView;
    private Button shareButton;
    private Button veilButton;
    private Button stopButton;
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
        sub.setText("Envoie l'écran de ce téléphone vers la tablette. "
                + "Ouvre le site Cast Écran sur la tablette, touche « Recevoir », "
                + "puis tape ici le code à 6 chiffres affiché.");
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
        root.addView(codeInput);

        statusView = new TextView(this);
        statusView.setText("Tape le code affiché sur la tablette.");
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

        veilButton = makeButton("🌑 Écran noir", false);
        veilButton.setVisibility(View.GONE);
        veilButton.setOnClickListener(v -> showVeil());
        root.addView(veilButton, topMargin());

        stopButton = makeButton("Arrêter le partage", false);
        stopButton.setVisibility(View.GONE);
        stopButton.setOnClickListener(v -> stopCast());
        root.addView(stopButton, topMargin());

        TextView note = new TextView(this);
        note.setText("Écran noir : le téléphone reste allumé mais n'affiche rien, "
                + "comme éteint, et le cast continue. Touche l'écran pour ressortir. "
                + "Un vrai écran éteint pendant le cast est impossible, même en app native "
                + "sans root : Android coupe la capture quand l'écran s'éteint.");
        note.setTextColor(0xFF8A8A8A);
        note.setTextSize(14);
        LinearLayout.LayoutParams noteLp = topMargin();
        noteLp.topMargin = dp(26);
        root.addView(note, noteLp);

        FrameLayout frame = new FrameLayout(this);
        frame.addView(root);

        veil = new FrameLayout(this);
        veil.setBackgroundColor(0xFF000000);
        veil.setVisibility(View.GONE);
        TextView veilHint = new TextView(this);
        veilHint.setText("Cast en cours\ntoucher pour ressortir");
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
        shareButton.setEnabled(false);
        veilButton.setVisibility(View.VISIBLE);
        stopButton.setVisibility(View.VISIBLE);
        setStatus("Connexion à la tablette (code " + code + ")…");
    }

    private void stopCast() {
        stopService(new Intent(this, CastService.class));
        casting = false;
        hideVeil();
        shareButton.setEnabled(true);
        veilButton.setVisibility(View.GONE);
        stopButton.setVisibility(View.GONE);
        setStatus("Partage arrêté. Tu peux relancer quand tu veux.");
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

    private void setStatus(String text) {
        runOnUiThread(() -> statusView.setText(text));
    }

    @Override
    protected void onResume() {
        super.onResume();
        CastService.setStatusListener(text -> {
            setStatus(text);
            if (text.startsWith("En direct")) {
                runOnUiThread(() -> {
                    casting = true;
                    shareButton.setEnabled(false);
                    veilButton.setVisibility(View.VISIBLE);
                    stopButton.setVisibility(View.VISIBLE);
                });
            }
        });
    }

    @Override
    protected void onPause() {
        CastService.setStatusListener(null);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        hideVeil();
        super.onDestroy();
    }
}

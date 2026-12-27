package io.github.louskyfly.castecran;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mise à jour intégrée : l'APK vérifie la release GitHub « apk-latest »
 * de louskyfly/cast-ecran, compare le versionCode publié (marqueur
 * « cast-version-code: N » dans les notes de release, écrit par le
 * workflow à chaque build) avec celui installé, télécharge le nouvel
 * APK et lance l'installation Android.
 *
 * Vérité Android : hors Play Store, aucune app ne peut se mettre à jour
 * en silence. Android affichera toujours sa fenêtre d'installation à
 * confirmer, et la première fois il faut autoriser Cast Écran à
 * installer des applis. On ne contourne rien de tout ça.
 */
public class Updater {

    public static final String RELEASE_API_URL =
            "https://api.github.com/repos/louskyfly/cast-ecran/releases/tags/apk-latest";
    private static final String APK_ASSET_NAME = "cast-ecran.apk";
    private static final String UPDATE_FILE_NAME = "cast-ecran-update.apk";
    private static final Pattern VERSION_CODE_PATTERN =
            Pattern.compile("cast-version-code:\\s*(\\d+)");

    private static final String PREFS = "cast-ecran";
    private static final String PREF_DOWNLOADED_VERSION = "update-downloaded-version";

    public interface CheckCallback {
        /** Appelé sur le fil principal. */
        void onResult(boolean updateAvailable, long remoteVersionCode,
                      String downloadUrl, String message);
    }

    public interface ProgressCallback {
        /** Appelé sur le fil principal. percent = -1 si inconnu. */
        void onProgress(int percent, String message);
        void onDone(File apkFile);
        void onError(String message);
    }

    private final Context context;
    private boolean checking = false;
    private boolean downloading = false;

    public Updater(Context context) {
        this.context = context.getApplicationContext();
    }

    /** versionCode réellement installé, lu dans le package Android. */
    public long installedVersionCode() {
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= 28) return info.getLongVersionCode();
            //noinspection deprecation
            return info.versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            return BuildConfig.VERSION_CODE;
        }
    }

    public String installedVersionName() {
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            return info.versionName != null ? info.versionName : BuildConfig.VERSION_NAME;
        } catch (PackageManager.NameNotFoundException e) {
            return BuildConfig.VERSION_NAME;
        }
    }

    /**
     * Vérifie la dernière release GitHub sur un fil de fond.
     * Ne bloque jamais l'interface, échec réseau = message calme.
     */
    public void checkForUpdate(android.os.Handler mainHandler, CheckCallback callback) {
        if (checking) return;
        checking = true;
        new Thread(() -> {
            boolean available = false;
            long remoteCode = -1;
            String downloadUrl = null;
            String message;
            try {
                JSONObject release = fetchJson(RELEASE_API_URL);
                String body = release.optString("body", "");
                Matcher matcher = VERSION_CODE_PATTERN.matcher(body);
                if (matcher.find()) {
                    remoteCode = Long.parseLong(matcher.group(1));
                }
                JSONArray assets = release.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject asset = assets.optJSONObject(i);
                        if (asset != null
                                && APK_ASSET_NAME.equals(asset.optString("name"))) {
                            downloadUrl = asset.optString("browser_download_url", null);
                            break;
                        }
                    }
                }
                long installed = installedVersionCode();
                if (downloadUrl == null) {
                    message = "Vérification des mises à jour : aucun APK trouvé "
                            + "dans la dernière release GitHub.";
                } else if (remoteCode > 0) {
                    available = remoteCode > installed;
                    message = available
                            ? "Nouvelle version disponible ! Touche « Mettre à jour » : "
                                    + "le téléchargement se fait ici, puis Android te "
                                    + "demandera de confirmer l'installation. C'est "
                                    + "obligatoire hors Play Store, aucune app ne peut "
                                    + "se mettre à jour en silence."
                            : "Cast Écran est à jour (version " + installedVersionName() + ").";
                } else {
                    // Ancienne release sans marqueur de version : repli sur la
                    // date de publication, avec une marge large pour ne pas
                    // proposer de réinstaller le build déjà installé.
                    long publishedAt = parseGithubDate(release.optString("published_at", ""));
                    available = publishedAt > BuildConfig.BUILD_TIME_MS + 15 * 60 * 1000L;
                    message = available
                            ? "Nouvelle version disponible ! Touche « Mettre à jour », "
                                    + "puis confirme l'installation dans la fenêtre Android."
                            : "Cast Écran est à jour (version " + installedVersionName() + ").";
                }
            } catch (Exception e) {
                message = "Vérification des mises à jour impossible pour le moment "
                        + "(pas de réseau ?). L'app continue normalement.";
            }
            checking = false;
            final boolean fAvailable = available;
            final long fRemoteCode = remoteCode;
            final String fDownloadUrl = downloadUrl;
            final String fMessage = message;
            mainHandler.post(() -> callback.onResult(
                    fAvailable, fRemoteCode, fDownloadUrl, fMessage));
        }, "cast-update-check").start();
    }

    /**
     * Télécharge l'APK de mise à jour dans le dossier privé de l'app.
     * Si le fichier de cette version est déjà là, on ne retélécharge pas
     * (utile après le détour par l'autorisation d'installation).
     */
    public void downloadUpdate(String downloadUrl, long remoteVersionCode,
                               android.os.Handler mainHandler, ProgressCallback callback) {
        if (downloading) return;
        File target = updateFile();
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (target.exists() && target.length() > 0
                && remoteVersionCode > 0
                && prefs.getLong(PREF_DOWNLOADED_VERSION, -1) == remoteVersionCode) {
            mainHandler.post(() -> callback.onDone(target));
            return;
        }
        downloading = true;
        new Thread(() -> {
            try {
                HttpURLConnection conn = openConnection(downloadUrl);
                int total = conn.getContentLength();
                int downloaded = 0;
                int lastPercent = -1;
                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(target)) {
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                        downloaded += read;
                        int percent = total > 0 ? (int) (100L * downloaded / total) : -1;
                        if (percent != lastPercent) {
                            lastPercent = percent;
                            final int fPercent = percent;
                            mainHandler.post(() -> callback.onProgress(fPercent,
                                    percent >= 0
                                            ? "Téléchargement de la mise à jour… " + percent + " %"
                                            : "Téléchargement de la mise à jour…"));
                        }
                    }
                } finally {
                    conn.disconnect();
                }
                if (target.length() == 0) throw new IllegalStateException("fichier vide");
                prefs.edit().putLong(PREF_DOWNLOADED_VERSION, remoteVersionCode).apply();
                downloading = false;
                mainHandler.post(() -> callback.onDone(target));
            } catch (Exception e) {
                downloading = false;
                //noinspection ResultOfMethodCallIgnored
                target.delete();
                mainHandler.post(() -> callback.onError(
                        "Téléchargement de la mise à jour raté (réseau ?). "
                                + "Retouche « Mettre à jour » pour réessayer."));
            }
        }, "cast-update-download").start();
    }

    /**
     * Lance l'installation Android de l'APK téléchargé.
     * Retourne false si Android exige d'abord l'autorisation
     * « installer des applis inconnues » pour Cast Écran : dans ce cas
     * on ouvre le réglage exact, et Lou retouchera « Mettre à jour »
     * au retour (le fichier déjà téléchargé sera réutilisé).
     */
    public boolean installUpdate(File apkFile) {
        if (Build.VERSION.SDK_INT >= 26
                && !context.getPackageManager().canRequestPackageInstalls()) {
            Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + context.getPackageName()));
            settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(settings);
            return false;
        }
        Uri uri = FileProvider.getUriForFile(
                context, context.getPackageName() + ".fileprovider", apkFile);
        Intent install = new Intent(Intent.ACTION_VIEW);
        install.setDataAndType(uri, "application/vnd.android.package-archive");
        install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        context.startActivity(install);
        return true;
    }

    private File updateFile() {
        File dir = context.getExternalFilesDir(null);
        if (dir == null) dir = context.getFilesDir();
        return new File(dir, UPDATE_FILE_NAME);
    }

    private JSONObject fetchJson(String url) throws Exception {
        HttpURLConnection conn = openConnection(url);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line);
            return new JSONObject(sb.toString());
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection openConnection(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("User-Agent", "CastEcran-Android");
        conn.setInstanceFollowRedirects(true);
        return conn;
    }

    private long parseGithubDate(String iso) {
        try {
            SimpleDateFormat format =
                    new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("UTC"));
            return format.parse(iso).getTime();
        } catch (Exception e) {
            return -1;
        }
    }
}

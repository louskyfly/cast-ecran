# Cast Écran

L'écran du téléphone sur la tablette, en direct, contrôlable au toucher, sans compte.

- **Tablette** : ce site, bouton « Recevoir et contrôler sur la tablette ». La première fois, un code à 6 chiffres s'affiche. Ensuite il est mémorisé : connexion automatique, plein écran, toucher l'image contrôle le téléphone.
- **Téléphone** : l'**APK Cast Écran** (émetteur natif). Code tapé une seule fois, puis mémorisé. « Partager mon écran », on accepte, et le contrôle s'active une fois dans l'accessibilité Android.

## Utilisation

1. Sur la **tablette** : ouvrir https://louskyfly.github.io/cast-ecran/, choisir « Recevoir et contrôler sur la tablette ». Un code à 6 chiffres s'affiche, une seule fois.
2. Sur le **téléphone** : installer l'APK (autoriser l'installation depuis le navigateur), l'ouvrir, taper le code, toucher « Partager mon écran », accepter la fenêtre Android.
3. Dans l'APK, toucher **« Activer le contrôle depuis la tablette »** une fois : les réglages d'accessibilité Android s'ouvrent, chercher « Cast Écran » (souvent « Applications installées »), activer l'interrupteur, revenir dans l'APK. L'état activé / non activé est affiché dans l'APK et sur la tablette.
4. L'écran du téléphone apparaît sur la tablette. **Premier toucher sur l'image = plein écran bord à bord.** Ensuite : toucher = tap sur le téléphone, glisser = swipe, appui long = appui long, barre discrète en bas pour retour / accueil / récentes / plein écran.
5. Les fois suivantes : ouvrir le site sur la tablette (connexion automatique, aucun code), ouvrir l'APK et toucher « Partager mon écran ». Android demande quand même d'accepter le partage d'écran à chaque session, c'est une règle du système, impossible à enlever. Le code, lui, n'est plus jamais à retaper.
6. Pour changer de téléphone ou repartir de zéro : « Changer d'appareil » sur la tablette (nouveau code) et « Oublier l'appairage » dans l'APK.

Les deux appareils sur le **même Wi-Fi** donnent la meilleure fluidité et le plus petit délai. Pas de son pour l'instant, image seulement.

Télécharger l'APK : https://github.com/louskyfly/cast-ecran/releases/download/apk-latest/cast-ecran.apk
Il est reconstruit automatiquement par GitHub Actions à chaque push sur `main` (release `apk-latest`).

## Sécurité, simplement

- Le code ne sert qu'une fois, ensuite les deux appareils se reconnaissent tout seuls (code mémorisé dans le navigateur de la tablette et dans l'APK).
- **Qui a ce code peut voir et contrôler le téléphone : ne le partage avec personne.** En cas de doute, « Changer d'appareil » sur la tablette crée un nouveau code et l'ancien ne sert plus.
- Le contrôle ne marche que si Lou l'a activé lui-même dans l'accessibilité Android. Sans activation, la tablette voit l'écran mais ses touches ne font rien, et elle l'affiche.
- Le service d'accessibilité ne lit pas le contenu de l'écran (`canRetrieveWindowContent=false`) : il exécute uniquement les gestes reçus.
- Aucune donnée stockée sur un serveur : le flux vidéo va directement du téléphone à la tablette, seuls l'échange de connexion et les commandes tactiles transitent par le broker MQTT public.

## Image quasi instantanée : ce qui est fait, et la vérité

Réglages basse latence appliqués des deux côtés :

- **Capture 60 i/s**, résolution plafonnée à 1080 px de large : fluidité et réactivité privilégiées sur la netteté.
- **Encodage matériel préféré**, codec **H.264 en premier** (offre SDP réordonnée côté téléphone, préférence de codecs côté tablette), VP8 en secours.
- **Débit adapté** : 1,5 à 10 Mbit/s, 60 i/s visées, et si le Wi-Fi faiblit, WebRTC baisse la résolution en gardant la fluidité (`MAINTAIN_FRAMERATE`) au lieu de saccader.
- **Aucun buffer côté tablette** : `playoutDelayHint = 0` et `jitterBufferTarget = 0`, les images sont affichées dès leur arrivée.
- **Commandes tactiles immédiates** : chaque toucher part tout de suite par MQTT, sans regroupement ni attente.
- **Délai estimé affiché** discrètement en haut à droite de l'image (« ≈ xx ms · yy i/s ») : moitié du temps aller-retour réseau + temps passé dans le buffer de réception. C'est une estimation, pas une mesure bout en bout exacte.

La vérité : sur le même Wi-Fi, l'image doit paraître quasi instantanée, mais le vrai zéro n'existe pas. Capture, encodage, Wi-Fi, décodage et affichage prennent chacun quelques millisecondes : compter **quelques dizaines de millisecondes** au total dans de bonnes conditions, davantage si le Wi-Fi est chargé ou les appareils éloignés de la box.

## Pourquoi un APK sur le téléphone

Constat réel sur le téléphone de Lou, Chrome Android : « Ce navigateur ne sait pas partager l'écran ». `getDisplayMedia` n'existe pas sur Chrome mobile, un site seul ne peut donc pas envoyer. L'envoi passe par un APK natif (MediaProjection), la réception reste sur le site. Le contrôle tactile passe aussi par l'APK : un site ne peut pas toucher l'écran d'un autre appareil, seul un service d'accessibilité Android le peut.

## Écran éteint : la vérité

Un vrai écran éteint pendant le cast est impossible, même en app native sans root : Android coupe la capture quand l'écran s'éteint ou que le téléphone se verrouille.

Le contournement intégré à l'APK : le bouton **« Écran noir »** recouvre le téléphone d'un voile noir plein écran, luminosité au minimum, et le garde éveillé (Wake Lock) sans rien afficher. Le cast et le contrôle continuent, le téléphone a l'air éteint. Toucher l'écran du téléphone pour ressortir du voile.

## Technique

- **Émetteur Android natif** (`android/`, Java/Gradle) : `MediaProjection` via `createScreenCaptureIntent`, service au premier plan de type `mediaProjection` avec notification (démarré avant la projection, règle Android 14+), capture `ScreenCapturerAndroid` 60 i/s vers une piste vidéo WebRTC, 1080 px max, paramètres d'envoi basse latence (voir ci-dessus).
- **Contrôle** : `ControlService`, service d'accessibilité (`canPerformGestures=true`, config `res/xml/accessibility_service_config.xml`). Reçoit `{"type":"control","action":"tap"|"longpress"|"swipe"|"back"|"home"|"recents", ...}` en coordonnées normalisées 0-1, exécute via `dispatchGesture` et `performGlobalAction`. Le téléphone répond `control-status` pour dire à la tablette si le contrôle est activé.
- **Appairage mémorisé** : code en `localStorage` côté tablette (avec drapeau « appairé » posé à la première connexion réussie, le code ne s'affiche alors plus), code en `SharedPreferences` côté APK, prérempli et reconnexion automatique. Réinitialisation : « Changer d'appareil » (tablette) / « Oublier l'appairage » (APK).
- **Librairie WebRTC** : `io.getstream:stream-webrtc-android:1.3.10`, fork maintenu de libwebrtc avec le même package `org.webrtc.*`. L'ancien `org.webrtc:google-webrtc` est mort depuis 2020 et ne résout plus sur les dépôts Gradle.
- **Signalisation et commandes** : MQTT public gratuit (broker EMQX, `wss://broker.emqx.io:8084/mqtt`), aucun compte, aucun coût. Topics `lou-cast-ecran/<code>/to-tablet` et `.../to-phone`, messages JSON offer/answer/ICE, `hello`, `control`, `control-status`. Côté site : MQTT.js via CDN. Côté APK : client Eclipse Paho. PeerJS a été écarté : parler son protocole depuis du natif est fragile et non documenté.
- **Récepteur web** : `RTCPeerConnection` standard, STUN Google gratuit, aucun serveur relais payant, plein écran sur le conteneur vidéo (image + barre de contrôle), coordonnées tactiles corrigées des bandes noires (`object-fit: contain`).
- PWA installable côté tablette (manifest + service worker réseau d'abord). Chemins relatifs, compatible GitHub Pages sous `/cast-ecran/`.

## Limites connues

- Le contrôle exige l'activation manuelle de l'accessibilité, une fois, par Lou. Certains écrans sécurisés (code PIN, empreinte, certaines applis bancaires, fenêtres `FLAG_SECURE`) ne sont ni capturables ni contrôlables : Android l'interdit, et c'est très bien ainsi.
- Pas de pincement à deux doigts (zoom) pour l'instant : un seul doigt, tap / swipe / appui long.
- Image seulement, pas de son du téléphone.
- Qualité, fluidité et délai dépendent du Wi-Fi. Sur deux réseaux différents, la connexion peut échouer (NAT strict) car aucun serveur relais TURN n'est utilisé.
- Le broker MQTT public est un service gratuit tiers : s'il tombe, la connexion et les commandes ne passent plus (le flux vidéo, lui, reste direct entre appareils).
- APK debug signé avec la clé debug : usage perso, pas de Play Store. À chaque nouveau build, réinstaller par-dessus garde l'app, l'appairage et l'activation d'accessibilité.
- Le voile noir n'éteint pas physiquement l'écran : sur dalle LCD, un léger rétroéclairage reste visible dans le noir complet. Sur OLED, le noir est quasi parfait.

# Cast Écran

L'écran du téléphone sur la tablette, en direct, sans compte.

- **Tablette** : ce site, bouton « Recevoir sur la tablette », un code à 6 chiffres s'affiche.
- **Téléphone** : l'**APK Cast Écran** (émetteur natif), on tape le code, « Partager mon écran », on accepte.

## Pourquoi un APK sur le téléphone

Constat réel sur le téléphone de Lou, Chrome Android : « Ce navigateur ne sait pas partager l'écran ». `getDisplayMedia` n'existe pas sur Chrome mobile, un site seul ne peut donc pas envoyer. L'envoi passe par un APK natif (MediaProjection), la réception reste sur le site.

Télécharger l'APK : https://github.com/louskyfly/cast-ecran/releases/download/apk-latest/cast-ecran.apk
Il est reconstruit automatiquement par GitHub Actions à chaque push sur `main` (release `apk-latest`).

## Utilisation

1. Sur la **tablette** : ouvrir https://louskyfly.github.io/cast-ecran/, choisir « Recevoir sur la tablette ». Un code à 6 chiffres s'affiche.
2. Sur le **téléphone** : installer l'APK (autoriser l'installation depuis le navigateur), l'ouvrir, taper le code, toucher « Partager mon écran », accepter la fenêtre Android.
3. L'écran du téléphone apparaît sur la tablette. Bouton « Plein écran » côté tablette.

Les deux appareils sur le **même Wi-Fi** donnent la meilleure fluidité. Pas de son pour l'instant, image seulement.

## Écran éteint : la vérité

Un vrai écran éteint pendant le cast est impossible, même en app native sans root : Android coupe la capture quand l'écran s'éteint ou que le téléphone se verrouille.

Le contournement intégré à l'APK : le bouton **« Écran noir »** recouvre le téléphone d'un voile noir plein écran, luminosité au minimum, et le garde éveillé (Wake Lock) sans rien afficher. Le cast continue, le téléphone a l'air éteint. Toucher l'écran pour ressortir.

## Technique

- **Émetteur Android natif** (`android/`, Java/Gradle) : `MediaProjection` via `createScreenCaptureIntent`, service au premier plan de type `mediaProjection` avec notification (démarré avant la projection, règle Android 14+), capture `ScreenCapturerAndroid` vers une piste vidéo WebRTC, résolution plafonnée à 1280 px de large, 30 i/s.
- **Librairie WebRTC** : `io.getstream:stream-webrtc-android:1.3.10`, fork maintenu de libwebrtc avec le même package `org.webrtc.*`. L'ancien `org.webrtc:google-webrtc` est mort depuis 2020 et ne résout plus sur les dépôts Gradle.
- **Signalisation** : MQTT public gratuit (broker EMQX, `wss://broker.emqx.io:8084/mqtt`), aucun compte, aucun coût. Topics `lou-cast-ecran/<code>/to-tablet` et `.../to-phone`, messages JSON offer/answer/ICE. Côté site : MQTT.js via CDN. Côté APK : client Eclipse Paho. PeerJS a été écarté : parler son protocole depuis du natif est fragile et non documenté.
- **Récepteur web** : `RTCPeerConnection` standard, STUN Google gratuit, aucun serveur relais payant.
- PWA installable côté tablette (manifest + service worker réseau d'abord). Chemins relatifs, compatible GitHub Pages sous `/cast-ecran/`.
- Aucune donnée stockée : le flux vidéo va directement du téléphone à la tablette, seul l'échange de connexion transite par le broker MQTT public. Le code à 6 chiffres est la seule protection : ne le partage pas, et touche « Nouveau code » après usage si tu veux.

## Limites connues

- Image seulement, pas de son du téléphone.
- Qualité et fluidité dépendent du Wi-Fi. Sur deux réseaux différents, la connexion peut échouer (NAT strict) car aucun serveur relais TURN n'est utilisé.
- Le broker MQTT public est un service gratuit tiers : s'il tombe, la connexion ne s'établit pas (le flux, lui, reste direct entre appareils).
- APK debug signé avec la clé debug : usage perso, pas de Play Store. À chaque nouveau build, réinstaller par-dessus garde l'app.
- Le voile noir n'éteint pas physiquement l'écran : sur dalle LCD, un léger rétroéclairage reste visible dans le noir complet. Sur OLED, le noir est quasi parfait.

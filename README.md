# Cast Écran

L'écran du téléphone sur la tablette, en direct, contrôlable au toucher, sans compte.

- **Tablette** : ce site, bouton « Recevoir et contrôler sur la tablette ». La première fois, un code à 6 chiffres s'affiche. Ensuite il est mémorisé : connexion automatique, plein écran, toucher l'image contrôle le téléphone.
- **Téléphone** : l'**APK Cast Écran** (émetteur natif). Code tapé une seule fois, puis mémorisé. « Partager mon écran », on accepte, et le contrôle s'active une fois dans l'accessibilité Android.

## Utilisation

1. Sur la **tablette** : ouvrir https://louskyfly.github.io/cast-ecran/, choisir « Recevoir et contrôler sur la tablette ». Un code à 6 chiffres s'affiche, une seule fois.
2. Sur le **téléphone** : installer l'APK (autoriser l'installation depuis le navigateur), l'ouvrir, taper le code, toucher « Partager mon écran », accepter la fenêtre Android.
3. Dans l'APK, toucher **« Activer le contrôle depuis la tablette »** une fois : les réglages d'accessibilité Android s'ouvrent, chercher « Cast Écran » (souvent « Applications installées »), activer l'interrupteur, revenir dans l'APK. L'état activé / non activé est affiché dans l'APK et sur la tablette.
4. L'écran du téléphone apparaît sur la tablette. **Premier toucher sur l'image = plein écran bord à bord.** Ensuite : toucher = tap sur le téléphone, glisser = swipe, appui long = appui long, barre verticale en verre dépoli sur le côté droit : retour / accueil / récentes, glisser haut et bas (vidéo suivante/précédente, Instagram/TikTok), boutons Instagram et YouTube (ouvrent l'appli officielle sur le téléphone, repli navigateur si absente, confirmation affichée sur la tablette), écran noir total, plein écran, et bouton éteindre le cast. La barre se fait discrète après quelques secondes ; toucher le bord droit la réveille sans toucher le téléphone.
5. Les fois suivantes, **réveil automatique** : ouvrir le site sur la tablette suffit. Le téléphone écoute en arrière-plan (notification discrète « Cast Écran prêt »), l'app s'ouvre toute seule et la demande de partage apparaît. Il reste à toucher **« Commencer »** sur la fenêtre Android : c'est une protection du système, aucune app ne peut accepter à la place de Lou, et on ne la contourne pas. Si le cast tourne déjà, la reconnexion est immédiate, sans rien toucher. Le code, lui, n'est plus jamais à retaper. L'écoute se coupe dans l'APK (bouton « Réveil automatique ») ou dans sa notification.
6. **Reconnexion** : fermer puis rouvrir la page tablette, revenir sur l'onglet ou retrouver le réseau relance automatiquement la recherche du téléphone. La tablette redemande la connexion toutes les 3 s tant qu'elle n'a pas d'image, le téléphone ferme son ancienne connexion et renvoie une offre fraîche à chaque demande (générations numérotées, restes d'anciennes connexions ignorés des deux côtés). Offre reçue mais pas d'image après 10 s : fermeture et nouvelle tentative. États affichés : « Recherche du téléphone… », « Téléphone trouvé, connexion en cours… », « Image reçue, en direct ».
7. Pour changer de téléphone ou repartir de zéro : « Changer d'appareil » sur la tablette (nouveau code) et « Oublier l'appairage » dans l'APK.

**Réseaux différents, par exemple au lycée : prévu.** Téléphone et tablette n'ont pas besoin du même Wi-Fi : la connexion passe par Internet, avec un relais TURN gratuit (Open Relay, ports 80 et 443 en TCP/TLS) pour traverser les réseaux séparés et les pare-feux d'école, et la signalisation passe par deux brokers MQTT en parallèle, dont un sur le port 443 qui ressemble à du web normal. Le délai sera un peu plus grand que sur le même Wi-Fi, mais visé quasi instantané, et la qualité baisse toute seule si le réseau du lycée rame, pour garder la fluidité. Vérité simple : si le Wi-Fi du lycée bloque tout sauf quelques sites autorisés, rien ne peut passer, aucune app ne peut contourner ça proprement. À tester sur place. Pas de son pour l'instant, image seulement.

Télécharger l'APK : https://github.com/louskyfly/cast-ecran/releases/download/apk-latest/cast-ecran.apk
Il est reconstruit automatiquement par GitHub Actions à chaque push sur `main` (release `apk-latest`).

## Mises à jour : presque automatiques, et la vérité Android

- **Tablette** : le site se met à jour tout seul. Le service worker est « réseau d'abord », chaque ouverture charge la dernière version publiée, sans rien à faire ni réinstaller.
- **Téléphone** : l'APK vérifie tout seul la release GitHub `apk-latest` au lancement, puis toutes les 6 heures tant qu'il est ouvert (bouton « Vérifier les mises à jour » pour forcer). Chaque build du workflow reçoit un `versionCode` croissant (secondes epoch) et un `versionName` `1.0.<numéro de build>`, publiés dans les notes de la release (marqueur `cast-version-code:`). Si la version publiée est plus récente que celle installée, « Nouvelle version disponible » s'affiche dans l'app avec un bouton **« Mettre à jour »** : téléchargement dans l'app (progression affichée, fichier déjà téléchargé réutilisé après un détour par les réglages), puis fenêtre d'installation Android. Appairage, code mémorisé et activation d'accessibilité sont conservés.
- **La vérité** : hors Play Store, **aucune app ne peut se mettre à jour en silence**. Android impose toujours de confirmer l'installation dans sa fenêtre, et la première fois d'autoriser Cast Écran à « installer des applis inconnues » (l'app ouvre directement le bon réglage, puis il suffit de retoucher « Mettre à jour »). Ce n'est pas un manque de l'app, c'est une protection du système contre les installations cachées, et on ne la contourne pas. Le seul gain, mais il est réel : plus de navigateur, plus de lien à retélécharger à la main, l'app prévient toute seule.
- Première installation de la version avec mise à jour intégrée : elle se fait encore à la main une dernière fois (lien ci-dessus), puisque les anciens APK ne savent pas se mettre à jour. Ensuite, tout passe par le bouton dans l'app.

## Réveil automatique : ce qui est fait, et ses limites honnêtes

- **Écoute légère** (`ListenerService`) : service au premier plan discret « Cast Écran prêt », connecté aux mêmes brokers MQTT, keepalive long (120 s), aucun WakeLock, aucun polling. Il s'arrête pendant le cast (c'est `CastService` qui écoute déjà) et repart tout seul à la fin, ainsi qu'après un redémarrage du téléphone (`BootReceiver`), si Lou l'a laissé activé. Bouton activer/couper dans l'APK et action « Couper l'écoute » dans la notification. Activé par défaut une fois l'appairage fait.
- **À la demande de la tablette** (message `hello` quand elle ouvre le site et cherche le téléphone) : l'app s'ouvre et lance la demande de partage d'écran, une fois par session tablette et jamais plus d'une fois par 45 s, pour ne pas rouvrir la fenêtre en boucle si Lou annule. Une notification de réveil est aussi postée : si Android bloque l'ouverture directe depuis l'arrière-plan, un toucher dessus fait la même chose.
- **Limite imposée par Android, non contournable** : toucher « Commencer » sur la fenêtre système de partage reste obligatoire à chaque session. Aucune app légale ne peut accepter à la place de l'utilisateur.
- **Autres limites réelles** : téléphone verrouillé, app fermée de force (« Forcer l'arrêt »), économie de batterie agressive de certains constructeurs, ou notifications refusées peuvent empêcher l'ouverture automatique ; il reste alors la notification de réveil, ou l'ouverture manuelle de l'APK. À valider sur le téléphone réel de Lou.
- Sécurité du réveil : qui a le code peut réveiller le téléphone et faire apparaître la demande de partage, mais ne peut pas l'accepter à la place de Lou. Ne pas partager le code, et couper l'écoute si besoin.

## Et AirPlay, ce serait plus simple ?

Non, pour deux raisons simples. **AirPlay est un système fermé d'Apple** : un téléphone Android ne peut pas envoyer son écran en AirPlay vers un iPad, Apple ne l'autorise pas et il n'existe pas de voie officielle pour ça. Et même entre appareils Apple, **AirPlay ne permet pas de contrôler le téléphone depuis la tablette** : c'est de l'affichage seulement, aucun toucher ne repart vers l'appareil source. Cast Écran fait les deux (image + contrôle) parce que l'APK Android capture l'écran et exécute les gestes reçus, ce qu'AirPlay ne fera jamais pour un Android.

## Sécurité, simplement

- Le code ne sert qu'une fois, ensuite les deux appareils se reconnaissent tout seuls (code mémorisé dans le navigateur de la tablette et dans l'APK).
- **Qui a ce code peut voir et contrôler le téléphone : ne le partage avec personne.** En cas de doute, « Changer d'appareil » sur la tablette crée un nouveau code et l'ancien ne sert plus.
- Le contrôle ne marche que si Lou l'a activé lui-même dans l'accessibilité Android. Sans activation, la tablette voit l'écran mais ses touches ne font rien, et elle l'affiche.
- Le service d'accessibilité ne lit pas le contenu de l'écran (`canRetrieveWindowContent=false`) : il exécute uniquement les gestes reçus.
- Aucune donnée stockée sur un serveur : le flux vidéo va directement du téléphone à la tablette quand c'est possible ; sur des réseaux différents, il peut passer par le relais TURN gratuit Open Relay, chiffré de bout en bout entre les deux appareils, le relais ne peut pas le lire. L'échange de connexion et les commandes tactiles transitent par les brokers MQTT publics.

## Image quasi instantanée : ce qui est fait, et la vérité

Réglages basse latence appliqués des deux côtés :

- **Capture 30 i/s stables**, résolution plafonnée à 720 px de large et 1280 px de haut : fluidité d'abord, netteté ensuite. Le test réel de Lou a montré que 1080 px / 60 i/s saturait : image lente et saccadée. Une image en retard est jetée plutôt qu'affichée en retard, aucune file d'attente.
- **Encodage matériel H.264 profil de base** (le plus rapide, aucune image gardée en réserve), en premier des deux côtés (offre SDP réordonnée côté téléphone, préférence de codecs côté tablette), VP8 en secours.
- **Débit prudent** : départ bas signalé à 1,2 Mbit/s dans le SDP, montée prudente, plafond 2,5 Mbit/s, 30 i/s visées. Si le réseau faiblit, WebRTC baisse la résolution avant de créer du retard (`MAINTAIN_FRAMERATE`) au lieu de saccader. Chemin direct préféré : le relais TURN ne sert que si aucun chemin direct ne passe.
- **Aucun buffer côté tablette** : `playoutDelayHint = 0` et `jitterBufferTarget = 0`, les images sont affichées dès leur arrivée.
- **Commandes tactiles immédiates** : chaque toucher part tout de suite par MQTT, sans regroupement ni attente.
- **Délai estimé affiché** discrètement en haut à droite de l'image (« ≈ xx ms · yy i/s · résolution » (i/s réelles mesurées sur les images décodées)) : moitié du temps aller-retour réseau + temps passé dans le buffer de réception. C'est une estimation, pas une mesure bout en bout exacte.

La vérité : sur le même Wi-Fi, l'image doit paraître quasi instantanée, mais le vrai zéro n'existe pas. Capture, encodage, Wi-Fi, décodage et affichage prennent chacun quelques millisecondes : compter **quelques dizaines de millisecondes** au total dans de bonnes conditions, davantage si le Wi-Fi est chargé ou les appareils éloignés de la box.

## Batterie

- La capture MediaProjection ne produit des images que quand l'écran change ; un filtre entre capture et encodeur compte les images et, après environ 3,5 s sans changement ni commande tactile, passe en **mode éco** : environ 2 images/s transmises au lieu d'encoder pour rien, plafond 5 i/s et 350 kbit/s côté envoi.
- **Reprise instantanée** : dès que les images repartent (vidéo, défilement) ou qu'une commande tactile arrive, retour immédiat à 30 i/s et 2,5 Mbit/s max, avant même l'exécution du geste. Résolution inchangée entre éco et actif : pas de renégociation, pas de saccade au réveil.
- Débit plancher bas (50 kbit/s actif, 30 kbit/s éco), signalisation MQTT keepalive 60 s, aucun polling côté tablette sauf le badge délai 1 fois/s pendant le direct.
- Le plus gros poste reste l'écran du téléphone allumé : l'écran noir total (luminosité minimum) est aussi le meilleur réglage batterie du cast.

## Pourquoi un APK sur le téléphone

Constat réel sur le téléphone de Lou, Chrome Android : « Ce navigateur ne sait pas partager l'écran ». `getDisplayMedia` n'existe pas sur Chrome mobile, un site seul ne peut donc pas envoyer. L'envoi passe par un APK natif (MediaProjection), la réception reste sur le site. Le contrôle tactile passe aussi par l'APK : un site ne peut pas toucher l'écran d'un autre appareil, seul un service d'accessibilité Android le peut.

## Écran éteint : la vérité, et le meilleur contournement

Un vrai écran éteint pendant le cast est impossible sans root : Android coupe la capture MediaProjection quand le panneau s'éteint ou que le téléphone se verrouille. Aucune voie légale (capteur de proximité, overlay opaque, verrouillage) ne contourne ça : un overlay opaque serait capturé à la place de l'appli, le capteur de proximité n'éteint pas le panneau et donne des faux positifs en main.

Le meilleur contournement, intégré : **« Écran noir total »** (bouton lune dans la barre de la tablette, bouton dans l'APK, action dans la notification).

1. **Voie principale, contrôle activé** : un voile d'accessibilité **transparent** plein écran. Transparent, donc la capture continue de voir l'appli dessous et la tablette garde l'image et le contrôle. Mais sa fenêtre impose `screenBrightness = 0`, luminosité physique au minimum absolu, et elle consomme toutes les touches du téléphone. Pendant un geste venu de la tablette, elle devient non tactile le temps du geste puis rebloque. Sortie : bouton tablette, bouton APK/notification, ou **double toucher** sur le téléphone.
2. **Secours, sans accessibilité** : luminosité système au minimum si Lou autorise « modifier les réglages système » (l'APK ouvre l'autorisation au premier essai), restaurée exactement à la sortie ou à l'arrêt du cast.

Wake Lock maintenu pendant tout le cast. Sur OLED, luminosité minimum + contenu sombre = quasi éteint visuellement. Sur LCD, un léger rétroéclairage peut rester visible dans le noir complet : c'est le plancher physique du panneau, pas un réglage oublié.

## Technique

- **Émetteur Android natif** (`android/`, Java/Gradle) : `MediaProjection` via `createScreenCaptureIntent`, service au premier plan de type `mediaProjection` avec notification (démarré avant la projection, règle Android 14+), capture `ScreenCapturerAndroid` 30 i/s vers une piste vidéo WebRTC, 720×1280 px max, paramètres d'envoi basse latence (voir ci-dessus).
- **Contrôle** : `ControlService`, service d'accessibilité (`canPerformGestures=true`, config `res/xml/accessibility_service_config.xml`). Reçoit `{"type":"control","action":"tap"|"longpress"|"swipe"|"back"|"home"|"recents", ...}` en coordonnées normalisées 0-1, exécute via `dispatchGesture` et `performGlobalAction`. Le téléphone répond `control-status` pour dire à la tablette si le contrôle est activé. Messages en plus : `stop` (bouton éteindre de la tablette, arrêt propre des deux côtés, appairage conservé), `veil`/`veil-status` (écran noir total), `open-app`/`app-status` (boutons Instagram `com.instagram.android` / YouTube `com.google.android.youtube`, ouverture de l'appli officielle via le contexte d'accessibilité si activé, repli navigateur, visibilité des packages déclarée en `<queries>` dans le manifest).
- **Réveil automatique** : `ListenerService`, service au premier plan type `dataSync` (notification basse importance « Cast Écran prêt »), écoute MQTT du topic `to-phone` hors cast, keepalive 120 s, aucun WakeLock ; sur `hello`, ouverture de `MainActivity` avec extra `auto-wake` (contexte d'accessibilité si activé, sinon service) + notification de réveil en relais si Android bloque l'ouverture en arrière-plan ; anti-rafale une fois par session tablette, 45 s minimum entre deux réveils ; préférence `ecoute-automatique` (activée par défaut après appairage), bouton dans l'APK, action dans la notification, `BootReceiver` pour repartir après redémarrage. Arrêté pendant le cast, relancé à la fin du cast par `CastService.onDestroy`.
- **Appairage mémorisé** : code en `localStorage` côté tablette (avec drapeau « appairé » posé à la première connexion réussie, le code ne s'affiche alors plus), code en `SharedPreferences` côté APK, prérempli et reconnexion automatique. Réinitialisation : « Changer d'appareil » (tablette) / « Oublier l'appairage » (APK).
- **Librairie WebRTC** : `io.getstream:stream-webrtc-android:1.3.10`, fork maintenu de libwebrtc avec le même package `org.webrtc.*`. L'ancien `org.webrtc:google-webrtc` est mort depuis 2020 et ne résout plus sur les dépôts Gradle.
- **Signalisation et commandes** : MQTT public gratuit, deux brokers en parallèle des deux côtés, EMQX `wss://broker.emqx.io:8084/mqtt` et Eclipse `wss://mqtt.eclipseprojects.io:443/mqtt` (port 443, passe les pare-feux qui ne laissent que le web). Publication sur les deux, dédoublonnage par identifiant de message : peu importe quel broker passe sur chaque réseau, les appareils se retrouvent. Aucun compte, aucun coût. Topics `lou-cast-ecran/<code>/to-tablet` et `.../to-phone`, messages JSON offer/answer/ICE, `hello`, `control`, `control-status`. Côté site : MQTT.js via CDN. Côté APK : client Eclipse Paho. PeerJS a été écarté : parler son protocole depuis du natif est fragile et non documenté.
- **Mise à jour intégrée** : `Updater.java`, vérification de `https://api.github.com/repos/louskyfly/cast-ecran/releases/tags/apk-latest` au lancement de `MainActivity` puis toutes les 6 h tant que l'app est ouverte (et bouton manuel), comparaison du marqueur `cast-version-code:` des notes de release avec le `versionCode` installé (repli date de publication pour une ancienne release sans marqueur), téléchargement de l'asset `cast-ecran.apk` dans le dossier privé externe de l'app, installation via `FileProvider` (`res/xml/file_paths.xml`, permission `REQUEST_INSTALL_PACKAGES`, détour `ACTION_MANAGE_UNKNOWN_APP_SOURCES` si Android l'exige). Workflow : étape « Numéro de version automatique » (`CAST_VERSION_CODE` = secondes epoch, `CAST_VERSION_NAME` = `1.0.$GITHUB_RUN_NUMBER`, `CAST_BUILD_TIME_MS`), lus par `android/app/build.gradle` (variables d'environnement, repli local `1` / `1.0-dev`, `BuildConfig.BUILD_TIME_MS`), marqueur réécrit dans les notes de la release. Site tablette : déjà à jour automatiquement (service worker réseau d'abord).
- **Récepteur web** : `RTCPeerConnection` standard, STUN Google et Open Relay, relais TURN gratuit Open Relay (`openrelay.metered.ca`, ports 80 et 443, TCP et TLS, identifiants publics du projet) des deux côtés pour les réseaux différents, plein écran sur le conteneur vidéo (image + barre de contrôle verticale à droite), avec replis webkit et plein cadre CSS si le navigateur refuse (Safari iPad), icônes iPad apple-touch-icon plein cadre et manifest PNG 192/512, coordonnées tactiles corrigées des bandes noires (`object-fit: contain`).
- PWA installable côté tablette (manifest + service worker réseau d'abord). Chemins relatifs, compatible GitHub Pages sous `/cast-ecran/`.

## Limites connues

- Réveil automatique : Android impose de toucher « Commencer » sur la fenêtre de partage à chaque session, aucune app ne peut l'accepter à la place de Lou. Téléphone verrouillé, app forcée à l'arrêt, économie de batterie agressive ou notifications refusées peuvent empêcher l'ouverture automatique ; la notification de réveil ou l'ouverture manuelle prennent alors le relais. À valider sur le téléphone réel.
- Le contrôle exige l'activation manuelle de l'accessibilité, une fois, par Lou. Certains écrans sécurisés (code PIN, empreinte, certaines applis bancaires, fenêtres `FLAG_SECURE`) ne sont ni capturables ni contrôlables : Android l'interdit, et c'est très bien ainsi.
- Pas de pincement à deux doigts (zoom) pour l'instant : un seul doigt, tap / swipe / appui long.
- Image seulement, pas de son du téléphone.
- Qualité, fluidité et délai dépendent des réseaux. Sur deux réseaux différents, le relais TURN gratuit aide à traverser, mais c'est un service public partagé : il peut être lent ou saturé, et si le Wi-Fi du lycée bloque tout, rien ne passe. À tester sur place.
- Les brokers MQTT et le relais TURN sont des services gratuits tiers : si les deux brokers tombent, la connexion et les commandes ne passent plus.
- APK debug signé avec la clé debug : usage perso, pas de Play Store. Mise à jour intégrée : l'app prévient et télécharge toute seule, mais Android impose toujours de confirmer l'installation (et, la première fois, d'autoriser Cast Écran à installer des applis) ; aucune app hors Play Store ne peut se mettre à jour en silence. Réinstaller par-dessus garde l'app, l'appairage et l'activation d'accessibilité.
- L'écran noir total n'éteint pas physiquement le panneau (impossible sans root, la capture mourrait) : luminosité au minimum absolu et touches bloquées. Sur dalle LCD, un léger rétroéclairage reste visible dans le noir complet. Sur OLED, quasi parfait. Le voile transparent et le passage des gestes de la tablette sont à valider sur le téléphone réel de Lou.

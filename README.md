# Cast Écran

L'écran du téléphone sur la tablette, en direct, sans compte. Une seule page, deux rôles.

## Utilisation

1. Sur la **tablette** : ouvrir la page, choisir « Recevoir sur la tablette ». Un code à 6 chiffres s'affiche.
2. Sur le **téléphone** : ouvrir la même page, choisir « Envoyer depuis le téléphone », taper le code, toucher « Partager mon écran », accepter « Tout l'écran » dans la fenêtre Android.
3. L'écran du téléphone apparaît sur la tablette. Bouton « Plein écran » côté tablette.

Les deux appareils sur le **même Wi-Fi** donnent la meilleure fluidité. Le son du téléphone part aussi si Android le propose dans la fenêtre de partage.

## Écran éteint : la vérité

Un site ne peut pas capturer l'écran d'un téléphone éteint : Android arrête la capture dès que l'écran s'éteint ou que le téléphone se verrouille. Aucun site ne peut contourner ça.

Le contournement intégré : une fois le cast lancé, le bouton **« Écran noir »** sur le téléphone recouvre la page d'un voile noir plein écran et garde le téléphone éveillé (Wake Lock) sans rien afficher. Le cast continue, le téléphone a l'air éteint. Toucher l'écran pour ressortir. Pense à baisser la luminosité du téléphone au minimum pour économiser la batterie.

Pour un vrai écran éteint pendant le cast, il faudrait une app native type **scrcpy** sur PC, pas un site.

## Technique

- WebRTC via [PeerJS](https://peerjs.com/) 1.5.4 (CDN unpkg) pour la signalisation gratuite. Le code à 6 chiffres sert d'identifiant de pair préfixé.
- `getDisplayMedia` côté téléphone (vidéo + audio si proposé), réponse sans flux côté tablette.
- Reconnexion automatique au service de signalisation, bouton « Nouveau code », états de connexion et erreurs en français.
- PWA installable (manifest + service worker réseau d'abord). Chemins relatifs, compatible GitHub Pages sous `/cast-ecran/`.
- Aucun compte, aucune donnée stockée : le flux va directement du téléphone à la tablette.

## Limites connues

- Le partage d'écran mobile marche dans Chrome Android. Sur iPhone/iPad, Safari ne propose pas `getDisplayMedia` pour tout l'écran : l'envoi depuis un iPhone n'est pas possible par un site, la réception sur iPad fonctionne.
- Qualité et fluidité dépendent du Wi-Fi. Sur deux réseaux différents, la connexion peut échouer (NAT strict) car aucun serveur relais payant n'est utilisé.
- Le voile noir n'éteint pas physiquement l'écran : sur dalle LCD, un léger rétroéclairage reste visible dans le noir complet. Sur OLED, le noir est quasi parfait.

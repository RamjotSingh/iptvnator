# IPTVnator — Fire TV Stick / Android TV

**IPTVnator pour Android TV / Fire TV** est une version expérimentale. Sur un
Fire TV Stick ou une box Android TV, elle ouvre **l'app TV d'IPTVnator**, la
même que sur les téléviseurs LG et Samsung, pilotable à la télécommande,
**sans serveur à héberger** : le backend web est réimplémenté en Java et
embarqué dans l'APK. Sur téléphone et tablette, elle ouvre l'app navigateur
d'IPTVnator (la PWA construite depuis ce dépôt). Cette version partage le nom
d'IPTVnator avec les versions pour ordinateur et PWA. La documentation de
référence (architecture, modèle de sécurité, développement) est dans
[`README.md`](README.md) ; cette page résume l'installation, les touches et le
dépannage.

## Installer sur le Fire TV Stick

1. **Paramètres → Mon Fire TV → Options pour les développeurs** : activez
   *Applications de sources inconnues* (ou *Installer des applications inconnues
   → Downloader*) et, pour ADB, *Débogage ADB*.
2. **Downloader** : installez l'app *Downloader* depuis l'Appstore, entrez l'URL
   du `.apk` de la release GitHub (bouton droit sur l'asset → copier le
   lien), installez.
3. **ADB** (depuis un PC sur le même réseau) :
   ```bash
   adb connect 192.168.x.x        # IP du Stick : Paramètres → Mon Fire TV → À propos → Réseau
   adb install -r iptvnator-tv-shell-0.1.0-xxxxxxx.apk
   ```
4. Lancez *IPTVnator*. Ajoutez une source : **Sources**, puis **M3U**,
   **XTREAM** ou **STALKER** ; OK sur un champ texte ouvre le clavier Fire TV.
   Laissez **IPTVnator backend URL** vide : le backend embarqué suffit.
5. Les sources enregistrées par les versions précédentes, qui ouvraient l'app
   navigateur sur la TV, ne sont pas reprises : ajoutez-les à nouveau.

Sans secrets de signature (`TVSHELL_KEYSTORE_B64`, `TVSHELL_KEYSTORE_PASSWORD`,
`TVSHELL_KEY_ALIAS`, `TVSHELL_KEY_PASSWORD`), les APK publiés par le workflow
sont signés avec la clé de debug versionnée (`android/app/debug.keystore`) : les
nouvelles versions s'installent par-dessus les anciennes. Le `versionCode` est
l'heure du commit en minutes. Pour publier
une release : **Actions → Build TV shell APK → Run workflow**, cochez
`create_release` et décochez `prerelease` (dans le dépôt IPTVnator lui-même,
`prerelease` doit rester coché : une release « Latest » sans les fichiers de
l'app desktop casserait sa mise à jour automatique).

## Téléphones et tablettes Android

Sur téléphone et tablette, l'APK ouvre l'app navigateur.
Dans **Paramètres → Connectivité**, saisissez l’adresse du serveur puis
appuyez sur **Connecter**. Si le serveur demande un jeton d’accès,
saisissez-le à l’invite. La configuration Docker par défaut convient. Pour
passer d’un serveur de bureau à un autre, saisissez la nouvelle adresse sur
ce même écran et confirmez-la. Si le serveur a révoqué l’accès de cet appareil,
Android demande une nouvelle association. La bibliothèque actuelle reste ouverte
jusqu’à l’approbation. Pour associer l’appareil à partir d’une invitation
du serveur, choisissez **Scanner le code QR**. Le lecteur web du serveur
reste accessible dans **Options avancées**.

Le mode **Auto** utilise une interface tactile à la largeur de l’écran sur
téléphone et tablette. La rotation conserve la page ouverte. Dans les réglages,
ouvrez **Appareil Android** pour choisir le mode **Auto**, **Téléphone / tablette**
ou **TV**, ou activer le lecteur intégré expérimental dans **Lecture**. Le mode **TV** conserve les largeurs 960, 1280 et 1600 px.

## Touches

| Télécommande | Action |
| --- | --- |
| D-pad | se déplacer entre les éléments |
| OK | activer ; sur une chaîne : aperçu, puis plein écran |
| Retour | revenir en arrière (plein écran, page) ; depuis l'accueil : quitter l'app ; **appui long** : réglages de IPTVnator |
| Menu | **appui long** : réglages de IPTVnator |
| ▶⏸ ⏪ ⏩ | lecture/pause, −10 s, +10 s |

Sur téléphone et tablette, l'app navigateur a ses propres touches (voir
[`README.md`](README.md#remote-keys)).

## Réglages de IPTVnator (appui long sur Menu ou sur Retour)

Débogage à distance (`chrome://inspect`, désactivé par défaut), effacement des
données et diagnostic (version du WebView, appareil, écran, port du serveur).
Les sources, la lecture et le journal d'activité se règlent dans l'app TV
elle-même (**Settings**).

## Dépannage

Dans l'app, **Settings › Diagnostics** liste ce que l'app TV et le backend
embarqué ont fait récemment (requêtes, tailles, erreurs), sans adresses ni
identifiants : photographiez cet écran pour un rapport. Le **diagnostic** de
l'appareil (appui long sur Menu ou Retour, ou l'écran d'erreur) donne la
version du moteur Chrome du WebView, l'appareil, le port du serveur embarqué et
la ligne « Écran » (pixels, densité, largeur en px CSS, largeur de layout).
Joignez les deux à tout rapport. Depuis un PC :

```bash
adb connect 192.168.x.x
adb logcat -s TvShell chromium          # [console] = erreurs de la page ; "web app ready" = app démarrée
adb shell dumpsys package com.amazon.webview.chromium | grep versionName
```

### Installation

- **« Application non installée » / `INSTALL_FAILED_UPDATE_INCOMPATIBLE`** :
  l'APK installé est signé avec une autre clé (build local, autre fork).
  Désinstallez-le d'abord (Paramètres → Applications, ou
  `adb uninstall org.tvshell.iptvnator`) ; les builds de ce dépôt partagent une
  clé et se mettent à jour avec `adb install -r`.
- **Downloader refuse d'installer** : activez *Applications de sources
  inconnues* dans Options pour les développeurs, puis utilisez l'URL directe du
  `.apk`.
- **`adb connect` refusé** : activez *Débogage ADB* et acceptez l'invite sur la
  TV au premier `adb` ; l'IP est dans À propos → Réseau.

### Démarrage

- **« L'application TV n'a pas démarré à temps »** : la page n'a pas démarré.
  L'app TV demande un moteur Chrome 68 ou plus récent ; si la version affichée
  est plus ancienne, mettez à jour « Amazon WebView » ou « Android System
  WebView ». La dernière erreur console est affichée sous le message.
- **« La vue web du système est indisponible »** : Amazon WebView / Android
  System WebView est en cours de mise à jour ou désactivé. Attendez une minute
  puis Réessayer, ou mettez-le à jour (réactivez-le).
- **« Le serveur embarqué n'a pas pu démarrer »** : les ports 43330 à 43334 sont
  occupés ; fermez l'application concernée ou redémarrez le Stick.
- **Message « Le port 43330 est utilisé par une autre application »**, app vide :
  l'app tourne sur un port temporaire, les playlists enregistrées ne sont pas
  visibles. Fermez l'autre application (ou redémarrez le Stick) et revenez dans
  IPTVnator ; rien n'est perdu. N'ajoutez pas vos sources en attendant : elles
  resteraient sur le port temporaire.
- **« Le lecteur a été relancé après avoir manqué de mémoire »** : le rendu web a
  été tué par le système ; la page se recharge. Si cela se répète, utilisez une
  source plus petite. Après une fermeture par
  Android en arrière-plan, l'app rouvre sur la page affichée.

### Affichage

- **L'image ne tient pas dans l'écran** : l'app TV dessine une page de 1920 px
  mise à l'échelle de l'écran. Si l'affichage reste coupé, rapportez la ligne
  « Écran » du diagnostic et le build.

### Télécommande

- **Une touche ne fait rien** : `adb shell getevent -l` montre le code envoyé ;
  le shell transmet Retour, Menu et les touches média à l'app TV
  (`MainActivity.dispatchKeyEvent`).
- **Pas de touche Menu** (Google TV, la plupart des box Android TV) : appui long
  sur Retour pour les réglages de IPTVnator.
- **Plus de focus visible** : appuyez sur une flèche. Retour ferme d'abord le
  plein écran et les dialogues, revient ensuite à l'accueil, puis quitte l'app.
- **Pas de clavier sur un champ** : OK sur le champ ouvre le clavier Fire TV ;
  sinon `adb shell input text "..."`.

### Lecture

- L'app TV lit les flux dans le lecteur intégré (Media3) : HLS, MPEG-TS et les
  formats que l'appareil décode ; il n'y a pas de lecteur externe. Si l'image
  reste noire ou le flux sans son, l'appareil ne décode pas ce format.
- **« This list is too large to load »** : une liste du catalogue dépasse
  128 Mio, ou une playlist 64 Mio (128 Mio une fois convertie) ; utilisez un
  export plus petit (un pays, sans VOD) ou un portail Xtream.
- **L'écran de veille démarre sur une liste** : voulu ; l'écran reste allumé
  pendant la lecture d'un flux.

### Données

- **Repartir de zéro** : réglages de IPTVnator → *Effacer les données de
  IPTVnator* (ou désinstaller l'app). Les données survivent aux mises à jour
  tant que le port du serveur ne change pas.
- **Inspecter la page** : réglages de IPTVnator → *débogage à distance*, puis
  `chrome://inspect` sur un PC avec `adb connect`.

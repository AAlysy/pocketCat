# PocketCat 🐱

Le petit frère mobile de [KubeCat](https://github.com/AAlysy/kubecat) : un chat qui vit sur l'écran Android,
par-dessus TikTok, Facebook ou WhatsApp. On le touche et on lui demande « c'est quoi ça ? »,
« c'est vrai ? », « c'est une arnaque ? ». Il regarde l'écran et répond avec un verdict et des sources.

## Ce qu'il fait (v0.1)

| | |
|---|---|
| **Overlay** | Le chat flotte par-dessus toutes les apps (sprites de KubeCat, 5 pelages) |
| **Physique** | Il tombe, rebondit, se lance comme une balle, marche, s'étire, s'endort après 90 s |
| **Vacillement** | Accéléromètre : il penche quand le téléphone bouge, reste « debout » quand on l'incline, glisse dans la pente |
| **Secousse** | Si on secoue le téléphone : « Arrête, j'ai le tournis ! » |
| **Jouer** | Appui long = caresse (ronron + vibration) · « Attrape-moi » 15 s avec record · « Saute » |
| **Lire l'écran** | MediaProjection → capture **seulement quand tu poses une question** (le chat se cache pendant la capture) |
| **Fact-check** | Claude + recherche web (verdict VRAI / FAUX / TROMPEUR / ARNAQUE / PUB / SATIRE / IA / INCERTAIN, indices, sources cliquables) ou Mistral (vision, sans web) |
| **Messages** | Optionnel : le chat saute quand un SMS ou un WhatsApp arrive, et repère les arnaques localement (colis, amende, CPF, lien raccourci…). « Analyser avec l'IA » envoie le texte au LLM, uniquement sur demande |

Peu de dépendances : ML Kit (lecture de texte) et ONNX Runtime (« Hey Pixel »), pas d'AndroidX.

## Missions

Demande-lui de chercher quelque chose (« Trouve-moi le meilleur billet pour Dakar », « Compare… ») : il passe en
**détective**, disparaît dans la fumée, son monocle flotte pendant la recherche, puis il revient avec le résultat, ou bredouille.

- Au clavier, avec le bouton **🕵️ Mission**, ou à la voix : dis **« Hey Pixel »**, attends son « Oui ? », puis parle. Le bouton **🎙️** fait pareil au toucher.
- « Hey Pixel » s'active dans l'app (carte 🎙️). La détection tourne sur le téléphone, écran allumé seulement (`Voice.kt`, `tools/wakeword/`) ; la demande est ensuite transcrite par la reconnaissance vocale du téléphone (en général Google).
- La demande est reconnue sur le téléphone (`Missions.kt`) ; la recherche passe par Claude + recherche web, donc il faut une clé Anthropic.
- Pour un billet d'avion, il ajoute un lien Google Flights : les prix lus sur le web peuvent avoir changé.
- **Nouvelle tenue** : planche 4 x 4 sur fond vert dans `tools/sheets/`, son nom dans `tools/cut_costume.py`
  (`python tools/cut_costume.py` crée les 5 pelages), puis une entrée dans `Costume` et sa règle dans `Missions.costumeFor`.

## Le dragon du volcan (fond d'écran animé)

À l'écran d'accueil, un petit dragon remplace le chat ; dans les autres applis, le chat revient.
Il se promène, dort quand la batterie passe sous 15 % (le feu s'éteint), et la nuit tombe entre 19 h et 21 h.
Toucher = parler, double-tap = panneau. Hauteur et taille se règlent dans l'app. En mission il s'envole vers le volcan ; face à une arnaque il crache du feu.

- `DragonWallpaper` (service Android, 30 images/s, en pause dès que l'accueil n'est plus visible) · `DragonScene` (le jeu et le dessin) ·
  `World` (le lien avec `CatService`) · images : `python tools/cut_dragon.py`
- Le décor suit le soleil : jour, crépuscule, nuit, calculés sur le téléphone d'après la date et le fuseau horaire (`Daylight`), sans localisation.
- Éteindre le chat ou le dragon : boutons « Chat » et « Dragon » des réglages rapides (`Tiles`), panneau du chat, notification, ou l'app (`Power`).
- Le fond d'écran vit seul. Le toucher ouvre une fenêtre transparente (`TalkActivity`) qui lance le service et le micro : Android l'exige.

## Messages WhatsApp

« Hey Pixel… envoie un message à Awa pour lui dire que j'arrive » : il rédige, retrouve le contact, montre une carte de
relecture, puis ouvre la conversation avec le texte déjà écrit. **C'est toi qui appuies sur Envoyer.**

- Seule la phrase dictée part à l'IA. Les contacts sont lus sur le téléphone (autorisation facultative : sans elle, on choisit dans WhatsApp).
- Plusieurs contacts possibles : il demande lequel, il ne devine jamais.
- Pas d'envoi automatique : aucun moyen officiel depuis un compte WhatsApp personnel (`WhatsApp.kt`).

## Anti-arnaque (v0.2)

- **Partager vers PocketCat** : depuis WhatsApp, SMS, Gmail, Facebook… *Partager → Vérifier avec PocketCat*
  (texte, lien ou capture d'écran). Sélectionner un texte → *Vérifier avec PocketCat* marche aussi.
- **Vérification locale instantanée** (`ScamCheck`, `LinkAnalyzer`) : faux colis, amendes, CPF, banque,
  « nouveau numéro », numéros surtaxés, cartes cadeaux, liens raccourcis, faux sites qui imitent une marque
  ou un site `.gouv.fr`, extensions douteuses, lettres déguisées (punycode)… Les liens ne sont **jamais ouverts**.
- **Puis avis de l'IA** (Claude + recherche web) si une clé est configurée : texte seul, donc peu coûteux.
- Les alertes messages (édition complète) utilisent la même analyse.

## Lancer sur ton téléphone (Windows)

1. Installe **Android Studio**, puis *File > Open* et choisis le dossier `pocketcat`.
   Laisse le Gradle sync se terminer. Si Studio propose de mettre à jour AGP ou Kotlin, accepte.
2. Sur le téléphone : *Paramètres > À propos > appuie 7 fois sur « Numéro de build »*,
   puis *Options pour les développeurs > Débogage USB*.
3. Branche le téléphone et clique ▶ **Run**.
   En ligne de commande : `.\gradlew.bat installDebug`
4. Dans l'app :
   - autorise « afficher par-dessus les autres apps » et les notifications ;
   - colle ta clé Anthropic (console.anthropic.com). Par défaut le modèle est `claude-sonnet-5-5` ; mets `claude-haiku-5-5` pour payer moins cher ;
   - **Lancer le chat (avec lecture d'écran)** → choisis « Partager tout l'écran ».
5. Ouvre TikTok, touche le chat, puis « ✅ C'est vrai ? ».

> Sur certains téléphones (Xiaomi, Samsung…), désactive l'optimisation de batterie pour PocketCat,
> sinon le système peut tuer le chat.

## Architecture

```
MainActivity      réglages, permissions, consentement de partage d'écran
CatService        foreground service : fenêtres overlay, boucle Choreographer, physique, jeu, panneau, bulles
CatView           dessin du sprite + collier recoloré selon l'humeur, inclinaison, écrasement
ScreenGrabber     MediaProjection + VirtualDisplay + ImageReader → dernière image → JPEG base64
Missions          reconnaît une demande de recherche, choisit la tenue ; MagicView = fumée et monocle
Voice             WakeWord = « Hey Pixel » (ONNX, local) ; SpeechInput = transcription de la demande
AnswerCard        la carte de réponse, qui sort du chat
Brain             appels HTTP Anthropic (web_search) / Mistral, prompt, parsing JSON du verdict
MessageWatcher    NotificationListenerService + ScamHeuristics (règles locales)
```

Couleur du collier : magenta = calme, bleu = réfléchit, vert = content, orange = inquiet, rouge = panique.

## Limites connues (à traiter avant le Play Store)

- **Clé API sur le téléphone** : OK pour toi, pas pour le public. Il faudra un petit backend proxy
  (quota par utilisateur, abonnement, clé côté serveur).
- **Indicateur de partage d'écran** : Android l'affiche tant que la session est ouverte. Le consentement
  est redemandé à chaque relance du chat (règle Android 14+).
- **Applis protégées** (banque, Netflix…) : la capture est noire, c'est voulu par Android.
- **Rotation** : la capture garde les dimensions du démarrage. Relance le chat après un passage en paysage.
- **Play Store** : `SYSTEM_ALERT_WINDOW`, `specialUse` et l'accès aux notifications demandent des
  justifications à la publication.
- **iOS** : pas d'overlay possible. Il faudra une version Share Extension, widget ou Dynamic Island.

## Installer sans Android Studio

À chaque push sur `main`, GitHub Actions compile l'APK (`.github/workflows/build-apk.yml`).

1. Sur le téléphone, ouvre la page du repo, puis **Releases** et la dernière version (« PocketCat build N »).
2. Télécharge **`PocketCat.apk`** (édition standard) et ouvre-le. Android demande d'autoriser l'installation depuis le navigateur : accepte.
3. Les versions suivantes s'installent par-dessus, grâce à la clé de debug fixe `app/debug.keystore`.

**Alertes messages** : elles ne sont que dans `PocketCat-complet-adb.apk`. Play Protect bloque toute app
installée depuis un navigateur qui demande l'accès aux notifications, une permission très utilisée par
les malwares bancaires. Pour l'installer : branche le téléphone en USB (débogage USB activé), puis sur
Windows `winget install Google.PlatformTools` et `adb install -r PocketCat-complet-adb.apk`.

Si la compilation échoue, onglet **Actions**, puis le run en rouge : l'erreur est dans l'étape « Compiler l'APK ».

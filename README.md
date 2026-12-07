# AI Music Master 2027

Studio de création musicale par IA pour Android : paroles professionnelles (priorité au dialecte tunisien), mélodies,
rythmes, instrumentaux et chansons complètes chantées, exportables en MP3 / WAV.

```
android/   Application Android (Kotlin, Jetpack Compose, Media3, WorkManager) – Android 10+
           éditions « online » et « offline » (module llm/ : llama.cpp pour l'IA sur le téléphone)
tools/     ci/ (scripts de test), lyricbank/ (banque de phrases), llm-cli/ (test du modèle sur PC)
backend/   Serveur sécurisé (Python FastAPI) : comptes, base de données, IA paroles, file de génération, stockage audio
docs/      API.md (documentation de l'API), TEST_REPORT.md (rapport de tests)
.github/   Intégration continue : tests, compilation de l'APK, tests sur émulateur Android 10
```

## Édition 100 % hors ligne (AIMusicMaster-Offline-release.apk)

Une seule installation, ensuite **aucun Internet, aucun compte, aucune clé API, aucun abonnement**. L'APK n'a même pas
la permission Internet : il ne peut rien envoyer.

| Fonction | Comment elle marche sur le téléphone |
|---|---|
| Paroles par IA (tunisien, arabe, français, anglais…) | Modèle Qwen3 1.7B (Apache 2.0, ~1,1 Go) intégré dans l'APK, exécuté par llama.cpp sur le processeur. Sortie contrainte par grammaire (Intro, Couplets, Pré-refrain, Refrain, Pont, Outro), vérification de la langue, puis nouvel essai. |
| Parolier de secours | Si le téléphone a moins de ~3 Go de RAM : banque de phrases rimées écrites à la main (tunisien, arabe, français, anglais), sans IA, et l'application le dit. |
| Styles, tempo, ambiance, tonalité / maqam | Analyse de l'idée + choix de l'IA parmi les 33 styles du catalogue. |
| Musique | Moteur de synthèse local : rythmes (darbouka, bendir, kit…), maqams avec quarts de ton, instruments synthétisés, arrangement par sections, export M4A / WAV. **Pas de voix chantée hors ligne** : la mélodie est jouée par un instrument, les paroles sont enregistrées avec la chanson. |
| Sauvegarde | Tout est enregistré dans l'application (chansons, paroles, brouillons) et reste après un redémarrage. |

Taille : ~1,1 Go (APK). Prévoir ~2,5 Go libres à l'installation. Android 10 à 16, processeur 64 bits (arm64).
Les voix chantées par IA restent disponibles dans l'édition en ligne (`AIMusicMaster-online-release.apk`).

## Comment ça marche

```
Téléphone (APK)  ──HTTPS──►  Votre serveur (backend)  ──►  Claude (Anthropic)    : paroles, prompts, choix du style
  aucune clé API               clés API dans .env       ──►  ElevenLabs Music      : musique + voix (par défaut)
                               base de données          ──►  ou MiniMax (Replicate) : musique + voix
                               stockage audio (disque ou S3/R2)
```

* L'APK ne contient **aucune clé API**. Il ne connaît que l'adresse de votre serveur et le jeton de session de l'utilisateur.
* La génération tourne sur le serveur : l'utilisateur peut fermer l'application, une notification arrive quand la chanson est prête.
* La progression affichée vient de l'état réel du job sur le serveur (étapes : écriture des paroles → composition → mastering).

## Deux façons d'utiliser l'application

### Mode autonome (sans serveur) – le plus simple

Tout se passe dans l'application : pas de serveur à installer.

1. Installez l'APK et touchez **« Utiliser sans serveur (mode autonome) »** sur l'écran d'accueil.
2. Dans **Réglages**, collez votre clé **Claude (Anthropic)** et votre clé **ElevenLabs**, puis **Enregistrer** et **Tester les clés**.
3. Créez vos chansons. Elles sont générées depuis le téléphone et rangées dans l'application.

```
Téléphone (APK)  ──HTTPS──►  Claude (Anthropic)   : paroles, prompts, choix du style
  clés saisies par vous ─►  ElevenLabs Music      : musique + voix
  chiffrées (Android Keystore), bibliothèque, forme d'onde, pochettes, export WAV, prolongation : sur le téléphone
```

* Les clés ne sont **jamais dans l'APK** : chaque utilisateur saisit les siennes, elles sont chiffrées en AES-256-GCM
  avec une clé de l'Android Keystore et ne sont envoyées qu'à Anthropic et ElevenLabs.
* Chaque personne qui installe l'application en mode autonome paie ses propres crédits Claude et ElevenLabs.
* La génération continue en arrière-plan (notification « Génération de votre chanson… »).
* Les chansons prolongées sont enregistrées en AAC (.m4a), car Android n'a pas d'encodeur MP3 ; l'export WAV marche pour toutes.
* Les chansons restent sur ce téléphone (pas de synchronisation entre appareils). « Effacer les chansons et clés locales »
  dans Réglages supprime tout.

### Mode serveur – pour partager l'application sans donner de clés

Les clés restent sur votre serveur, les utilisateurs créent un compte. Voir ci-dessous.

## Ce qu'il vous faut (comptes et clés)

| Service | Rôle | Où l'obtenir | Variable |
|---|---|---|---|
| Anthropic (Claude) | Parolier IA, assistant de prompt, choix des styles | console.anthropic.com → API Keys | `ANTHROPIC_API_KEY` |
| ElevenLabs Music (recommandé) | Musique + chant (homme, femme, duo, chœurs), jusqu'à 10 min, licence commerciale sur offres payantes | elevenlabs.io → Developers → API Keys | `ELEVENLABS_API_KEY` |
| ou Replicate (MiniMax Music 2.6) | Alternative : chant à partir de paroles balisées [Verse]/[Chorus] | replicate.com → API tokens | `REPLICATE_API_TOKEN`, `MUSIC_PROVIDER=replicate_minimax` |
| Un serveur | Héberger le backend (VPS, Render, Railway, Fly.io…) avec HTTPS | — | — |

Ces services sont payants à l'usage. Vérifiez les conditions de licence de chaque fournisseur avant de publier des chansons.

**À savoir sur la qualité** : le chant en dialecte tunisien dépend du modèle musical. Les deux fournisseurs chantent en
arabe, mais la prononciation de la Derja n'est pas garantie : écoutez quelques essais avec chaque fournisseur et gardez
celui qui sonne le mieux (il suffit de changer `MUSIC_PROVIDER`).

## 1. Installer le backend

### Avec Docker (recommandé)

```bash
cd backend
cp .env.example .env      # puis remplissez JWT_SECRET, PUBLIC_BASE_URL, ANTHROPIC_API_KEY, ELEVENLABS_API_KEY
docker compose up -d --build
curl https://votre-serveur/health
```

`docker compose` lance PostgreSQL + l'API sur le port 8000. Placez un reverse proxy HTTPS devant (Caddy, Nginx, ou
l'HTTPS fourni par votre hébergeur). Le stockage audio est sur le disque (volume `media`) ; pour du stockage cloud,
mettez `STORAGE_BACKEND=s3` et les variables `S3_*` (AWS S3, Cloudflare R2, MinIO, Backblaze).

### Sans Docker (test rapide sur un PC)

```bash
cd backend
sudo apt install ffmpeg            # macOS : brew install ffmpeg
python3 -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt
cp .env.example .env && nano .env  # ENVIRONMENT=development pour un essai local
uvicorn app.main:app --host 0.0.0.0 --port 8000
```

Sur le même Wi-Fi, le téléphone peut utiliser `http://IP-DE-VOTRE-PC:8000`. Pour internet, utilisez toujours `https://`.

## 2. Installer l'application

* **APK prêt à installer** : onglet *Releases* du dépôt GitHub (chaque build de `main` publie `AIMusicMaster-release.apk`).
  Sur le téléphone : ouvrir le fichier → autoriser l'installation depuis cette source.
* Au premier lancement : bouton **Serveur** → saisir l'adresse de votre backend → **Tester la connexion** (affiche si
  l'IA paroles et l'IA musique sont prêtes) → créer un compte.
* Pour que l'APK pointe directement sur votre serveur : dans GitHub → Settings → Secrets and variables → Actions →
  *Variables*, créez `DEFAULT_SERVER_URL = https://votre-serveur`, puis relancez le workflow.

### Signature de la version release

Sans configuration, l'APK release est signé avec une clé de debug générée par le build (installable, mais chaque build a
une signature différente : il faut désinstaller avant de mettre à jour). Pour une signature stable (obligatoire pour le
Play Store) :

```bash
keytool -genkeypair -v -keystore release.jks -alias aimusic -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 release.jks   # copier le résultat
```

Puis créez les secrets GitHub `RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`,
`RELEASE_KEY_PASSWORD`. En local, créez `android/keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`).

### Compiler soi-même

Ouvrir le dossier `android/` dans Android Studio (Ladybug ou plus récent, JDK 17), ou :

```bash
cd android && ./gradlew assembleRelease     # APK dans app/build/outputs/apk/release/
```

## Fonctionnalités de l'application

* **Studio** – 5 modes : *Simple* (une idée → l'IA écrit, choisit le style et génère tout), *Personnalisé* (vos paroles,
  styles, instruments), *Paroles* (écrire / améliorer / version alternative avec l'IA, puis générer), *Instrumental*,
  *Avancé* (BPM 60–200, groove, tonalité ou maqâm, émotion et intensité vocale, intensité musicale, harmonies, durée,
  intro, outro, répétitions du refrain, pauses instrumentales, arrangement, qualité audio). Bouton Stop sur chaque génération.
* **Studio de rythmes** – 33 styles (Tunisie, Algérie, Maroc, monde arabe, international), mélange jusqu'à 4 styles,
  fusions prêtes (Mezoued + Raï + Sax, Rkrouki + Gasba + basse électronique…), BPM, groove, intensité, tonalité.
* **Assistant de prompt** – une phrase en tunisien → paroles, style musical, rythme, instruments, direction vocale,
  production et prompt complet, avec boutons COPIER séparés (Paroles, Style, Prompt IA) et « Générer cette chanson ».
* **Bibliothèque / lecteur** – pochettes générées, forme d'onde réelle avec recherche au toucher, lecture en arrière-plan
  (notification et écran verrouillé), favoris, renommer, supprimer, nouvelle version, prolonger, télécharger MP3 ou WAV
  dans *Musique/AI Music Master*, partager (WhatsApp, Telegram…).
* Interface arabe (RTL), française et anglaise, thème sombre noir / or / violet / bleu électrique, vagues sonores animées.
* Rapports de crash envoyés au backend (table `crash_reports`), bandeau hors-ligne, messages d'erreur clairs.

## Tests

* `backend/tests` : 21 tests de l'API (pytest) — authentification, isolation entre utilisateurs, génération (modes
  personnalisé, simple, instrumental, rythme), nouvelle version, prolongation, annulation, erreurs du fournisseur, export
  MP3 / WAV / pochette, requêtes Range, format des requêtes ElevenLabs et MiniMax. Un test appelle vraiment Claude si
  `ANTHROPIC_API_KEY` est défini.
* `android/app/src/test` : tests JVM (sérialisation JSON, URL du serveur) et **parité des prompts** : le moteur Kotlin
  du mode autonome est comparé aux sorties du backend Python (`backend/export_golden.py`), requête Claude comprise.
* `android/app/src/androidTest` : tests de bout en bout sur émulateur Android 10 :
  * `EndToEndTest` contre un vrai backend lancé par la CI ;
  * `LocalModeTest` pour le mode autonome, avec un faux serveur Claude/ElevenLabs qui renvoie un vrai MP3 : clés
    chiffrées, génération en mode Simple, forme d'onde, pochette, lecture, prolongation, export WAV, enregistrement
    dans Musique, nouvelle version, annulation, retour au mode serveur.
* Voir [docs/TEST_REPORT.md](docs/TEST_REPORT.md) pour les résultats et ce qui reste à tester avec de vraies clés API.

Les tests automatiques utilisent un générateur de son de test (une tonalité sinusoïdale) pour vérifier la chaîne audio sans
dépenser de crédits. Ce générateur est refusé par le serveur en dehors de `ENVIRONMENT=test` : en production, seule la
vraie IA musicale est utilisée.

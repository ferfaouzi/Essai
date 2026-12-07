# Rapport de tests – AI Music Master 2027

## Édition 100 % hors ligne (APK `AIMusicMaster-Offline-release.apk`)

Testée sur émulateurs **Android 10 (API 29), Android 13 (API 33) et Android 16 (API 36)**, exécution GitHub Actions
47899046002 (commit ff605b1), APK publié dans la release `build-17`. Tous les tests sont passés sur les trois versions.

| Étape | Ce qui est vérifié | Résultat |
|---|---|---|
| Construction | APK release signé, arm64, ~1,1 Go, modèle Qwen3-1.7B Q4_K_M présent dans l'APK, **aucune permission INTERNET** (aapt2), signature vérifiée (apksigner) | ✅ |
| Modèle seul | Lancement de llama.cpp sur les prompts exportés de l'app (llm-cli), ~13 jetons/s sur le serveur CI | ✅ |
| Installation + premier lancement | Mode avion activé **avant** le premier lancement, aucun compte, aucune clé | ✅ |
| Réseau | Connexion sortante refusée ; compteurs de trafic de l'app : tx 0 → 0, rx 0 → 0 | ✅ |
| Paroles par l'IA locale | Texte qui s'affiche en direct, brouillon complet écrit par le modèle (`engine=ai`) en 120–217 s selon l'émulateur | ✅ |
| Paroles de secours | Banque de phrases (tunisien, arabe, français, anglais) quand le modèle n'est pas utilisable | ✅ |
| Styles et idées | Suggestions de style, refrain et couplets | ✅ |
| Musique | Synthé local : chanson ~157 s en M4A, rythme, instrumental, prolongation, export WAV | ✅ |
| Sauvegarde | Brouillons et chansons enregistrés automatiquement | ✅ |
| Après redémarrage | Mode avion toujours actif ; 4 chansons et brouillons retrouvés ; l'IA écrit encore | ✅ |

### Limites connues (édition hors ligne)

* Pas de voix chantée : la musique est un accompagnement instrumental synthétisé sur le téléphone.
* Les paroles en tunisien écrites par le petit modèle mélangent parfois l'arabe standard et restent simples.
* Tests faits sur émulateurs x86_64 (le modèle tourne en arm64 sur un vrai téléphone) : pas encore de test sur
  téléphone physique. Il faut au moins ~3 Go de RAM pour l'IA, sinon la banque de phrases prend le relais.
* Sans clé de signature fixe, chaque build a une signature différente : désinstaller l'ancienne version avant
  d'installer la nouvelle.

## Édition en ligne

Tous les tests ci-dessous tournent automatiquement dans GitHub Actions à chaque envoi sur `main`
(workflow « Build & test »). Le statut exact de chaque exécution est visible dans l'onglet *Actions* du dépôt.

## Résumé

| Partie | Ce qui est testé | Comment | Résultat |
|---|---|---|---|
| Backend (FastAPI) | 20 tests d'API + 1 test réel Claude (ignoré sans clé) | pytest, base SQLite, fournisseur audio de test | ✅ 20 réussis, 1 ignoré |
| Application – JVM | Sérialisation JSON, URL serveur, **parité des prompts Kotlin/Python**, requête et réponse Claude | Gradle `testDebugUnitTest` | ✅ |
| Application – lint | Lint Android | Gradle `lintDebug` | ✅ |
| Application – APK | Compilation debug + release (R8) | Gradle `assembleDebug assembleRelease` | ✅ |
| Mode serveur sur émulateur | Inscription, 5 modes du studio, génération instrumentale via la vraie file de jobs, ouverture, lecture ; rythmes, assistant (erreur lisible), bibliothèque, réglages, déconnexion | `EndToEndTest`, Android 10 (API 29), vrai backend en mode test | ✅ |
| Mode autonome sur émulateur | Voir détail ci-dessous | `LocalModeTest`, Android 10, faux serveur Claude/ElevenLabs renvoyant un vrai MP3 | ✅ |

## Mode autonome (« serveur dans l'application ») – détail du test émulateur

Claude et ElevenLabs sont remplacés par un serveur local (MockWebServer) qui répond comme les vraies API : un message
Claude avec bloc de réflexion + bloc texte JSON (sortie structurée), et un vrai fichier MP3 stéréo de 12 s pour la
musique. Tout le reste est le code de production :

1. Entrée en mode autonome depuis l'écran d'accueil.
2. Sans clé : génération refusée avec le code lisible `local_elevenlabs_key_missing`, aucun job créé.
3. Saisie des clés dans Réglages, enregistrement, vérification que la clé est **chiffrée** dans le stockage
   (le texte de la clé n'apparaît pas), bouton « Tester les clés » → « clé valide » pour Claude et ElevenLabs.
4. Mode Simple depuis l'interface : Claude écrit les paroles (vérifié : en-tête `x-api-key`, modèle
   `claude-opus-5-5`, `json_schema`), puis la musique est demandée avec un plan de composition qui contient les
   paroles écrites par Claude.
5. Chanson enregistrée : titre venant de Claude, durée 11–13 s lue par MediaCodec, forme d'onde de 160 points
   normalisée, pochette JPEG générée.
6. Écran de la chanson, lecture du fichier local puis pause.
7. Prolongation de 20 s : décodage MP3, fondu enchaîné de 3 s, encodage AAC/M4A sur le téléphone ; durée 19–23 s,
   lien vers la chanson d'origine.
8. Export WAV de la chanson prolongée : en-tête RIFF, durée correcte.
9. Enregistrement du MP3 dans *Musique/AI Music Master* via MediaStore (worker terminé avec succès).
10. Nouvelle version : réutilise les paroles stockées, aucun nouvel appel à Claude.
11. Annulation d'une génération en cours (réponse musique retardée) : statut `cancelled`, toujours annulé 9 s plus
    tard, aucune chanson ajoutée.
12. Retour au mode serveur depuis Réglages.

La parité entre le moteur du téléphone et celui du serveur est vérifiée par `PromptParityTest` : 3 cas (chanson
complète avec tous les contrôles, instrumental, paroles sans balises) comparés aux sorties exactes du backend Python
(ligne de style, prompt, plan des sections avec durées, paroles balisées, corps de requête ElevenLabs). Le backend
vérifie de son côté que ces fichiers de référence et le catalogue embarqué dans l'APK sont à jour.

## Bug trouvé et corrigé par ces tests

* Plantage à la déconnexion (ou au changement de mode) quand une chanson était chargée dans le lecteur : la barre de
  progression du mini-lecteur recevait une valeur NaN (0/0). Corrigé dans l'exécution du 7 décembre 2026.

## Ce qui n'a PAS été testé

Aucune clé Anthropic ni ElevenLabs n'était disponible pendant le développement. Donc :

* **Les vrais appels à Claude et à ElevenLabs n'ont pas été exécutés** (ni depuis le serveur, ni depuis le téléphone).
  Le format des requêtes suit la documentation des deux API et est vérifié par les tests, mais la première vraie
  génération reste à faire avec vos clés.
* **La qualité musicale et la prononciation de la Derja tunisienne** ne peuvent être jugées qu'à l'écoute de vraies
  générations.
* MiniMax via Replicate : seul le format de la requête est testé.
* Les tests émulateur tournent sur Android 10 (API 29) uniquement. Android 11 à 15 n'ont pas été testés sur émulateur.
* Pas de test sur téléphone physique.
* En mode autonome, la barre de progression pendant l'étape « composition » est une estimation de temps (ElevenLabs
  ne renvoie pas d'avancement) ; les changements d'étape, eux, sont réels. C'est la même chose en mode serveur.

## Premier essai conseillé avec de vraies clés

1. Mode autonome → Réglages → coller les deux clés → « Tester les clés » doit afficher « clé valide » deux fois.
2. Assistant : « نحب أغنية تونسية حزينة على الفراق » → vérifier les paroles et les boutons Copier.
3. Studio, mode Instrumental, 30 s → vérifier le son, la forme d'onde, le téléchargement MP3 et WAV.
4. Studio, mode Simple → une chanson chantée complète.

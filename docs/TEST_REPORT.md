# Rapport de tests – AI Music Master 2027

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

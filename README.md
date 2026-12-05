# Eaji — application Android

Application Android native d'Eaji (nom de paquet `org.eaji.app`), qui remplace l'application TWA.

- Le site **eaji.org** s'affiche dans l'application : chaque mise à jour du site est visible tout de suite.
- En natif : appels comme WhatsApp (écran plein écran même verrouillé, sonnerie, Répondre/Refuser, « Appel manqué »),
  notifications Firebase application fermée, caméra et micro (appels, lives, podcasts, publications),
  liens eaji.org qui ouvrent l'application, partage vers Eaji, écran d'ouverture « diamant ».
- Le serveur (dépôt EAjimmy, `fcm-routes.js`) envoie déjà les notifications et les appels par Firebase.

## Construire
Onglet **Actions** → **Construire Eaji Android** → **Run workflow**. Le fichier `.aab` se télécharge
en bas de la page du résultat (« Artifacts »).

## Secrets (jamais dans le code)
`GOOGLE_SERVICES_JSON`, `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`.

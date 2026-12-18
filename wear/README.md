# BLEgato — prototype Wear OS (BLE MIDI) — v0.4

La montre s'annonce comme un périphérique BLE MIDI. Le Raspberry Pi (central, BlueZ) s'y connecte comme à la ChocolatePlus. Un geste de pronosupination déclenche un Program Change qui alterne entre piano (0) et l'instrument choisi.

**Interface (3 boutons + log)**
- **Calibrer** : enregistre la position de référence (paume vers le bas). 2 s de repos après calibration pour éviter les faux déclenchements.
- **Instrument** : cycle Violon (40) → Sax (66) → Bells (10). Le label se met à jour à chaque appui.
- **Seuil** : règle la sensibilité de 0,05 à 0,50 par pas de 0,05. Plus le seuil est bas, plus le geste doit être précis.

**Comportement de détection** : le déclencheur se désarme après chaque envoi MIDI et ne se réarme que quand le bras repart de la position calibrée (distance quaternion ≥ seuil). Anti-rebond 800 ms.

## Compiler et installer
- JDK 17 + SDK Android (plateforme 34). Ouvrir le dossier dans Android Studio, ou en ligne de commande : `gradle wrapper --gradle-version 8.7` (une fois), puis `./gradlew installDebug`.
- Sur la montre : options pour développeurs, débogage ADB et débogage Wi-Fi, puis `adb pair IP:PORT` et `adb connect IP:PORT`.

## Côté Pi (le Pi est le central : tout se passe ici)
Montre : lancer l'app (l'écran reste allumé, l'annonce n'est active qu'app au premier plan). Puis sur le Pi :

    bluetoothctl
    power on
    scan on          # repérer le nom de la montre et son adresse
    pair   XX:XX:XX:XX:XX:XX   # optionnel, essayer sans d'abord
    trust  XX:XX:XX:XX:XX:XX
    connect XX:XX:XX:XX:XX:XX

Vérifier le port MIDI : `aconnect -l`, puis le relier à Qtractor (fenêtre Connexions MIDI ou `aconnect`).

## Points à observer
1. Le Pi voit la montre et se connecte ? Le port ALSA apparaît ?
2. Les Program Change arrivent dans Qtractor et alternent piano ↔ instrument ?
3. Après fermeture/réouverture de l'app, reconnexion automatique ou manuelle ? (adresse BLE de la montre susceptible de changer)
4. Latence ressentie, consommation.
5. Le seuil par défaut (0,15) convient-il sur le terrain, ou faut-il ajuster ?

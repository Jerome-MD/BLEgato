# BLEgato — Document de suivi de projet

## 1. Présentation

**Objectif** : envoyer des messages MIDI (Program Change, Sustain, Note On) depuis une Samsung Watch 7 (Wear OS) vers un Raspberry Pi (RPiOS) exécutant Qtractor, par BLE. Un geste physique sur le musicien (pronosupination, cheville, tête) déclenche le changement d'instrument ou l'effet.

**Matériel**
- Montre : Samsung Watch 7 (Wear OS), gyroscope/accéléromètre, capteur de rotation.
- Raspberry Pi : RPiOS, BlueZ, ALSA, Qtractor.
- Référence : pédale MIDI BLE M-Vave ChocolatePlus (connectée nativement en ALSA, vue dans `aconnect -l` et Qtractor).

**Contrainte identifiée** : Wear OS ne permet pas à une application d'exposer un périphérique MIDI BLE standard reconnu nativement par BlueZ/ALSA comme le fait la ChocolatePlus. Il faut donc un **logiciel de pont côté RPi** (récepteur BLE → port MIDI virtuel ALSA/JACK). La montre est un **serveur GATT BLE MIDI** custom ; le Pi est le **central**.

---

## 2. État actuel du code

### Arborescence
```
/home/hermes/BLEgato/
├── app/                          # Module téléphone/tablette (package com.example.blegato)
│   └── src/main/java/com/example/blegato/MainActivity.kt   # Client BLE : scanne et se connecte à un périphérique MIDI (nom contenant "blegato"/"pi"/"raspberry")
├── wear/                         # Module Wear OS (package io.github.jeromemd.blegato)
│   ├── app/src/main/java/io/github/jeromemd/blegato/
│   │   ├── MainActivity.kt       # UI montre : détection du geste (paume bas → haut → bas = PC), calibration, écran allumé, logs
│   │   └── BleMidiServer.kt      # Serveur GATT BLE MIDI (service + caractéristique), publicité BLE, notifications vers le central
│   │   └── README.md                 # Documentation d'installation et de test
│   └── build.gradle.kts, settings.gradle.kts, etc.
├── pi/                           # Pont Python côté RPi (bleak → ALSA) — à créer
├── montre.btsnoop                # Capture BT : montre publie, aucune tentative de connexion du Pi
├── montre2.btsnoop               # Idem, 2e tentative
└── pedale.btsnoop                # Capture BT : pédale connectée avec succès (Handle 64), puis déconnexion lors de l'échange de features
```

### Spécifications BLE existantes (wear)
- **Service MIDI** : `03B80E5A-EDE8-4B33-A751-6CE34EC4C700`
- **Caractéristique MIDI** : `7772E5DB-3868-4112-A1A9-F2669D106BF3`
- **CCCD (notifications)** : `00002902-0000-1000-8000-00805F9B34FB`
- Format des paquets : en-tête BLE MIDI avec horodatage (13 bits) + message MIDI (ex. Program Change `0xC0 | canal`, programme).
- Publicité BLE : inclut l'UUID du service MIDI, nom de l'appareil dans le scan response.

### Limites connues
- Wear v0.4 compilé mais non encore testé sur la montre.
- L'adresse BLE de la montre est aléatoire et change (~toutes les 15 min si non appairé) : le Pi ne peut pas se reconnecter automatiquement sans re-découverte.
- Détection de geste sur le wear : seuil réglable (0.05–0.50), état armé/désarmé pour éviter les redéclenchements, temps mort de 2s post-calibration. À valider sur le terrain.
- Pont RPi : opérationnel (FR-09 validé). Connexion Pi ↔ montre établie, changement d'instrument par bouton confirmé.

---

## 3. Exigences fonctionnelles

### FR-01 — Émission BLE MIDI
La montre publie un service GATT BLE MIDI standard et accepte une connexion centrale depuis le Pi.

### FR-02 — Mode 1 : boucle Program Change par pronosupination
- La montre est au poignet.
- Un mouvement de pronosupination (paume haut ↔ paume bas) détecté par le capteur de rotation déclenche l'envoi d'un Program Change.
- Les PC alternent selon une liste configurée (ex. 0 → 40 → 0 → 40…).
- Déclenchement sur le changement d'état (aller-retour), avec anti-rebond.

### FR-03 — Mode 2 : pédale de sustain (CC 64), montre à la cheville droite
- La montre est fixée à la cheville droite.
- Lever le pied / plier le genou et reposer le pied envoie un Control Change 64 (Sustain) avec valeur 127 (enfoncé) puis 0 (relâché), ou toggle on/off.
- Geste : inclination de la cheville.

### FR-04 — Mode 3 : Program Change par mouvement de cheville gauche
- La montre est fixée à la cheville gauche.
- Mouvement distinct (ex. lever le pied, rotation de cheville) déclenche un Program Change selon la liste configurée.
- Ne doit pas être confondu avec les vibrations du piano.

### FR-05 — Mode 4 : Note On par mouvement de tête
- La montre est au poignet (bras qui suit la tête) ou fixée sur un support tête (si possible).
- Mouvement de tête vers la gauche ou la droite déclenche une Note On (canal, note, vélocité configurables).
- Retour à l'état repos = Note Off (optionnel).

### FR-06 — Sélection des Program Change (modes 1 et 3)
- Menu sur la montre pour choisir la liste des PC (2 ou 3 valeurs).
- Exemples : Piano (0), Violon (40), Trompette (56), etc.
- Navigation : lunette digitale ou swipe.

### FR-07 — Sélection instrument + note (mode 4)
- Menu pour choisir l'instrument (banque de sons / programme MIDI, ex. percussion) et la note MIDI (0-127).
- La vélocité peut être fixe ou proportionnelle à l'amplitude du mouvement.

### FR-08 — Calibration (tous les modes)
- Menu de calibration pour enregistrer les références (paume haut, paume bas, pied repos, tête centrée, etc.).
- Ajustement des seuils de détection et du débounce (anti-rebond).

### FR-09 — Pont RPi côté ALSA
- Logiciel sur le RPi (Python `bleak` + `python-rtmidi` ou équivalent) qui :
  1. Scanne et se connecte à la montre (en gérant l'adresse BLE changeante).
  2. Reçoit les messages BLE MIDI.
  3. Les injecte dans un port MIDI virtuel ALSA (`snd-virmidi` ou `snd-seq-dummy`).
- Qtractor se connecte à ce port virtuel comme il le fait déjà avec la ChocolatePlus.

### FR-10 — Intégration Qtractor
- Aucun changement dans Qtractor. Connexion MIDI via la fenêtre Connexions ou `aconnect`.

### FR-11 — Mode 5 (futur) : défilement de partition par mouvement de pied/jambe
- La montre est fixée à la cheville ou à la jambe.
- Un mouvement distinct (ex. lever le pied, balancier jambe) envoie un message MIDI (ex. Control Change ou Note On dédié) destiné à une tablette ou un PC exécutant un lecteur de partition (partiture numérique).
- Ce message est mappé, côté tablette/PC, à l'action « page suivante / précédente » ou « défiler d'une portée ».
- Ce mode est à implémenter après validation des modes 1-4 ; il figure en fin de roadmap.

---

## 4. Spécifications techniques

### Architecture
```
Montre (Wear OS, serveur GATT BLE MIDI)
   │ BLE (notify)
   ▼
RPi (central BlueZ) → Pont Python (bleak → rtmidi ALSA) → Port MIDI virtuel ALSA
                                                   │
                                                   ▼
                                             Qtractor (entrée MIDI)
```

### Protocole
- BLE MIDI over GATT (spécification Bluetooth SIG).
- Paquets : en-tête avec timestamp + 1 à 3 octets MIDI.
- Notifications GATT activées par le central (CCCD).

### Capteurs et seuils
- Pronosupination : `Sensor.TYPE_ROTATION_VECTOR`, comparaison quaternion avec références calibrées.
- Cheville : accéléromètre + gyroscope (inclinaison, pic d'impact).
- Tête : accéléromètre (mouvement latéral brusque).

### Interface utilisateur montre (écran circulaire Wear OS)
- Écran principal : affichage du mode actif, du PC/note en cours, statut de connexion BLE.
- Navigation : swipe ou lunette digitale entre les modes.
- Menus :
  - Sélection mode (1, 2, 3, 4, et 5 en futur).
  - Sélection PC (modes 1, 3) : liste 2 ou 3 valeurs.
  - Sélection instrument + note (mode 4).
  - Calibration (tous les modes).
- Feedback : vibration courte à chaque détection de geste et changement de tuile.

### Dépendances
- Android SDK platform 34, JDK 17, Gradle 8.7, Kotlin 1.9.
- Côté RPi : Python 3, `bleak`, `python-rtmidi` (backend ALSA), module noyau `snd-virmidi` ou `snd-seq-dummy`.

---

## 5. Roadmap (évolution)

| Phase | Objectif | Livrable |
|-------|----------|----------|
| **P1** | Valider la connexion Pi ↔ montre et le pont BLE → ALSA | Script Python de pont fonctionnel, port ALSA visible dans `aconnect -l` et Qtractor |
| **P2** | Implémenter les 4 modes + calibration sur la montre | APK Wear OS avec menus, détection de geste, envoi MIDI adapté |
| **P3** | Tests d'intégration avec Qtractor | Changement d'instrument piano↔violon, sustain, note on, sans latence bloquante |
|| **P4** | Packaging et documentation | APK signé, README, dépôt GitHub open-source, lien de don (Ko-fi/PayPal) |
|| **P5 (futur)** | Mode 5 : défilement de partition par mouvement de pied/jambe | Détection geste jambe, message MIDI dédié, documentation de mappage sur tablette/PC |

---

## 6. Risques et questions ouvertes

- **Adresse BLE changeante** : la montre tourne avec une adresse aléatoire résolvable (~15 min). Le script de pont doit re-scanner et se reconnecter à chaque changement.
- **Consommation batterie** : publicité BLE en continu + capteurs allumés réduisent l'autonomie de la montre.
- **Latence** : BLE + pont Python + ALSA → délai à mesurer pour jeu en temps réel.
- **Faux déclenchements** : vibrations du piano, mouvements involontaires du pied ou de la tête.
- **Choix du geste final** : à valider sur le terrain (cheville gauche vs droite, tête, poignet, pied/jambe pour le mode 5).
- **Connexion Pi ↔ montre** : difficultes observées en test réel (adresse BLE changeante, appairage instable). Le script de pont côté Pi doit gérer la re-découverte et la reconnexion automatique à chaque changement d'adresse.

---
*Document généré à partir de l'exploration du code source existant et des spécifications utilisateur.*

---

## 7. État d'avancement (fait / à faire)

### ✅ Fait
- Structure du projet : `app/` (téléphone), `wear/` (montre), `pi/` (pont opérationnel) à la racine de `BLEgato/`
- Wear v0.4 : `MainActivity.kt` avec détection par seuil unique (armé/désarmé, temps mort 2s post-calibration), bouton sensibilité (0.05–0.50), alternance piano ↔ instrument en cours, calibration simple
- Wear : `BleMidiServer.kt` (service GATT BLE MIDI, publicité, notifications)
- Module téléphone `app/` : client BLE existant (scan, connexion, alternance piano/violon)
- Module `pi/` : pont Python `bleak` → ALSA opérationnel, connexion Pi ↔ montre validée, changement d'instrument par bouton confirmé

### ⏳ À faire
- Compiler et installer le wear sur la Samsung Watch 7 (JDK 17, SDK 34, Gradle 8.7)
- Tester la stabilité de la reconnexion Pi ↔ montre après changement d'adresse BLE
- Tests d'intégration avec Qtractor (FR-02, FR-03, FR-04, FR-05)
- Seuils de détection à ajuster sur le terrain
- Packaging et documentation (P4)
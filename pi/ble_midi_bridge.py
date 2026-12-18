#!/usr/bin/env python3
"""
BLEgato Bridge : récepteur BLE MIDI (montre Samsung Watch 7) -> port MIDI virtuel ALSA.
Le RPi est le central BlueZ ; la montre est le peripherique GATT BLE MIDI.
Les messages reçus sont injectes dans un port ALSA virtuel que Qtractor voit comme
une entree MIDI classique (comme la pedale ChocolatePlus).

Dependances : pip install bleak python-rtmidi
Module noyau conseille : sudo modprobe snd-seq-dummy (ou snd-virmidi)
"""

import asyncio
import logging
import signal
import sys
from typing import Optional

from bleak import BleakClient, BleakScanner
from bleak.backends.device import BLEDevice
from rtmidi import MidiOut

# UUIDs du service et de la caracteristique BLE MIDI (definis dans BLEgato-wear/BleMidiServer.kt)
MIDI_SERVICE_UUID = "03B80E5A-EDE8-4B33-A751-6CE34EC4C700"
MIDI_CHAR_UUID = "7772E5DB-3868-4112-A1A9-F2669D106BF3"
CCCD_UUID = "00002902-0000-1000-8000-00805F9B34FB"

VIRTUAL_PORT_NAME = "BLEgato Bridge"

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s",
)
log = logging.getLogger("blegato-bridge")


class BLEMidiBridge:
    def __init__(self):
        self.midi_out: Optional[MidiOut] = None
        self.client: Optional[BleakClient] = None
        self._running = True
        self._reconnect_delay = 2.0

    def setup_midi(self):
        """Ouvre un port MIDI virtuel ALSA visible par aconnect et Qtractor."""
        self.midi_out = MidiOut()
        self.midi_out.open_virtual_port(VIRTUAL_PORT_NAME)
        log.info(f"Port MIDI virtuel ALSA ouvert : {VIRTUAL_PORT_NAME}")

    def send_midi(self, data: bytes):
        """Envoie un message MIDI sur le port virtuel ALSA."""
        if self.midi_out is None:
            return
        try:
            self.midi_out.send_message(list(data))
        except Exception as e:
            log.error(f"Erreur envoi MIDI : {e}")

    @staticmethod
    def parse_ble_midi(packet: bytes) -> bytes:
        """
        Retire l'en-tete BLE MIDI (timestamp 13 bits sur 2 octets) et
        retourne les octets MIDI purs.
        Format BLE MIDI : [header_hi | header_lo] [midi bytes...]
        header_hi bit7 = 1, bits 6-0 = timestamp[12:7]
        header_lo bit7 = 1, bits 6-0 = timestamp[6:0]
        """
        if len(packet) < 3:
            return b""
        return packet[2:]

    def notification_handler(self, sender, data: bytearray):
        """Callback appelée a chaque notification BLE de la montre."""
        midi_bytes = self.parse_ble_midi(bytes(data))
        if not midi_bytes:
            return
        log.info(f"BLE MIDI recu : {midi_bytes.hex(' ')}")
        self.send_midi(midi_bytes)

    async def find_watch(self) -> Optional[BLEDevice]:
        """
        Scanne et retourne le premier peripherique annonçant le service MIDI.
        On filtre par UUID (et non par adresse MAC) car l'adresse de la montre
        change regulierement (adresse aleatoire resolvable).
        """
        log.info(f"Recherche montre BLE MIDI (UUID service : {MIDI_SERVICE_UUID})...")
        try:
            device = await BleakScanner.find_device_by_filter(
                lambda d, adv: MIDI_SERVICE_UUID.lower()
                in [str(u).lower() for u in (adv.service_uuids or [])],
                timeout=8.0,
            )
        except Exception as e:
            log.error(f"Echec du scan BLE : {e}")
            return None

        if device:
            log.info(f"Montre trouvee : {device.name} ({device.address})")
        else:
            log.info("Montre introuvable")
        return device

    async def connect_and_run(self):
        """Boucle principale : cherche, connecte, notifie, reconnecte si besoin."""
        self.setup_midi()

        while self._running:
            self.client = None
            device = await self.find_watch()
            if device is None:
                log.info("Montre introuvable, nouvel essai dans 5 s...")
                await asyncio.sleep(5)
                continue

            log.info(f"Tentative de connexion vers {device.address}")
            try:
                async with BleakClient(device, timeout=15.0) as client:
                    self.client = client
                    if not client.is_connected:
                        log.info("Echec de la connexion")
                        await asyncio.sleep(self._reconnect_delay)
                        continue

                    log.info(f"Connecte a {device.address}")

                    # Verifier que le service et la caracteristique existent
                    svc = client.services.get_service(MIDI_SERVICE_UUID)
                    if svc is None:
                        log.info("Service MIDI non trouve sur le peripherique")
                        await asyncio.sleep(self._reconnect_delay)
                        continue

                    char = svc.get_characteristic(MIDI_CHAR_UUID)
                    if char is None:
                        log.info("Caracteristique MIDI non trouvee")
                        await asyncio.sleep(self._reconnect_delay)
                        continue

                    # Activer les notifications (ecriture du descripteur CCCD)
                    await client.start_notify(char, self.notification_handler)
                    log.info("Notifications BLE MIDI activees")

                    # Boucle tant que connecte
                    while self._running and client.is_connected:
                        await asyncio.sleep(1.0)

                    log.info("Deconnecte de la montre")
                    try:
                        await client.stop_notify(char)
                    except Exception:
                        pass

            except Exception as e:
                log.error(f"Erreur de connexion : {e}")

            if self._running:
                log.info(f"Reconnexion dans {self._reconnect_delay:.0f} s...")
                await asyncio.sleep(self._reconnect_delay)
                self._reconnect_delay = min(self._reconnect_delay * 1.5, 30.0)

    def stop(self):
        self._running = False


async def main():
    bridge = BLEMidiBridge()
    loop = asyncio.get_running_loop()

    def handle_signal():
        log.info("Signal d'arret recu")
        bridge.stop()

    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, handle_signal)
        except NotImplementedError:
            pass

    await bridge.connect_and_run()


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        pass

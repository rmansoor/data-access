# VFS-Verbindungen

VFS-Verbindungen (CWBA-392; vor Helix 1.1 **Cloud-Verbindungen**) zu Amazon S3 und S3-kompatiblen Speichern, Azure Blob
Storage und Google Cloud Storage sind aus data-access in das Plugin **helix-cloud-storage** umgezogen (CWBA-573). Wie
man sie anlegt, freigibt und nutzt, und die geplante Ausgabe dorthin, beschreibt die README des Plugins:
Repository `pentaho-platform`, `helix-cloud-storage-plugin/README.md`.

[English](vfs-connections.md)

Bei data-access bleiben:

- **Datasets** lesen Dateien aus den VFS-Verbindungen, die für ihren Besitzer freigegeben sind, über den Dienst des
  Plugins. Ohne das Plugin wird keine VFS-Verbindung angeboten, und ein Dataset, das aus einer liest, schlägt mit einer
  entsprechenden Meldung fehl; PDI-Dateiverbindungen funktionieren wie bisher.
- **Die Verbindungsdatei und ihr Schlüssel.** Die Verbindungen bleiben in `/etc/datasets/secure/vfs-connections.json`,
  ihre Geheimnisse verschlüsselt mit dem Schlüssel von data-access (`system/helix-data/secrets.key` oder die Datei aus
  `pentaho.datasets.secretKeyFile`): **die Schlüsseldatei mit dem Server sichern**. Server von vor CWBA-755 hatten ihn in
  `system/data-access/secrets.key`; er wird beim Start an den neuen Ort kopiert und nie gelöscht. Liegen an beiden Orten
  verschiedene Schlüssel, bleiben die gespeicherten Geheimnisse gesperrt, und das Protokoll nennt beide Dateien: Richtig
  ist der Schlüssel, mit dem sich die gespeicherten Verbindungen öffnen lassen. Diesen in `system/helix-data` behalten,
  den anderen entfernen.
- **Die Übernahme der Cloud-Verbindungen.** Beim Start von data-access werden, wenn `vfs-connections.json` noch fehlt,
  die Verbindungen der früheren Datei (`cloud-connections.json`) einmal dorthin geschrieben: IDs, Freigaben und
  Geheimnisse bleiben erhalten. Die frühere Datei und der Schlüssel werden nie verändert.
- **Die frühere Datei entfernen (CWBA-542).** Die Übernahme behält `cloud-connections.json`, damit die vorherige Version
  wieder eingesetzt werden kann; sie enthält noch die verschlüsselten Geheimnisse inzwischen gelöschter Verbindungen.
  Nach bestätigtem Upgrade kann ein Administrator sie unter **Verwaltung › Daten & Pipelines › Verbindungen** entfernen: Die
  Karte *Frühere Cloud-Verbindungsdatei* zeigt die letzte Änderung und den Inhalt (Name und Typ jeder Verbindung und ob
  sie noch eine VFS-Verbindung ist; nie ein Geheimnis). **Frühere Datei entfernen…** fragt zuerst und löscht sie dann
  endgültig, nicht in den Papierkorb. Abgelehnt wird das, solange die Verbindungen noch nicht in
  `vfs-connections.json` übernommen sind oder eine der Dateien nicht gelesen werden kann.
- **Alte Adressen** antworten mit `308` und der Adresse des Plugins (Methode, Inhalt und Query bleiben erhalten).
- **Namen.** Eine VFS-Verbindung kann nicht den Namen einer PDI-Dateiverbindung tragen (ohne Groß-/Kleinschreibung);
  bestehende Verbindungen mit einem solchen Namen bleiben erhalten.

# VFS-Verbindungen

VFS-Verbindungen (CWBA-392) sind die benannten, freigegebenen Verbindungen zu Dateispeichern, über die Helix Dateien liest und schreibt: Amazon S3 und S3-kompatible Speicher, Azure Blob Storage (und Data Lake Gen2 über den Blob-Endpunkt) sowie Google Cloud Storage. Vor Helix 1.1 hießen sie **Cloud-Verbindungen** (CWBA-367). Administration › Einstellungen › **VFS-Verbindungen** ist dieselbe Seite unter neuem Namen.

[English](vfs-connections.md)

## Für Administratoren

### Verbindung anlegen
Administration › Einstellungen › VFS-Verbindungen › **VFS-Verbindung hinzufügen**. Wählen Sie Typ, Anmeldeart, Bucket (S3, Google Cloud Storage) oder Container (Azure) und optional einen Ordner darin. Die Verbindung ist auf diesen Ordner beschränkt: Wer sie verwendet, erreicht nichts oberhalb davon, egal wie ein Pfad geschrieben wird (`..`, absolute Pfade, `%2e%2e`, `${Variablen}` und Backslashes werden abgewiesen).

Mit **Verbindung testen** vor dem Speichern wird der Stammordner mit den eingegebenen Zugangsdaten aufgelistet. Geben Sie jeder Verbindung die engsten Zugangsdaten, die ihre Aufgabe erlauben: nur lesende Zugangsdaten für eine Verbindung, in die niemand schreiben soll.

### Geheimnisse
Geheimnisse (geheime Schlüssel, SAS-Token, Client-Geheimnisse, Dienstkontoschlüssel) sind nur schreibbar. Sie werden verschlüsselt gespeichert (AES-256-GCM, an Verbindung und Feld gebunden), mit einem Schlüssel, der auf dem Server außerhalb des Repositorys liegt (`system/data-access/secrets.key` im Solution-Ordner oder die Datei der Systemeigenschaft `pentaho.datasets.secretKeyFile`). Ein gespeichertes Geheimnis wird nur als „gespeichert“ angezeigt. Wenn Sie die Adresse einer Verbindung ändern (den Endpunkt, das Speicherkonto, den Mandanten für die Anmeldung oder den Bucket, wenn er Teil des Hostnamens ist), geben Sie ihre Geheimnisse neu ein, auch für den Verbindungstest. Für eine andere Region derselben AWS-Partition sind keine neuen Geheimnisse nötig. Keine Antwort der REST-API, keine Logzeile und keine Fehlermeldung enthält eines. Eine Repository-Sicherung enthält nur Chiffrat: **Sichern Sie die Schlüsseldatei zusammen mit dem Server.** Ohne sie müssen gespeicherte Geheimnisse neu eingegeben werden.

### Freigabe und Berechtigungen
Eine Verbindung wird für **Rollen** und **Benutzer** freigegeben. Jede Freigabe enthält bis zu drei getrennte Berechtigungen:

| Berechtigung | Erlaubt |
|---|---|
| **Lesen** | Dateien auflisten, prüfen und lesen |
| **Schreiben** | Dateien und Ordner anlegen, ersetzen und löschen (Person oder Pipeline) |
| **Geplante Ausgabe** | Die Ausgabe geplanter Berichte aufnehmen, sonst nichts |

Keine schließt eine andere ein. Ein Benutzer hat die Vereinigung der Freigaben, die ihn nennen, und der Freigaben für seine Rollen. Administratoren können jede Verbindung **lesen** und verwalten, schreiben oder Ausgaben empfangen aber nur dort, wo sie wie alle anderen freigegeben sind.

Berechtigungen werden bei **jedem Aufruf** für den handelnden Benutzer geprüft: den Aufrufer oder, bei einem Lauf, den Besitzer des Zeitplans. Die Rollen werden in diesem Moment vom Benutzer- und Rollendienst der Plattform gelesen, nie aus einer Sitzung: Eine Rolle, die nur die angemeldete Sitzung trägt, zählt nicht. Ein Dataset merkt sich die Verbindung, mit der es gespeichert wurde, über ihre ID: Eine Umbenennung stört es nicht, und eine andere Verbindung, die später den Namen übernimmt, wird nicht an ihrer Stelle verwendet (das Dataset meldet, dass die Verbindung fehlt). Ein Dataset, das gespeichert wurde, bevor Datasets die ID kannten, findet seine Verbindung noch über den Namen: Solange es eines gibt, lässt sich die Verbindung nicht umbenennen, und die Ablehnung nennt dieses Dataset. Einmal speichern merkt sich die ID. Auch eine PDI-Verbindung gleichen Namens wird nie stattdessen verwendet. Für Rollen, die die Plattform selbst führt, scheitert nach dem Entzug einer Rolle oder einer Freigabe schon der nächste Aufruf. Bei Gruppen aus Single Sign-on zählt eine Änderung ab der nächsten Anmeldung des Benutzers, und die anderen Server eines Clusters laden sie alle 5 Minuten neu. Wer eine Verbindung nicht verwenden darf, bekommt dieselbe Antwort, ob es sie gibt oder nicht (dieselben Worte, derselbe Fehlercode und Status), in Datasets, im Dateibrowser von Pipelines und bei geplanten Ausgaben. So erfährt niemand, welche Verbindungen es gibt. Administratoren finden den Grund im Audit-Log: `refused FORBIDDEN` für eine Verbindung, die nicht freigegeben ist, `refused NOT_FOUND` (oder `reason=no-such-connection`) für eine, die es nicht gibt.

### Wer nach dem Update einen Unterschied bemerkt
Bisher las ein Dataset Cloud-Dateien immer mit den Rollen **der angemeldeten Sitzung** (nicht nur als Ersatz), und die geplante Ausgabe nahm die Rollen der Sitzung, wenn die Plattform für den Benutzer keine nannte. Jetzt fragen beide bei jedem Aufruf den Rollendienst der Plattform, und nichts springt für ihn ein. Das merken:

- **Single-Sign-on-Benutzer mit `sso.user-store=none`**, die der eingestellte Benutzerdienst nicht kennt: Die Plattform nennt für sie keine Rollen, es gelten nur Freigaben, die den Benutzer selbst nennen;
- **Single-Sign-on-Benutzer, die auch LDAP kennt**: Es zählen nur ihre LDAP-Rollen, nicht die Gruppen der Anmeldung;
- **Personen, die „Sicherheit verwalten“ über eine andere Rolle als Administrator haben**: Sie können Verbindungen verwalten, lesen aber alle Verbindungen nur über die Rolle Administrator. Geben Sie die Verbindung für ihre Rolle frei oder weisen Sie ihnen diese Rolle zu.

Öffnen Sie nach dem Update einige Verbindungen als Benutzer jeder Art und prüfen Sie, dass weiter funktioniert, was vorher ging.

### Anmeldung mit der Identität des Servers (IAM)
Eine S3-Verbindung, die sich mit **der IAM-Rolle des Servers** anmeldet, handelt für alle, für die sie freigegeben ist, mit der Identität des Serverprozesses. Geben Sie sie nur für Personen frei, die das dürfen. Ihr Endpunkt bleibt leer oder ist eine der eigenen Adressen von Amazon S3 über https, zum Beispiel ein privater (VPC-)Endpunkt; ein anderer S3-kompatibler Speicher braucht Zugriffsschlüssel. Eine anders gespeicherte Verbindung bleibt erhalten, kann aber erst wieder verwendet werden, wenn ihr Endpunkt oder ihre Anmeldung geändert wurde.

### Protokoll (Audit)
Jede Verwendung des Speichers einer Verbindung, erlaubt oder abgewiesen, schreibt eine Zeile auf den Logger `org.pentaho.platform.vfs.audit` mit Stufe INFO (in der `log4j2.xml` der Webanwendung): Benutzer, Verbindung, Vorgang, Pfad und Ergebnis, nie ein Geheimnis oder Dateiinhalt. Das gilt auch für Abweisungen, die Datasets oder die geplante Ausgabe vor dem Zugriff auf den Speicher entscheiden: `list` oder `read` bei einem Dataset (mit dessen Besitzer als Benutzer, wenn er nicht lesen darf), `output-check` beim Speichern oder Ausführen eines Zeitplans und `output-folders` im Zeitplandialog. Änderungen an den Verbindungen selbst stehen auf demselben Logger.

### Umstieg von Cloud-Verbindungen
Beim ersten Lesen nach dem Update überträgt der Server die Verbindungen des bisherigen Speichers (`cloud-connections.json`) einmalig nach `vfs-connections.json`. IDs, Namen, Einstellungen, Wurzel und Zeitstempel bleiben. Die verschlüsselten Geheimnisse bleiben Byte für Byte erhalten und werden mit demselben Schlüssel entschlüsselt: Es muss nichts neu eingegeben werden. Alle, für die eine Verbindung freigegeben war, können weiter lesen; war die geplante Ausgabe erlaubt, erhalten diese Freigaben und die Rolle Administrator zusätzlich **Geplante Ausgabe**. Niemand erhält **Schreiben**. Die alte Datei bleibt unverändert. Wird die vorherige Version wieder eingespielt, kehren deshalb auch Verbindungen und Freigaben zurück, die seit dem Update entfernt wurden, und die alte Datei enthält weiter die verschlüsselten Geheimnisse inzwischen gelöschter Verbindungen. Löschen Sie die alte Datei, sobald Sie nicht mehr zurück müssen.

### REST-API
`/plugin/data-access/api/v2/settings/vfs-connections`. Der bisherige Pfad `/settings/cloud-connections` antwortet mit **308** und verweist auf denselben Pfad samt Query. Die alten Anfragefelder (`bucket`, `roles`, `users`, `allowOutput`) werden weiter gelesen; die Antworten haben die neue Form (`container`, `shares`).

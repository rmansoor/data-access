# Beispiel-Datasets

Die Beispiel-Datasets von Helix kommen mit den **Beispielpaketen** (CWBA-1126): Das Paket jedes Unternehmens bringt seine eigenen mit. Ein Server installiert sie nur, wenn ein Administrator das Paket mit dem Plugin-Manager installiert. Ein Server ohne Beispielpakete hat kein Beispiel-Dataset. Es sind gewöhnliche Datasets: Ein Administrator kann sie wie jedes andere ändern, freigeben oder löschen.

[English](sample-datasets.md)

| Dataset | Beispielpaket | Daten | Zeigt |
|---|---|---|---|
| `healthcare-encounters-by-region` | `samples-meridian-health` | Beispieldatenbank Healthcare | Zeilensicherheit: Die Rolle **Regional Analyst** sieht nur die Region West |
| `saas-mrr-by-plan` | `samples-flowboard-saas` | Beispieldatenbank SaaS (Flowboard) | Monatlich wiederkehrender Umsatz, Lizenzen und neuer Netto-MRR nach Tarif und Monat |
| `retail-sales-by-region` | `samples-retail` | Beispieldatenbank Retail | Zeilensicherheit: **Regional Analyst** sieht nur Kunden der Region West |

## Wie sie installiert werden
- Der Beispiel-Importer der Plattform installiert die Datasets eines Pakets beim Start nach der Installation des Pakets, nach der Verbindung des Pakets (`Healthcare`, `SaaS`, `Retail`). Den Start hält das nicht auf.
- Dieses Plugin legt jedes Dataset an, prüft und veröffentlicht es, als **Administrator**: der erste Benutzer, nach Namen ohne Groß- und Kleinschreibung, der die Administratorrolle hat. Dieser Administrator wird Eigentümer. Solange niemand die Rolle hat, warten die Datasets, und der nächste Start versucht es erneut.
- Der Importer vermerkt jedes Dataset im Datensatz des Pakets (`/etc/samples/<Paket>.json`). Ein gelöschtes Dataset wird **nicht** erneut installiert, auch nicht von einer neuen Version des Pakets.
- Ein Dataset, dessen ID schon vergeben ist, bleibt, wie es ist.
- Eine neue Version eines Pakets ersetzt ein Dataset nur, wenn niemand es geändert hat. Das Entfernen des Pakets entfernt ein unverändertes Dataset, außer Berichte verwenden, was es veröffentlicht hat.

## Server, die die Beispiel-Datasets schon hatten
Vor CWBA-1126 installierte dieses Plugin die Beispiel-Datasets selbst, wenn der Server mit `helix.samples.install=true` (oder `HELIX_SAMPLES_INSTALL=true`) startete, und vermerkte sie in `/etc/datasets/samples-installed.json`. Diese Einstellung gibt es nicht mehr: Sie wird ignoriert. Bekommt ein solcher Server die Beispielpakete, liest der Importer diese Datei einmal: Ein darin aufgeführtes Dataset übernimmt sein Paket, und eines, das ein Administrator gelöscht hat, bleibt gelöscht. Die Datei bleibt, wie sie ist.

## Zeilensicherheit in den Beispielen Healthcare und Retail
`healthcare-encounters-by-region` und `retail-sales-by-region` haben dieselben Zeilenregeln, auf der Region der Einrichtung und der Region des Kunden: **Regional Analyst** sieht die Region West; Administrator, Power User, Business Analyst, Report Author und Schedule Power User sehen alle Zeilen. Sobald ein Dataset eine Zeilenregel hat, sieht eine Rolle ohne Regel **keine Zeilen**. Der Beispielbenutzer `viewer` (ohne Rolle) sieht daher das Dataset, aber keine Daten. Das ist Absicht: Es zeigt die Regel. Die Pakete legen die Rolle Regional Analyst an. Die Beispielbenutzer werden unter Verwaltung › Server › Wartung › **Beispielbenutzer…** angelegt.

## Protokollmeldungen
Die Meldungen beginnen mit `Installed the dataset` oder `The dataset`, vom Logger `org.pentaho.platform.dataaccess.dataset.service.PackageDatasetInstaller`; die `log4j2.xml` des Servers zeigt ihn mit Stufe `INFO`. Die eigenen Zeilen des Beispiel-Importers (`Samples package …` und `helix.audit.samples`) sagen, was jeder Start getan hat.

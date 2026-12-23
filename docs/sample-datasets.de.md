# Beispiel-Datasets

Helix liefert einige Beispiel-Datasets mit (CWBA-525). Die Demo- und Testversions-Downloads installieren sie einmal, beim ersten Start eines neuen Servers, damit eine neue Installation etwas zum Ausprobieren hat. Ein Produktionsserver installiert keine, solange Sie sie nicht einschalten. Es sind gewöhnliche Datasets: Ein Administrator kann sie ändern, freigeben oder löschen wie jedes andere.

[English](sample-datasets.md)

| Dataset | Daten | Zeigt |
|---|---|---|
| `healthcare-encounters-by-region` | Beispieldatenbank Healthcare | Zeilensicherheit: Die Rolle **Regional Analyst** sieht nur die Region West |
| `saas-mrr-by-plan` | Beispieldatenbank SaaS (Flowboard) | Monatlich wiederkehrender Umsatz, Lizenzen und Netto-Neu-MRR nach Tarif und Monat |
| `retail-sales-by-region` (seit Version 2 des Beispielsatzes) | Beispieldatenbank Retail | Zeilensicherheit: Die Rolle **Regional Analyst** sieht nur Kunden der Region West |

## Wie sie installiert werden
- Der Installer läuft im Hintergrund, nachdem der Server gestartet ist. Er verzögert den Start nicht.
- Er installiert und veröffentlicht die Datasets als **Administrator**: als der dem Namen nach erste Benutzer mit der Administratorrolle. Einen festen Benutzernamen verwendet er nie. Dieser Administrator wird ihr Eigentümer. Hat noch kein Benutzer die Rolle, wartet er, schreibt eine Warnung ins Log und versucht es alle 30 Sekunden erneut.
- Er wartet auf die Beispielverbindungen (`Healthcare`, `SaaS`, `Retail`), die der Standardinhalt beim ersten Start anlegt. Ein Beispiel, dessen Verbindung fehlt, wartet, die anderen werden installiert. Nach einer halben Stunde hört er bis zum nächsten Start auf. Ein Server, der vor dem Retail-Beispiel eingerichtet wurde, hat keine Verbindung `Retail`: Importieren Sie `samples.zip` (oder legen Sie die Verbindung an), um das Retail-Beispiel zu erhalten.
- Ein Dataset, dessen ID schon vergeben ist, bleibt unverändert.

## Die Markierung
Der Installer vermerkt im Repository unter `/etc/datasets/samples-installed.json`, was er installiert hat: die Version des Beispielsatzes und die ID jedes installierten Beispiels mit der Version, die es gebracht hat. Eine ID bleibt dauerhaft vermerkt. Ein gelöschtes Beispiel wird deshalb weder beim nächsten Start noch von einer späteren Helix-Version wieder angelegt. Eine spätere Version mit neuen Beispielen installiert nur die neuen.

## Ein- und Ausschalten
Der Installer ist standardmäßig **aus**, also auch im Download für Produktionsserver. Er läuft nur, wenn der Server mit `-Dhelix.samples.install=true` (zum Beispiel in `JAVA_OPTS_EXTRA`) oder mit der Umgebungsvariable `HELIX_SAMPLES_INSTALL=true` startet. Nur der Wert `true` schaltet ihn ein. Die Eigenschaft hat Vorrang vor der Umgebungsvariable: `-Dhelix.samples.install=false` lässt ihn aus, egal was die Variable sagt. Ein Demo- oder Testversions-Download wird mit `true` gebaut, der normale Server-Download nicht.

Späteres Abschalten entfernt bereits installierte Beispiele nicht. Wird er für einen Server eingeschaltet, der ihn aus hatte, installiert dieser die Beispiele beim nächsten Start, sofern die Beispielverbindungen vorhanden sind.

## Zeilensicherheit im Healthcare- und im Retail-Beispiel
`healthcare-encounters-by-region` und `retail-sales-by-region` haben dieselben Zeilenregeln, auf die Region der Einrichtung bzw. des Kunden: **Regional Analyst** sieht die Region West; Administrator, Power User, Business Analyst, Report Author und Schedule Power User sehen alle Zeilen. Sobald ein Dataset irgendeine Zeilenregel hat, sieht eine Rolle ohne Regel **keine Zeilen**. Der Beispielbenutzer `viewer` (ohne Rolle) sieht das Dataset deshalb, aber keine Daten. Das ist Absicht: So wird die Regel sichtbar. Die Beispielbenutzer legen Sie unter Administration › Server › Wartung › **Beispielbenutzer…** an.

## Log-Meldungen
Die Meldungen beginnen mit `Sample datasets:` oder `Installed the sample dataset`. Sie kommen von den Loggern `org.pentaho.platform.dataaccess.dataset.service.SampleDatasets` und `…SampleDatasetsStarter`. Die mitgelieferte `log4j2.xml` des Servers zeigt für `org.pentaho` nur Fehler. Um sie zu sehen, fügen Sie diese beiden Logger mit Stufe `INFO` hinzu.

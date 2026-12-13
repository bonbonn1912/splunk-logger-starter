<img src="assets/icon.svg" width="64" height="64" alt="">

# splunk-logger-starter

Spring-Boot-4.x-Library für Java 21. Der zentrale Logger übergibt das fertig formatierte Event an `LogAnonymizer`. Die Anwendung legt fest, welche Werte durch `XXX` ersetzt werden. Standardmäßig gibt der Starter das Event unverändert zurück.

## Lokal einbinden

Der PoC wird ausschließlich mit dem Gradle-Wrapper gebaut. Der Starter nutzt Lombok nur beim Kompilieren. Die konsumierende Anwendung braucht dafür keine eigene Lombok-Abhängigkeit.

```sh
./gradlew clean build
./gradlew publishToMavenLocal
```

In der konsumierenden Anwendung oder Logger-Library die Abhängigkeit ergänzen. Für den lokalen Test muss auch die Anwendung `mavenLocal()` als Repository verwenden.

```groovy
repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation 'de.splunklogger:splunk-logger-starter:0.1.0-SNAPSHOT'
}
```

## In der Anwendung konfigurieren

In `application.yaml` aktivieren. Bei fehlendem Schalter oder `false` ist keine Regel-Bean nötig.

```yaml
splunk:
  anonymization:
    enabled: true
```

Diese Konfiguration im Component Scan der Anwendung ablegen. Bei aktivierter Maskierung schlägt der Start ohne `AnonymizationRules` fehl. Auch leere Regelsätze und ungültige reguläre Ausdrücke führen beim Erstellen der Bean zu einem Fehler.

```java
import de.splunklogger.AnonymizationRules;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class SplunkLogConfig {

    @Bean
    AnonymizationRules anonymizationRules() {
        return AnonymizationRules.builder()
                .keys("dateOfBirth", "firstName", "authorization")
                .keyPattern("(?i).*token")
                .pattern("(?i)\\bDE\\d{2}(?:[ ]?\\d{4}){4}[ ]?\\d{2}\\b")
                .pattern("[\\w.+-]+@[\\w.-]+\\.[a-zA-Z]{2,}")
                .build();
    }
}
```

- `keys(...)` vergleicht den vollständigen Feldnamen ohne Beachtung der Groß- und Kleinschreibung. `firstNameSuffix` bleibt erhalten. Bei abweichenden Schreibweisen wie `firsName` den zusätzlichen Key aufnehmen.
- `keyPattern(...)` prüft den vollständigen Feldnamen. Das Beispiel trifft etwa `accessToken` und `refreshToken`.
- `pattern(...)` ersetzt Treffer unabhängig vom Feldnamen in Logtexten, formatierten Stacktraces, MDC-, JSON- und XML-Werten. Das Beispiel erkennt deutsche IBANs mit und ohne Gruppierungsleerzeichen sowie einfache E-Mail-Adressen. Es prüft keine IBAN-Prüfsumme. Bei einem Treffer in einer JSON-Zahl oder einem URL-dekodierten Parameter wird der vollständige Wert maskiert.

Die Methoden lassen sich einzeln und mehrfach nutzen. Die Regeln sind unveränderlich, die Regex werden einmal beim Erstellen kompiliert.

## Einmal im zentralen Logger aufrufen

`LogAnonymizer` per Konstruktor injizieren. Direkt vor der Ausgabe das formatierte Event mit Queryparametern und Messaging-Daten übergeben. Für Exceptions gibt es bei Logback einen eigenen Adapter.

```java
import de.splunklogger.LogAnonymizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
class SplunkEventLogger {
    private static final Logger LOG = LoggerFactory.getLogger("splunk");
    private final LogAnonymizer anonymizer;

    SplunkEventLogger(LogAnonymizer anonymizer) {
        this.anonymizer = anonymizer;
    }

    void write(String formattedEvent) {
        anonymizer.log(formattedEvent, LOG::info);
    }
}
```

`log(...)` maskiert die Nachricht und setzt für den synchronen Logger-Aufruf eine maskierte Kopie des SLF4J-MDC. Danach stellt der Starter den ursprünglichen MDC auch bei Fehlern wieder her. Ein Appender muss den MDC beim Aufruf übernehmen, bevor er das Event an einen anderen Thread übergibt.

Wer ein Splunk-Event selbst zusammensetzt, kann `anonymizer.anonymize(formattedEvent)` und `anonymizer.anonymizeMdc(MDC.getCopyOfContextMap())` getrennt aufrufen. Die Map wird dabei nicht verändert.

### Exceptions mit Logback

Wenn Logback auf dem Klassenpfad liegt, stellt der Starter zusätzlich die Bean `de.splunklogger.LogbackAnonymizer` bereit. Sie verwendet denselben YAML-Schalter und dieselben Regeln. Wähle den Aufruf passend zur Stelle, an der der zentrale Logger das Event verarbeitet.

- **SLF4J-Aufruf** – Mit `logbackAnonymizer.log("Zahlung fehlgeschlagen", exception, LOG::error)` schreibt der Adapter den maskierten Stacktrace einmal in die Nachricht. Er maskiert auch den MDC. Bei deaktivierter Maskierung erhält der Logger die ursprüngliche Exception.
- **Appender oder Encoder** – Mit `ILoggingEvent safe = logbackAnonymizer.anonymizeEvent(event)` bleibt die Exception als `IThrowableProxy` für `%ex` und JSON-Encoder erhalten. Nur `safe` an den Encoder übergeben. Die Nachricht wird fertig formatiert, das Argumentarray entfällt. Der Adapter maskiert den MDC und gibt SLF4J-Schlüsselwerte als maskierte Texte aus.
- **Eigene Splunk-Serialisierung** – Mit `logbackAnonymizer.anonymizeThrowable(event.getThrowableProxy())` lässt sich allein die Exception verarbeiten.

Der Proxy maskiert die Meldungen der Exception, ihrer Ursachen und unterdrückter Exceptions einschließlich eigener `toString()`-Ausgaben. Klassennamen und Stackframes bleiben erhalten. Die ursprüngliche Exception bleibt unverändert.

**Wichtig** – Der Starter hängt sich nicht automatisch in Appender ein. Direkte Logger-Aufrufe, separat weitergereichte Originalevents und Logback-Marker bleiben außerhalb der Maskierung.

Beispiel für ein Event vor und nach dem Aufruf

```json
{"path":"/api?firstName=Ada&id=42","body":{"dateOfBirth":"2000-01-02","accessToken":"abcd"},"trace":"Exception: ada@example.org"}
{"path":"/api?firstName=XXX&id=42","body":{"dateOfBirth":"XXX","accessToken":"XXX"},"trace":"Exception: XXX"}
```

## Grenzen des PoC

- Jackson liest JSON einschließlich verschachtelter Objekte, Arrays und eingebetteter JSON-Strings. Bei einem sensiblen Key wird der gesamte Wert zum String `"XXX"`, auch bei Objekten, Listen, Zahlen und `null`.
- Für XML und SOAP gelten die Regeln für lokale Element- und Attributnamen unabhängig vom Namespace-Präfix. Aus `<c:firstName>Ada</c:firstName>` wird bei deklariertem Präfix `<c:firstName>XXX</c:firstName>`. Bei sensiblen Elementen werden auch Attribute und verschachtelte Inhalte maskiert. Der XML-Parser schreibt das Dokument neu, dabei können sich Formatierung und CDATA-Darstellung ändern. XML-Deklarationen, Kommentare und Verarbeitungsanweisungen entfallen.
- In Text erkennt der Starter unter anderem `key=value`, `Key: Wert`, Queryparameter und Java-Map-Ausgaben. Freitext ist mehrdeutig. Für Namen ohne Feldbezug, eigene Formate und zusätzliche Kodierungen sind passende Regeln und Tests mit repräsentativen Events nötig.
- Bei einem Parserfehler in erkanntem JSON oder XML und bei XML mit DTD bleibt das bereits maskierte Präfix erhalten. Ab dem fehlerhaften Payload ersetzt der Starter den Rest des aktuellen Textes durch `XXX`. Aus `traceId=t-42 status=500 body={"firstName":"Ada` wird `traceId=t-42 status=500 body=XXX`. Ist der äußere Payload selbst defekt, kann das gesamte Ergebnis `XXX` sein. Bei einem defekten Body in einem gültigen JSON-String bleiben die übrigen Felder erhalten.
- Normale Prozentzeichen wie in `CPU 95%: ok` bleiben erhalten. Für den Regelvergleich dekodiert der Starter gültige URL-Sequenzen auch neben fehlerhaften Prozentangaben. Die Verarbeitung ineinander serialisierter Events ist auf acht Ebenen begrenzt.
- Die Maskierung ist regelbasiert. Sie garantiert keine vollständige Anonymität. Reguläre Ausdrücke laufen im Logging-Pfad und sollten auch mit langen Eingaben getestet werden.

## Tests

```sh
./gradlew test
./gradlew test -PspringBootVersion=4.1.1
```

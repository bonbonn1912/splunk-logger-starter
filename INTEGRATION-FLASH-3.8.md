# Splunk-Logmaskierung in die zentrale Java-Library integrieren

## Arbeitsauftrag für Flash 3.8

Integriere die Maskierung aus dem Projekt `splunk-logger-starter` in die bestehende zentrale Logging-Library. Verwende Java 21, Spring Boot 4.x und das vorhandene Buildsystem des Zielprojekts. Erhalte die öffentlichen Logger-Methoden, die Log-Level, die bestehenden Splunk-Felder und das bisherige Verhalten bei ausgeschalteter Maskierung.

**Entscheide zuerst, wie die Exception bei Splunk ankommt.** Wenn der Encoder ein separates Exception-Feld aus einem Logback-Event erzeugt, verwende `anonymizeEvent`. Wenn die Library bereits eine vollständige Textzeile erzeugt, reicht die Textmaskierung. Eine Umstellung von strukturierten Exceptions auf Text kann bestehende Splunk-Suchen verändern.

Der PoC enthält die Maskierungslogik. Die konsumierende Anwendung definiert die fachlichen Regeln. Der zentrale Logger benötigt weder DTO-Klassen noch Annotationen an Fachobjekten.

Für den direkten Einstieg findest du in [Abschnitt 5](#5-wann-der-throwableproxy-mit-hinein-muss) die Entscheidung zum Proxy und in [Abschnitt 6](#6-einen-klartextfund-reproduzierbar-ausschließen) einen ausführbaren Test.

## 1. Den echten Ausgabeweg finden

Öffne das Zielprojekt und verfolge je einen normalen Aufruf und einen Fehler vom Einstieg bis zu den Bytes, die an Splunk gehen. Suche auch in der Logback-Konfiguration und in den aufrufenden Anwendungen. Mit `rg` geht das zum Beispiel so.

```sh
rg -n 'ILoggingEvent|IThrowableProxy|ThrowableProxy|ThrowableProxyUtil|LoggingEventVO' .
rg -n 'getFormattedMessage|getArgumentArray|getKeyValuePairs|getMDCPropertyMap|MDC\.' .
rg -n 'getCause\(|getSuppressed\(|printStackTrace|stack_trace|stackTrace|setCause\(' .
rg -n 'Appender|Encoder|Layout|AsyncAppender|%ex|%wEx|%throwable|%X|%kvp|additivity' .
rg -n 'Splunk|HttpEventCollector|HEC|Kafka|Rabbit|Interceptor|OncePerRequestFilter' .
```

Halte für jeden vorhandenen Pfad kurz fest, welche Klasse ihn schreibt, in welcher Form die Daten vorliegen und welche weiteren Felder anschließend ergänzt werden. Prüfe mindestens HTTP-Requests und -Responses, Queryparameter, Messaging, reguläre Logmeldungen und Fehler.

| Was liegt am Einbaupunkt vor? | Geeigneter Aufruf | Was muss danach passieren? |
|---|---|---|
| Fertige Nachricht mit aktuellem SLF4J-MDC | `anonymizer.log(text, LOG::info)` | Nur diese Nachricht schreiben |
| Bereits formatierter Stacktrace im Text | `anonymizer.anonymize(text)` oder `log(text, …)` | Kein zweites Throwable mitgeben |
| Einzelner Header oder Feldwert mit bekanntem Key | `anonymizer.anonymizeValue(key, value)` | Den Rückgabewert in das Logobjekt setzen |
| Bereits erfasster MDC | `anonymizer.anonymizeMdc(snapshot)` | Die zurückgegebene Map serialisieren |
| Nachricht und echtes `Throwable`, reine Textausgabe | `logbackAnonymizer.log(text, error, LOG::error)` | Der Adapter rendert den Trace bei aktiver Maskierung |
| Vollständiges `ILoggingEvent` mit strukturiertem Fehler | `logbackAnonymizer.anonymizeEvent(event)` | Ausschließlich das zurückgegebene Event encodieren |
| Eigener Serializer liest nur den Exception-Baum | `logbackAnonymizer.anonymizeThrowable(proxy)` | Alle Fehlerfelder aus diesem Proxy lesen |

**Pro Ausgabeweg eine Stelle für die Maskierung wählen.** Wenn ein Pfad bereits das vollständige Event verarbeitet, müssen Nachricht, MDC und Exception vor diesem Schritt üblicherweise nicht noch einmal behandelt werden. Mehrfache Regex-Ersetzungen können das Ergebnis verändern.

## 2. Den PoC einbinden

### Variante A — Als Abhängigkeit testen

Für den ersten Integrationstest empfiehlt sich das unveränderte JAR. Im PoC ausführen.

```sh
./gradlew clean build publishToMavenLocal
```

Im Gradle-Zielprojekt die vorhandenen Repository- und Dependency-Blöcke ergänzen.

```groovy
repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation 'de.splunklogger:splunk-logger-starter:0.1.0-SNAPSHOT'
}
```

Wenn die Anwendung `AnonymizationRules` direkt importiert, muss der Typ auf ihrem Compile-Classpath liegen. Deklariere den Starter dazu auch in der Anwendung oder exportiere ihn in einer Gradle-`java-library` mit `api`, falls er Teil der öffentlichen API sein soll. Für CI das gemeinsame Artefakt-Repository oder ein Projektmodul verwenden. `mavenLocal()` dient dem lokalen Test.

Für ein bestehendes Maven-Projekt genügt nach dem lokalen Veröffentlichen folgende Abhängigkeit.

```xml
<dependency>
    <groupId>de.splunklogger</groupId>
    <artifactId>splunk-logger-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

### Variante B — Den Quellcode in die zentrale Library übernehmen

Wenn nur ein Starter veröffentlicht werden soll, übernimm die folgenden Teile aus `src/main/java/de/splunklogger/` in ein eigenes Paket des Zielprojekts.

| Dateien | Aufgabe |
|---|---|
| `AnonymizationRules`, `LogAnonymizer`, `DefaultLogAnonymizer` | Regeln, öffentliche API, MDC und Verhalten bei deaktivierter Maskierung |
| `EventMasker`, `JsonAnonymizer`, `XmlAnonymizer` | Freitext, Parameter, JSON, XML und SOAP |
| `LogbackAnonymizer`, `AnonymizedThrowableProxy` | Optionaler Logback-Pfad für strukturierte Events und Fehler |
| `SplunkLoggerAutoConfiguration` | Bean-Auswahl, Startprüfung und optionale Logback-Bean |

1. Übernimm die zugehörigen Tests aus `src/test/java/de/splunklogger/` und `src/test/resources/anonymization-enabled.yaml`. Mehrere Klassen und Konstruktoren sind paketprivat. Halte die Paketstruktur konsistent.
2. Gleiche die Abhängigkeiten mit `build.gradle` des PoC ab. Benötigt werden Boot-Autokonfiguration, Jackson 3 Core (`tools.jackson.core:jackson-core`), SLF4J und Lombok als Annotation Processor. Für den Adapter muss `logback-classic` beim Kompilieren und in den Logback-Tests verfügbar sein. Behalte das Versionsmanagement der Ziel-Library bei.
3. Ergänze den vollqualifizierten Klassennamen in `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`. Führe die Property-Metadaten in `META-INF/spring-configuration-metadata.json` mit den vorhandenen Einträgen zusammen. Bestehende Registrierungen erhalten.
4. Übernimmst du die Beans in eine vorhandene Autokonfiguration, registriere sie dort genau einmal. Entferne bei einer reinen Kernintegration auch die Bean-Methode für den weggelassenen Logback-Adapter. Prüfe einen Anwendungsstart ohne Logback.
5. Verwende im selben Modul nur eine der beiden Varianten. Ein eingebetteter Starter plus dasselbe JAR kann doppelte Beans oder Klassen erzeugen.

### Falls das Ziel der bereits geprüfte Gemini-Entwurf ist

Im Ordner `service-core-logging-starter` liegt ein Maven-Entwurf mit eigener Maskierung. Der geprüfte Stand enthält einen Registrar und Beispieltests. Eine produktive Splunk-Versandstrecke ist dort nicht ersichtlich. Identifiziere den tatsächlichen Versand im verwendenden Service, bevor du die Integration als vollständig wertest.

- Dort heißen die Typen `de.service.core.logging.anonymization.LogAnonymizer` und `LogAnonymizationConfig`. Der PoC verwendet `de.splunklogger.LogAnonymizer` und `AnonymizationRules`. Gleichnamige Interfaces sind nicht austauschbar.
- Der Entwurf liest `service.logging.anonymization.enabled` und kann Appender automatisch umschließen. Für einen isolierten Versuch mit dem PoC setze `service.logging.anonymization.enabled=false` und aktiviere nur `splunk.anonymization.enabled`. Allein `auto-attach=false` schaltet die direkte Nutzung des alten Anonymizers nicht ab.
- Prüfe bei einer dauerhaften Migration bestehende Aufrufer, Masken pro Regel, Capturing-Groups, `anonymizeStructured` und das bisherige Standardformat `XXXX`. Der PoC verwendet `XXX` und ersetzt den gesamten Regex-Treffer. Eine bestehende Regel wie `Bearer\s+([A-Za-z0-9._-]+)` würde auch das Wort `Bearer` entfernen. Für die bisherigen Aufrufer diese Unterschiede explizit testen und bei Bedarf über einen Adapter abbilden.
- Es gibt dort bereits eine Klasse `AnonymizedThrowableProxy`. Entscheide, welcher Proxy den Fehlerbaum verarbeitet. Vermeide zwei ineinander verschachtelte Wrapper und prüfe besonders den alten Pfad über `getArgumentArray()`.

## 3. Die Anwendung konfiguriert die Regeln

Ohne Schalter oder mit `false` bleibt der PoC inaktiv. Aktiviere ihn für den ersten Test in einem eigenen Profil der konsumierenden Anwendung.

```yaml
splunk:
  anonymization:
    enabled: true
```

Lege die Konfiguration im Component Scan der Anwendung ab oder importiere sie explizit.

```java
import de.splunklogger.AnonymizationRules;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class SplunkLogConfig {
    @Bean
    AnonymizationRules anonymizationRules() {
        return AnonymizationRules.builder()
                .keys("firstName", "dateOfBirth", "authorization", "password")
                .keyPattern("(?i).*token")
                .pattern("(?i)\\bDE\\d{2}(?:[ ]?\\d{4}){4}[ ]?\\d{2}\\b")
                .build();
    }
}
```

- `keys` vergleicht den vollständigen Namen ohne Beachtung der Groß- und Kleinschreibung. `firsName` wäre eine zusätzliche Schreibweise und müsste separat eingetragen werden.
- `keyPattern` prüft den vollständigen Key. Das Beispiel trifft etwa `accessToken`.
- `pattern` sucht auch ohne Key in Texten. Das Beispiel erkennt die Schreibweise deutscher IBANs mit und ohne Gruppierungsleerzeichen. Es validiert keine Prüfsumme. Ein einzelner Vorname in `Hallo Ada` hat keinen erkennbaren Key und bleibt ohne passende Regel sichtbar.

Bei `enabled=true` muss die Anwendung eine eindeutig auflösbare Regel-Bean bereitstellen. Teste den Start auch ohne diese Bean. Der Builder lehnt einen leeren Regelsatz und syntaktisch ungültige Regex ab.

## 4. Im zentralen Logger anschließen

### Fertige Lognachrichten und MDC

Injiziere `LogAnonymizer` über den Konstruktor der vorhandenen Spring-Bean. Ersetze den letzten Schreibaufruf in der bestehenden Methode. Die Variablen in den folgenden Ausschnitten stehen für den vorhandenen Logger, Encoder und die injizierten Beans.

```java
anonymizer.log(formattedEvent, LOG::info);
```

`log` maskiert die Nachricht und setzt während des synchronen Aufrufs eine maskierte MDC-Kopie. Ein `finally` stellt den alten MDC wieder her. Prüfe, wann ein asynchroner Appender den MDC liest. Wenn der Logger selbst einen Auftrag an einen anderen Thread übergibt, erfasse die Daten vor der Übergabe.

```java
String safeMessage = anonymizer.anonymize(formattedEvent);
Map<String, String> safeMdc = anonymizer.anonymizeMdc(MDC.getCopyOfContextMap());
```

Gib dem eigenen Versandauftrag nur diese Werte mit. `safeMdc` kann `null` sein. Wenn ein Encoder später zusätzlich den aktuellen MDC abfragt, muss auch dieser Pfad geprüft werden.

Bei einem bekannten Einzelwert ist `anonymizer.anonymizeValue("firstName", value)` zuverlässig. Bei `anonymizer.anonymize("Ada")` fehlt der Bezug zum Feld. Verwende für HTTP-Header und Messaging-Metadaten nach Möglichkeit den vorhandenen Key. Maskiere ausschließlich die Daten für das Log. Request, Response und ursprüngliche Nachricht bleiben unverändert.

### Strukturierte Ereignisse mit Logback

Wenn der bestehende Splunk-Encoder ein `ILoggingEvent` erhält, ist dies der bevorzugte Einbaupunkt. Injiziere `de.splunklogger.LogbackAnonymizer` in den von Spring verwalteten Teil der Library. Erzeuge das geschützte Event vor dem ersten Zugriff des Encoders auf einzelne Felder.

```java
ILoggingEvent safeEvent = logbackAnonymizer.anonymizeEvent(originalEvent);
byte[] payload = encoder.encode(safeEvent);
```

Bei aktiver Maskierung liefert der Wrapper für `getMessage()` und `getFormattedMessage()` dieselbe formatierte Nachricht. `getArgumentArray()` ist `null`. MDC und SLF4J-Key-Value-Paare werden maskiert. Werte der Paare werden bei der Verarbeitung in Text umgewandelt. Prüfe daher typisierte Felder und die Auswirkungen auf Splunk-Abfragen. Die Exception bleibt über `getThrowableProxy()` verfügbar.

Ein über `logback-spring.xml` erzeugter Appender hat nicht automatisch Zugriff auf die Spring-Bean. Prüfe, wer ihn erzeugt und wann die Bean verfügbar ist. Nutze eine vorhandene Übergabestelle der zentralen Library. Der PoC installiert keinen globalen Appender. Berücksichtige Startmeldungen vor der Bean-Erzeugung sowie weitere Appender am Root-Logger.

## 5. Wann der ThrowableProxy mit hinein muss

Prüfe für **jeden Fehlerpfad** diese drei Fragen.

1. **Was erhält der Logger?** Einen `String`, ein `Throwable` oder bereits einen `IThrowableProxy`? Suche auch nach `LOG.error("…", ex)`, `atError().setCause(ex)` und nach Exception-Argumenten am Ende einer Parameterliste.
2. **Wer rendert den Stacktrace?** Die zentrale Library, ein Logback-Layout mit `%ex`, ein JSON-Encoder, ein Splunk-Provider oder mehrere davon? Vergleiche die tatsächliche Ausgabe mit der Konfiguration.
3. **Was erwarten die Abnehmer?** Prüfe, ob Dashboards oder Alerts separate Felder wie `stack_trace`, `exception.class` und `exception.message` lesen oder nur den Nachrichtentext auswerten. Halte den Zustand vor der Änderung mit synthetischen Testdaten fest.

### Fall A — Die Exception wird separat ausgegeben

Hier muss der maskierte Proxy an den Renderer gelangen. `anonymizeEvent` aus Abschnitt 4 erledigt das für das vollständige Event. Ein eigener Serializer, der nur den Fehlerbaum übernimmt, kann den Proxy direkt verarbeiten.

```java
IThrowableProxy safeProxy =
        logbackAnonymizer.anonymizeThrowable(event.getThrowableProxy());

if (safeProxy != null) {
    fields.put("exception.class", safeProxy.getClassName());
    fields.put("exception.message", safeProxy.getMessage());
    fields.put("stack_trace", ThrowableProxyUtil.asString(safeProxy));
}
```

`IThrowableProxy` und `ThrowableProxyUtil` liegen in `ch.qos.logback.classic.spi`. Die Feldnamen sind Beispiele. Übernimm die vorhandenen Namen und die bisherige Behandlung von `null`. Falls der Serializer ein echtes `Throwable` erhält, kann er bei vorhandenem Fehler zunächst `new ThrowableProxy(error)` erstellen. Verwende anschließend nur den maskierten Proxy. Die reine Proxy-Methode maskiert weder Nachricht noch MDC.

### Fall B — Der zentrale Logger schreibt ausschließlich Text über SLF4J

```java
logbackAnonymizer.log("Zahlung fehlgeschlagen", error, LOG::error);
```

Bei aktiver Maskierung erzeugt der Adapter einen Logback-Proxy, maskiert den Fehlerbaum und rendert ihn einmal in die Nachricht. Der zweite Parameter des Schreibaufrufs ist dann `null`. Ein nachgelagerter Encoder erhält bei dieser Variante **kein separates Throwable**. Bei deaktivierter Maskierung reicht der Adapter die ursprüngliche Exception weiter. Prüfe diesen Unterschied ausdrücklich vor der Wahl dieses Wegs.

Dieser Aufruf würde die Exception weiterhin im Original weitergeben und ist für die aktive Maskierung ungeeignet.

```java
LOG.error(anonymizer.anonymize(message), error);
```

### Fall C — Es gibt schon einen fertigen Stacktrace als String

Enthält die Nachricht bereits den kompletten Trace und wird kein separates Fehlerobjekt ausgegeben, verwende den Textpfad. Prüfe insbesondere Fallback-Logger, die bei einem Fehler im Encoder nochmals `error` oder den ursprünglichen Payload ausgeben könnten.

### Prüfliste für die Proxy-Integration

- [ ] `getMessage()` und `getOverridingMessage()` sind maskiert. Teste eine Exception mit eigenem `toString()`, das einen anderen sensiblen Wert enthält.
- [ ] Ursachen über mindestens zwei Ebenen und mehrere unterdrückte Exceptions sind erfasst. Mindestens eine unterdrückte Exception hat selbst eine Ursache.
- [ ] Probiere einen fehlenden Proxy, eine Exception mit `null`-Meldung und eine zyklische Ursachenkette aus. Jede Verarbeitung muss ohne zusätzlichen Fehler enden.
- [ ] Klassennamen, Stackframes, gemeinsame Frames und die Markierung zyklischer Referenzen bleiben nutzbar. Die originale Exception ist unverändert.
- [ ] Der produktive Encoder akzeptiert `IThrowableProxy`. Suche nach Casts auf `ThrowableProxy`, `getThrowable()` und eigenem Zugriff auf die ursprüngliche Exception. Der maskierte Proxy ist eine andere Implementierung des Interfaces.
- [ ] Im fertigen Ergebnis erscheint der Stacktrace genau einmal pro vorgesehenem Ausgabefeld. Kontrolliere eine zusätzliche Ausgabe durch `%ex`, einen zweiten JSON-Provider oder einen weiteren Appender.
- [ ] Prüfe separat `message`, `arguments`, MDC, Key-Value-Paare, Marker, Header und Metadaten. Logback-Marker werden im PoC durchgereicht. Ein eigener Provider darf dort keine Rohdaten ergänzen.
- [ ] Bei asynchronem Versand prüfe das Event nach dem Threadwechsel. Behalte vorhandene Aufrufe von `prepareForDeferredProcessing()` vor der Übergabe bei. Der Wrapper hält das Originalevent intern für delegierte Methoden. Falls nur bereinigte Daten in die Queue dürfen, lege die fertig encodierten Bytes oder eine eigenständige bereinigte Datenstruktur hinein.
- [ ] Bei `enabled=false` bleiben das ursprüngliche Event und der ursprüngliche Proxy erhalten. Ohne Logback startet der Kern weiterhin. Eine Logback-spezifische Integration muss unter derselben Klassenpfadbedingung aktiv sein wie ihr Adapter.

## 6. Einen Klartextfund reproduzierbar ausschließen

Ein wichtiger Testfall ist `LOG.info("firstName={}", "TEST_ARG_71")`. Die formatierte Nachricht kann `firstName=XXX` enthalten, obwohl ein JSON-Encoder zusätzlich `arguments: ["TEST_ARG_71"]` schreibt. Prüfe deshalb die fertigen Bytes. Verteile unterschiedliche Testwerte auf alle Quellen, damit ein Fund eindeutig zugeordnet werden kann.

Der folgende JUnit-Test verwendet `SplunkLogConfig` aus Abschnitt 3 im gleichen Paket. Er benötigt den Boot-Teststarter, AssertJ und Logback im Test-Classpath. Er prüft den Adapter mit dem Logback-JSON-Encoder. Ergänze danach einen Test mit dem tatsächlich eingesetzten Splunk-Encoder und dessen Konfiguration.

```java
import java.nio.charset.StandardCharsets;
import java.util.Map;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.encoder.JsonEncoder;
import ch.qos.logback.classic.spi.LoggingEvent;
import de.splunklogger.LogbackAnonymizer;
import de.splunklogger.SplunkLoggerAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.assertj.core.api.Assertions.assertThat;

@SpringJUnitConfig({SplunkLogConfig.class, SplunkLoggerAutoConfiguration.class})
@TestPropertySource(properties = "splunk.anonymization.enabled=true")
class SplunkMaskingTest {
    @Autowired LogbackAnonymizer adapter;

    @Test
    void checksTheEncodedEvent() {
        var logger = (Logger) LoggerFactory.getLogger("splunk-test");
        var cause = new IllegalStateException("Bank DE89370400440532013000");
        var error = new IllegalArgumentException("firstName=TEST_ERROR_72", cause);
        error.addSuppressed(new RuntimeException("dateOfBirth=1990-05-12"));

        var raw = new LoggingEvent(getClass().getName(), logger, Level.ERROR,
                "firstName={} id=42", error, new Object[]{"TEST_ARG_71"});
        raw.setMDCPropertyMap(Map.of("firstName", "TEST_MDC_73", "traceId", "TRACE_42"));
        raw.addKeyValuePair(new KeyValuePair("accessToken", "TEST_KV_74"));

        var safe = adapter.anonymizeEvent(raw);
        safe.prepareForDeferredProcessing();
        var encoder = new JsonEncoder();
        encoder.setContext(logger.getLoggerContext());
        encoder.start();
        try {
            String json = new String(encoder.encode(safe), StandardCharsets.UTF_8);
            assertThat(json)
                    .contains("firstName=XXX id=42", "TRACE_42", "Bank XXX",
                            "dateOfBirth=XXX", "IllegalArgumentException")
                    .doesNotContain("TEST_ERROR_72", "TEST_ARG_71", "TEST_MDC_73",
                            "TEST_KV_74", "DE89370400440532013000", "1990-05-12");
            assertThat(safe.getArgumentArray()).isNull();
            assertThat(safe.getThrowableProxy().getMessage()).isEqualTo("firstName=XXX");
            assertThat(error.getMessage()).isEqualTo("firstName=TEST_ERROR_72");
        } finally {
            encoder.stop();
        }
    }
}
```

Der Test registriert die Autokonfiguration explizit. Ergänze einen Starttest mit der regulären Starter-Erkennung über `AutoConfiguration.imports`. Als Vorlagen dienen im PoC `SplunkLoggerAutoConfigurationTest` und `LogbackAnonymizerTest`.

**Kontrollversuch im Zielprojekt** – Schicke dieselbe synthetische Eingabe einmal mit deaktivierter und einmal mit aktiver Maskierung an einen lokalen Testempfänger. Prüfe zuerst, in welchen Feldern die Testwerte ohne Maskierung erscheinen. Vergleiche anschließend genau diese Felder. Fehlt ein Feld in beiden Ausgaben, belegt der Test für dieses Feld keine Maskierung. Gleiche die Anzahl der Events ab, damit auch eine zweite, unmaskierte Kopie auffällt.

## 7. Abnahme im Zielprojekt

| Test | Erwartung |
|---|---|
| Schalter fehlt oder ist `false` | Anwendung startet ohne Regel-Bean. Kontrollwerte, Log-Level und bisherige Feldstruktur bleiben erhalten. |
| Schalter ist `true`, Bean fehlt | Der Start schlägt nachvollziehbar wegen `AnonymizationRules` fehl. |
| HTTP und Messaging | Wiederholte Queryparameter, URL-kodierte Keys, Header, verschachteltes JSON, eingebettete JSON-Strings und Nachrichten aus beiden Richtungen prüfen. Fachobjekte bleiben unverändert. |
| XML und SOAP | Präfixe, Attribute, CDATA und verschachtelte Elemente prüfen. Attribut- und Elementregeln nutzen lokale Namen. XML kann nach dem Schreiben anders formatiert sein. |
| Fehlerhafte Eingabe | Bei abgeschnittenem JSON oder XML und XML mit DTD bleiben maskierte Metadaten vor dem Payload erhalten. Ab dem defekten Payload steht nur `XXX` bis zum Ende des aktuellen Textes. Bei defekten eingebetteten Strings die übrigen JSON-Felder prüfen. |
| Gewöhnlicher Logtext | `List<String>`, `if x <max and y > 0` und `CPU 95%: ok` müssen lesbar bleiben. Prüfe, dass ein nachfolgendes `firstName=Ada` trotzdem maskiert wird. |
| MDC und Parallelität | Zwei Aufträge mit verschiedenen Trace-IDs behalten ihre jeweilige ID. Der ursprüngliche MDC wird auch nach einem Fehler beim Schreiben wiederhergestellt. |
| Große Eingaben | Lange Feldwerte, etwa ein Token mit 8.192 Zeichen, und große reale Nachrichtenformen prüfen. Kein Stackoverflow, keine unkontrollierten Laufzeiten durch eigene Regex. |
| Tatsächlicher Transport | Den letzten serialisierten Payload vor dem Versand lokal abfangen. JSON parsen, Feldtypen und Testwerte prüfen. Auch Retry-, Fehler- und parallele Ausgabewege berücksichtigen. |

Führe die Tests zuerst im PoC und danach mit dem Buildsystem des Zielprojekts aus. Für den geprüften Maven-Entwurf ist die zusätzliche Boot-Version 4.1.3 relevant.

```sh
# PoC
./gradlew clean build
./gradlew test -PspringBootVersion=4.1.1
./gradlew test -PspringBootVersion=4.1.3

# Im Maven-Zielprojekt
mvn clean verify
```

## 8. Übergabe durch Flash 3.8

Dokumentiere die geänderten Klassen und den gewählten Einbaupunkt je Ausgabeweg. Zeige ein synthetisches Beispiel vor und nach der Maskierung. Benenne ausdrücklich, ob Splunk die Exception weiterhin strukturiert erhält oder ob der Trace im Nachrichtentext steht. Liste die tatsächlich ausgeführten Tests und offene, noch ungeprüfte Ausgabewege auf.

Aktiviere die Maskierung zuerst mit synthetischen Daten in einem Testprofil. Wenn ein erwarteter Klartextwert übrig bleibt oder ein benötigtes Feld verschwindet, korrigiere den betreffenden Ausgabeweg und wiederhole den Test. Ein Zurücksetzen des Schalters auf `false` stellt das vorherige Verhalten einschließlich möglicher Klartextausgabe wieder her.

package de.splunklogger;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.OutputStreamAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MdcAndXmlAnonymizationTest {

    private static final String IBAN = "DE89370400440532013000";
    private static final String IBAN_REGEX = "(?i)\\bDE\\d{2}(?:[ ]?\\d{4}){4}[ ]?\\d{2}\\b";
    private final LogAnonymizer anonymizer = new DefaultLogAnonymizer(AnonymizationRules.builder()
            .keys("firstName", "dateOfBirth")
            .keyPattern("(?i).*token")
            .pattern(IBAN_REGEX)
            .build());

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void masksMdcSnapshotWithoutChangingOriginal() {
        var original = Map.of("FIRSTNAME", "Ada", "accessToken", "abc", "details", "From " + IBAN, "traceId", "42");
        assertThat(anonymizer.anonymizeMdc(original))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "FIRSTNAME", "XXX", "accessToken", "XXX", "details", "From XXX", "traceId", "42"));
        assertThat(original).containsEntry("FIRSTNAME", "Ada");
        assertThat(anonymizer.anonymizeMdc(null)).isNull();
    }

    @Test
    void masksMdcAndMessageInActualLogbackOutputAndRestoresContext() {
        var context = new LoggerContext();
        context.setMDCAdapter(MDC.getMDCAdapter());
        context.start();
        try {
            var encoder = new PatternLayoutEncoder();
            encoder.setContext(context);
            encoder.setPattern("%X{firstName} %X{traceId} %X{payment} %msg");
            encoder.setCharset(StandardCharsets.UTF_8);
            encoder.start();
            var bytes = new ByteArrayOutputStream();
            var appender = new OutputStreamAppender<ILoggingEvent>();
            appender.setContext(context);
            appender.setEncoder(encoder);
            appender.setOutputStream(bytes);
            appender.start();
            var log = context.getLogger("splunk");
            log.addAppender(appender);

            var original = Map.of("firstName", "Ada", "traceId", "42", "payment", IBAN);
            MDC.setContextMap(original);
            anonymizer.log("Failed transfer to " + IBAN, log::info);

            assertThat(bytes.toString(StandardCharsets.UTF_8)).isEqualTo("XXX 42 XXX Failed transfer to XXX");
            assertThat(MDC.getCopyOfContextMap()).isEqualTo(original);
        } finally {
            context.stop();
        }
    }

    @Test
    void restoresMdcEvenWhenTheSinkFails() {
        MDC.put("firstName", "Ada");
        assertThatThrownBy(() -> anonymizer.log("test", message -> {
            assertThat(MDC.get("firstName")).isEqualTo("XXX");
            throw new IllegalStateException("sink");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(MDC.get("firstName")).isEqualTo("Ada");
    }

    @Test
    void masksSoapHeadersBodyAttributesAndNestedElementsByLocalName() {
        String soap = """
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" xmlns:c="urn:customer">
                  <s:Header><c:authToken>secret</c:authToken></s:Header>
                  <s:Body><c:user c:firstName="Ada" id="42"><c:dateOfBirth><year>1990</year></c:dateOfBirth></c:user></s:Body>
                </s:Envelope>""";
        assertThat(anonymizer.anonymize("response=" + soap + " status=200")).isEqualTo("""
                response=<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" xmlns:c="urn:customer">
                  <s:Header><c:authToken>XXX</c:authToken></s:Header>
                  <s:Body><c:user c:firstName="XXX" id="42"><c:dateOfBirth>XXX</c:dateOfBirth></c:user></s:Body>
                </s:Envelope> status=200""");
    }

    @Test
    void appliesRegexToXmlAttributesAndTextIncludingCdataAndCharacterReferences() {
        String event = "<?xml version=\"1.0\"?><note xmlns=\"urn:x\" ref=\"" + IBAN + "\">"
                + "A &amp; B: <![CDATA[DE89 3704 0044 0532 0130 00]]> or DE&#56;9370400440532013000</note>";
        assertThat(anonymizer.anonymize(event))
                .isEqualTo("<note xmlns=\"urn:x\" ref=\"XXX\">A &amp; B: XXX or XXX</note>");
    }

    @Test
    void handlesXmlInJsonAndLargeXmlWithTrailingText() {
        assertThat(anonymizer.anonymize("{\"body\":\"<firstName>Ada</firstName>\"}"))
                .isEqualTo("{\"body\":\"<firstName>XXX</firstName>\"}");
        assertThat(anonymizer.anonymize("a=<firstName>" + "x".repeat(50_000) + "</firstName> b=<a>ok</a>"))
                .isEqualTo("a=<firstName>XXX</firstName> b=<a>ok</a>");
    }

    @Test
    void discardsTruncatedXmlAndDtds() {
        assertThat(anonymizer.anonymize("<user><firstName>Ada")).isEqualTo("XXX");
        assertThat(anonymizer.anonymize("<!DOCTYPE a [<!ENTITY x 'test'>]><a>&x;</a>")).isEqualTo("XXX");
    }

    @Test
    void matchesIbanInUnstructuredLogsAndStackTracesWithOnlyARegexRule() {
        var onlyRegex = new DefaultLogAnonymizer(AnonymizationRules.builder().pattern(IBAN_REGEX).build());
        String event = "Payment " + IBAN + " failed\nCaused by: Exception: DE89 3704 0044 0532 0130 00"
                + "\n at example.Payment.<init>(Payment.java:12)";
        assertThat(onlyRegex.anonymize(event)).isEqualTo(
                "Payment XXX failed\nCaused by: Exception: XXX\n at example.Payment.<init>(Payment.java:12)");
    }
}

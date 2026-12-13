package de.splunklogger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LogAnonymizerTest {

    private final LogAnonymizer anonymizer = new DefaultLogAnonymizer(AnonymizationRules.builder()
            .keys("firstName", "dateOfBirth", "authorization")
            .keyPattern("(?i).*token")
            .pattern("[\\w.+-]+@[\\w.-]+\\.[a-zA-Z]{2,}")
            .pattern("\\b123456\\b")
            .build());

    @Test
    void masksNestedValuesIncludingWholeObjectsAndArrays() {
        String event = """
                {"id": 40, "people": [
                  {"FirstName":"Anna \\"A\\"", "dateOfBirth":19970701, "age":27},
                  {"firstName":["A","B"], "accessToken":{"secret":true}, "ok":true},
                  {"firstName":null, "dateOfBirth":false, "city":"Bonn"}
                ]}
                """;
        assertThat(anonymizer.anonymize(event)).isEqualTo("""
                {"id": 40, "people": [
                  {"FirstName":"XXX", "dateOfBirth":"XXX", "age":27},
                  {"firstName":"XXX", "accessToken":"XXX", "ok":true},
                  {"firstName":"XXX", "dateOfBirth":"XXX", "city":"Bonn"}
                ]}
                """);
    }

    @Test
    void handlesEmbeddedJsonAndPreservesFormattingAndDuplicateKeys() {
        String event = "response: [{\"firstName\":\"Amy\",\"firstName\":\"Ben\"}] took=7ms "
                + "message={\"data\":\"hi amy@example.org\", \"qty\":1.2300, \"id\":123456} done";
        assertThat(anonymizer.anonymize(event)).isEqualTo(
                "response: [{\"firstName\":\"XXX\",\"firstName\":\"XXX\"}] took=7ms "
                + "message={\"data\":\"hi XXX\", \"qty\":1.2300, \"id\":\"XXX\"} done");
    }

    @Test
    void masksEscapedJsonKeysAndValuesAsWellAsStringsInsideTheEnvelope() {
        String event = """
                {"first\\u004eame":"Ben","payload":"{\\"firstName\\":\\"Amy\\"}","path":"/?firstName=A&x=3","mail":"ben\\u0040example.org"}
                """;
        assertThat(anonymizer.anonymize(event)).isEqualTo("""
                {"first\\u004eame":"XXX","payload":"{\\"firstName\\":\\"XXX\\"}","path":"/?firstName=XXX&x=3","mail":"XXX"}
                """);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            GET /?firstName=A+B&x=1&firstName=C%2BD HTTP/1.1 | GET /?firstName=XXX&x=1&firstName=XXX HTTP/1.1
            /?first%4Eame=Ben&ref=next | /?first%4Eame=XXX&ref=next
            /?contact=amy%40example.org&ref=next | /?contact=XXX&ref=next
            contact=amy%40example.org&ref=next | contact=XXX&ref=next
            /?firstName[]=Ana&firstName[]=Bea | /?firstName[]=XXX&firstName[]=XXX
            /?firstName=Ana Maria&ref=next | /?firstName=XXX&ref=next
            Authorization: Basic YWJjZA== | Authorization: XXX
            {firstName=[Ada, Bea], dateOfBirth=2000-01-02, id=1} | {firstName=XXX, dateOfBirth=XXX, id=1}
            [INFO] firstName="Ana Maria" status=200 | [INFO] firstName="XXX" status=200
            firstName=Ana Maria status=200 | firstName=XXX status=200
            Authorization: Bearer abc.xyz | Authorization: XXX
            user(refreshToken='abcd', firstName='Ada') | user(refreshToken='XXX', firstName='XXX')
            firstNameSuffix=value&xfirstName=Ben | firstNameSuffix=value&xfirstName=Ben
            """)
    void masksTextFields(String input, String expected) {
        assertThat(anonymizer.anonymize(input)).isEqualTo(expected);
    }

    @Test
    void regexCanSpanMultipleFieldsBetweenMaskedValues() {
        var logger = new DefaultLogAnonymizer(AnonymizationRules.builder()
                .keys("firstName")
                .pattern("bank=\\d+ account=\\d+")
                .build());
        assertThat(logger.anonymize("firstName=Ada bank=123 account=456 firstName=Bob"))
                .isEqualTo("firstName=XXX XXX firstName=XXX");
    }

    @Test
    void skipsQuotedDelimitersAndEscapedQuotesInsideNestedValues() {
        String event = "firstName={names=[\"Ada\\\" ]\", 'Bob }'], id=5}, status=ok";
        assertThat(anonymizer.anonymize(event)).isEqualTo("firstName=XXX, status=ok");
        assertThat(anonymizer.anonymize("firstName=[Ada, 'Bob")).isEqualTo("firstName=XXX");
    }

    @Test
    void resumesScanningAfterEachPayloadAndMasksTheRemainingText() {
        String event = "body={\"firstName\":\"Ada\"} xml=<dateOfBirth>1990</dateOfBirth> /?firstName=Bob&x=1\nme@example.org";
        assertThat(anonymizer.anonymize(event))
                .isEqualTo("body={\"firstName\":\"XXX\"} xml=<dateOfBirth>XXX</dateOfBirth> /?firstName=XXX&x=1\nXXX");
    }

    @Test
    void regexOnlyMasksMatchesEvenWithoutAnyKeyRules() {
        var regexOnly = new DefaultLogAnonymizer(AnonymizationRules.builder()
                .pattern("ID-\\d+")
                .build());
        assertThat(regexOnly.anonymize("Received ID-12, ID-21")).isEqualTo("Received XXX, XXX");
        assertThat(regexOnly.anonymize("{\"ID-12\":\"user ID-42\"}")).isEqualTo("{\"ID-12\":\"user XXX\"}");
    }

    @Test
    void retainsStackFramesAndMasksCauses() {
        assertThat(anonymizer.anonymize("""
                java.lang.IllegalArgumentException: bad value a@example.org
                    at sample.Logger.test(Logger.java:32)
                Caused by: java.lang.Exception: firstName=Bob
                    at sample.Service.run(Service.java:12)
                """)).isEqualTo("""
                java.lang.IllegalArgumentException: bad value XXX
                    at sample.Logger.test(Logger.java:32)
                Caused by: java.lang.Exception: firstName=XXX
                    at sample.Service.run(Service.java:12)
                """);
    }

    @Test
    void neverReturnsRawDataForRecognizedButTruncatedJson() {
        assertThat(anonymizer.anonymize("body={\"firstName\":\"secret")).isEqualTo("body=XXX");
        assertThat(anonymizer.anonymize("{\"firstName\":")).isEqualTo("XXX");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Cannot deserialize List<String>", "Optional<User>", "ResponseEntity<OrderDto>",
            "Map<String, Object>", "Map<String, List<User>>", "if x <max and y > 0", "if x < max and y > 0",
            "CPU 95%: ok", "discount 10%=applied", "/?note=100%done", "/?note=%", "progress=50% ready"
    })
    void preservesOrdinaryLogTextAndStillMasksOtherFields(String text) {
        assertThat(anonymizer.anonymize(text)).isEqualTo(text);
        assertThat(anonymizer.anonymize(text + " firstName=Ada")).isEqualTo(text + " firstName=XXX");
    }

    @Test
    void handlesMixedValidAndInvalidEscapesWithoutDroppingOtherParameters() {
        String request = "/?note=100%done&first%4Eame=Ada&contact=amy%40example.org%ZZ&more=50%";
        assertThat(anonymizer.anonymize(request))
                .isEqualTo("/?note=100%done&first%4Eame=XXX&contact=XXX&more=50%");
    }

    @Test
    void recognizesXmlAlongsideGenericTypesAndPreservesJsonEnvelope() {
        String event = """
                {"traceId":"t-42","message":"Cannot deserialize List<String>","load":"CPU 95%: ok","body":"<firstName>Ada</firstName>"}
                """;
        assertThat(anonymizer.anonymize(event)).isEqualTo("""
                {"traceId":"t-42","message":"Cannot deserialize List<String>","load":"CPU 95%: ok","body":"<firstName>XXX</firstName>"}
                """);
        assertThat(anonymizer.anonymize("List<User> payload=<User><firstName>Ada</firstName></User>"))
                .isEqualTo("List<User> payload=<User><firstName>XXX</firstName></User>");
    }

    @Test
    void stillProtectsXmlImmediatelyAfterPlainText() {
        assertThat(anonymizer.anonymize("response<firstName>Ada <middle>Bea</middle></firstName> id=42"))
                .isEqualTo("response<firstName>XXX</firstName> id=42");
        assertThat(anonymizer.anonymize("response<firstName>Ada")).isEqualTo("responseXXX");
        assertThat(anonymizer.anonymize("response<note>amy@example.org</note>"))
                .isEqualTo("response<note>XXX</note>");
    }

    @Test
    void keepsEarlierPayloadsWhenOnlyTheLastBodyIsTruncated() {
        String event = "request={\"firstName\":\"Ada\"} status=500 response=<user><firstName>Bob";
        assertThat(anonymizer.anonymize(event)).isEqualTo("request={\"firstName\":\"XXX\"} status=500 response=XXX");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"internal\":\"do not keep\",\"firstName\":\"Ada\",\"other\":\"cut",
            "[{\"firstName\":\"Ada\"},", "<user><firstName>Ada", "<firstName>Ada",
            "<!DOCTYPE user [<!ENTITY x 'test'>]><user>&x;</user>"
    })
    void discardsPartialParserOutputButRetainsMaskedPrefix(String body) {
        String prefix = "traceId=t-42 status=500 url=/users?firstName=Ada&x=3 email=a@b.de body=";
        assertThat(anonymizer.anonymize(prefix + body))
                .isEqualTo("traceId=t-42 status=500 url=/users?firstName=XXX&x=3 email=XXX body=XXX");
    }

    @Test
    void confinesMalformedNestedPayloadsToTheirOwnJsonValues() {
        String event = """
                {"traceId":"t-42","body":"{\\"firstName\\":\\"Ada","xml":"<user><firstName>Bob","status":500,"firstName":"Eve"}
                """;
        assertThat(anonymizer.anonymize(event)).isEqualTo("""
                {"traceId":"t-42","body":"XXX","xml":"XXX","status":500,"firstName":"XXX"}
                """);
    }

    @Test
    void supportsMissingAndUnrelatedValues() {
        assertThat(anonymizer.anonymize(null)).isNull();
        assertThat(anonymizer.anonymize("")).isEmpty();
        assertThat(anonymizer.anonymize("[INFO] GET /api/foo?a=b")).isEqualTo("[INFO] GET /api/foo?a=b");
    }

    @Test
    void builtRulesAreIndependentOfLaterBuilderChanges() {
        var builder = AnonymizationRules.builder().keys("firstName");
        var original = new DefaultLogAnonymizer(builder.build());
        var extended = new DefaultLogAnonymizer(builder.keys("city").keyPattern("id").pattern("Ada").build());

        String event = "firstName=Ada city=Bonn id=42 ref=Ada";
        assertThat(original.anonymize(event)).isEqualTo("firstName=XXX city=Bonn id=42 ref=Ada");
        assertThat(extended.anonymize(event)).isEqualTo("firstName=XXX city=XXX id=XXX ref=XXX");
    }

    @Test
    void rejectsEmptyOrBrokenRulesImmediately() {
        assertThatThrownBy(() -> AnonymizationRules.builder().build()).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AnonymizationRules.builder().keys(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AnonymizationRules.builder().pattern("[")).isInstanceOf(IllegalArgumentException.class);
    }
}

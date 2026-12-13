package de.splunklogger;

import java.util.function.UnaryOperator;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.io.JsonStringEncoder;
import tools.jackson.core.json.JsonFactory;

import static de.splunklogger.AnonymizationRules.MASK;

final class JsonAnonymizer {

    private static final JsonFactory JSON = new JsonFactory();

    // Auch nach einem Log-Präfix kann JSON beginnen. [INFO] soll dabei als Text erhalten bleiben.
    static final String START =
            "\\{(?=\\s*\")|\\[(?=\\s*(?:[\"\\[]|\\{\\s*[\"}]|-?\\d[.\\deE+\\-]*\\s*[,\\]]|(?:true|false|null)\\b))";

    private JsonAnonymizer() {
    }

    /** Verarbeitet genau ein JSON-Objekt oder Array und liefert die Position direkt dahinter. */
    static int mask(char[] input, int offset, StringBuilder result, AnonymizationRules rules,
                    UnaryOperator<String> maskText) {
        try (JsonParser parser = JSON.createParser(ObjectReadContext.empty(), input, offset, input.length - offset)) {
            int copyFrom = offset;
            do {
                JsonToken token = parser.nextToken();
                boolean maskEntireValue = token == JsonToken.PROPERTY_NAME && rules.matchesKey(parser.currentName());
                if (maskEntireValue) {
                    parser.nextToken(); // Vom Feldnamen zum zugehörigen Wert wechseln.
                }

                // Vor skipChildren() merken, wo der Wert im ursprünglichen Log beginnt.
                int valueStart = offset + (int) parser.currentTokenLocation().getCharOffset();
                String replacement = replacementFor(parser, rules, maskText, maskEntireValue);
                if (replacement == null) {
                    continue;
                }

                // Nur geänderte Werte neu schreiben. So bleiben Einrückung, doppelte Keys und Zahlen exakt erhalten.
                result.append(input, copyFrom, valueStart - copyFrom).append('"');
                JsonStringEncoder.getInstance().quoteAsString(replacement, result);
                result.append('"');
                copyFrom = offset + (int) parser.currentLocation().getCharOffset();
            } while (!parser.streamReadContext().inRoot());

            int end = offset + (int) parser.currentLocation().getCharOffset();
            result.append(input, copyFrom, end - copyFrom);
            return end;
        }
    }

    /** null bedeutet, dass der Originalwert unverändert übernommen wird. */
    private static String replacementFor(JsonParser parser, AnonymizationRules rules,
                                         UnaryOperator<String> maskText, boolean maskEntireValue) {
        if (maskEntireValue) {
            parser.skipChildren();
            parser.finishToken();
            return MASK;
        }
        if (parser.currentToken() == JsonToken.VALUE_STRING) {
            String value = parser.getString();
            String masked = maskText.apply(value);
            return value.equals(masked) ? null : masked;
        }
        if (parser.currentToken().isNumeric() && rules.matchesValue(parser.getString())) {
            return MASK;
        }
        return null;
    }
}

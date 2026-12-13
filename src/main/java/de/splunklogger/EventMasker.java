package de.splunklogger;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;

import static de.splunklogger.AnonymizationRules.MASK;

/** Verarbeitet ein einzelnes Log-Event. Eingebettete Nachrichten erhalten jeweils einen eigenen Zustand. */
@RequiredArgsConstructor
final class EventMasker {

    private static final int MAX_EMBEDDED_EVENTS = 8;

    // FIELD erkennt nur den Feldanfang, z. B. firstName= oder "firstName": .
    // Wo der Wert endet, hängt von seiner Schreibweise ab (URL, String, Liste, ...).
    private static final String NAME = "[\\p{L}\\p{N}_.%+\\-]";
    private static final String FIELD = "(?<!" + NAME + ")(?<quote>[\"']?)"
            + "(?<key>" + NAME + "++(?:\\[\\])?)\\k<quote>\\h*[:=]\\h*";
    private static final Pattern EVENT_PART = Pattern.compile(
            "(?<json>" + JsonAnonymizer.START + ")|(?<xml>" + XmlAnonymizer.START + ")|" + FIELD);

    // Ein Leerzeichen allein beendet keinen Namen wie "Anna Maria".
    // Erst ein weiteres Feld oder die HTTP-Version markiert hier das Ende.
    private static final String NEXT_FIELD = "(?<!\\h)\\h++(?=" + NAME + "++\\h*[:=](?=[^=\\s])|HTTP/)";
    private static final Pattern VALUE_END = Pattern.compile("[&,;\\r\\n)}\\]]|" + NEXT_FIELD);
    private static final Pattern QUERY_END = Pattern.compile("[&#\\r\\n]|" + NEXT_FIELD);
    private static final Pattern LITERAL_PERCENT = Pattern.compile("%(?![0-9a-fA-F]{2})");

    private final String event;
    private final AnonymizationRules rules;
    private final int depth;

    private final StringBuilder result = new StringBuilder();
    private int textStart; // Erstes Zeichen, das noch nicht in result übernommen wurde.
    private char[] input;

    String mask() {
        // Nur neu eingelesene Nachrichten zählen, z. B. ein JSON-String im Feld "body".
        if (depth > MAX_EMBEDDED_EVENTS) {
            return MASK;
        }

        Matcher part = EVENT_PART.matcher(event);
        int searchFrom = 0;
        while (part.find(searchFrom)) {
            if (part.start("key") >= 0) {
                searchFrom = maskField(part);
            } else if (part.start("xml") >= 0 && XmlAnonymizer.isTypeArgument(event, part, rules)) {
                searchFrom = part.end();
            } else {
                searchFrom = maskPayload(part);
            }
        }

        // Ohne Ersetzung oder eingebettete Daten genügt ein Regex-Durchlauf über die ganze Zeile.
        if (textStart == 0) {
            return rules.maskMatches(event);
        }
        appendTextUntil(event.length());
        return result.toString();
    }

    private int maskPayload(Matcher part) {
        int start = part.start();
        appendTextUntil(start);

        // Beide Parser lesen dasselbe Zeichenarray. Reine Textlogs benötigen keine Kopie.
        if (input == null) {
            input = event.toCharArray();
        }
        int prefixLength = result.length();
        try {
            if (part.start("xml") >= 0) {
                textStart = XmlAnonymizer.mask(input, start, result, rules, this::maskEmbedded);
            } else {
                textStart = JsonAnonymizer.mask(input, start, result, rules, this::maskEmbedded);
            }
        } catch (JacksonException | IllegalArgumentException ex) {
            // Bei einem abgebrochenen Body auch bereits geschriebene Teile des Bodys verwerfen.
            // Nur das maskierte Präfix hat eine sichere Grenze.
            result.setLength(prefixLength);
            result.append(MASK);
            textStart = event.length();
        }
        return textStart;
    }

    private String maskEmbedded(String value) {
        return new EventMasker(value, rules, depth + 1).mask();
    }

    private int maskField(Matcher field) {
        int valueStart = field.end();
        boolean query = isQueryParameter(field.start());
        boolean sensitive = matchesKey(field.group("key")) || matchesEncodedValue(field, query);
        if (!sensitive) {
            // Die Suche läuft hinter dem Key weiter. Der bisherige Text bleibt für
            // Regexe zusammen, die über mehrere unmaskierte Felder reichen können.
            return valueStart;
        }

        appendTextUntil(valueStart);
        textStart = maskValue(valueStart, query);
        return textStart;
    }

    private void appendTextUntil(int end) {
        String text = event.substring(textStart, end);
        result.append(text.isBlank() ? text : rules.maskMatches(text));
    }

    private boolean matchesKey(String rawKey) {
        String key = decodeForMatching(rawKey);
        if (rules.matchesKey(key)) {
            return true;
        }
        // firstName[]=Ada soll auch von einer Regel für firstName erfasst werden.
        return key.endsWith("[]") && rules.matchesKey(key.substring(0, key.length() - 2));
    }

    private boolean isQueryParameter(int keyStart) {
        if (keyStart == 0) {
            return false;
        }
        char previous = event.charAt(keyStart - 1);
        return previous == '?' || previous == '&';
    }

    private boolean matchesEncodedValue(Matcher field, boolean query) {
        // Beim ersten Feld eines Formulars fehlt das führende '?' oder '&'.
        int valueStart = field.end();
        boolean firstFormField = field.start() == 0 && event.charAt(valueStart - 1) == '=';
        if (!query && !firstFormField) {
            return false;
        }

        // Nur für den Vergleich dekodieren. Die ursprüngliche URL bleibt sonst unverändert.
        String value = event.substring(valueStart, nextDelimiter(QUERY_END, valueStart));
        if (!value.contains("%") && !value.contains("+")) {
            return false;
        }
        return rules.matchesValue(decodeForMatching(value));
    }

    private static String decodeForMatching(String text) {
        // Ein einzelnes Prozentzeichen ist normaler Text. Gültige Sequenzen wie %40
        // im selben Parameter müssen trotzdem für die Regeln dekodiert werden.
        if (text.indexOf('%') >= 0) {
            text = LITERAL_PERCENT.matcher(text).replaceAll("%25");
        }
        return URLDecoder.decode(text, StandardCharsets.UTF_8);
    }

    /** Schreibt die Maske und liefert die Position direkt hinter dem ursprünglichen Wert. */
    private int maskValue(int start, boolean query) {
        if (query) {
            result.append(MASK);
            return nextDelimiter(QUERY_END, start);
        }

        char first = start < event.length() ? event.charAt(start) : '\0';
        if (first == '"' || first == '\'') {
            result.append(first).append(MASK).append(first);
            return afterQuote(start);
        }

        result.append(MASK);
        if (first == '[' || first == '{') {
            return afterContainer(start);
        }
        return nextDelimiter(VALUE_END, start);
    }

    private int nextDelimiter(Pattern delimiter, int start) {
        Matcher end = delimiter.matcher(event);
        return end.find(start) ? end.start() : event.length();
    }

    // Kommas und Klammern innerhalb von Listen, Maps und Strings beenden das Feld noch nicht.
    private int afterContainer(int start) {
        int level = 1;
        int position = start + 1;
        while (position < event.length() && level > 0) {
            switch (event.charAt(position)) {
                case '"', '\'' -> {
                    position = afterQuote(position);
                    continue;
                }
                case '[', '{' -> level++;
                case ']', '}' -> level--;
            }
            position++;
        }
        return position;
    }

    private int afterQuote(int start) {
        char quote = event.charAt(start);
        for (int i = start + 1; i < event.length(); i++) {
            char current = event.charAt(i);
            if (current == '\\') {
                i++; // Das Zeichen nach einem Backslash kann den String nicht beenden.
            } else if (current == quote) {
                return i + 1;
            }
        }
        // Bei abgeschnittenen Werten den Rest ebenfalls maskieren.
        return event.length();
    }
}

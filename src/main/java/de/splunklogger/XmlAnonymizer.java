package de.splunklogger;

import java.io.CharArrayReader;
import java.io.StringWriter;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.XMLStreamWriter;

import static de.splunklogger.AnonymizationRules.MASK;

final class XmlAnonymizer {

    private static final String NAME = "[\\p{L}_][\\p{L}\\p{N}_.:-]*+";
    // Nach dem Namen muss ein Tag-Ende oder ein Attribut folgen. So bleibt "x <max and y > 0" Text.
    static final String START = "<(?:\\?xml\\s|!DOCTYPE\\s|"
            + NAME + "(?=\\s*+/>|\\s++" + NAME + "\\s*+=)|(?<tag>" + NAME + ")\\s*+>)";

    private XmlAnonymizer() {
    }

    static boolean isTypeArgument(String event, Matcher part, AnonymizationRules rules) {
        // List<User> und Foo.<init> sehen wie Tags ohne Attribute aus.
        String tag = part.group("tag");
        if (tag == null || part.start() == 0) {
            return false;
        }
        char previous = event.charAt(part.start() - 1);
        if (!Character.isJavaIdentifierPart(previous) && previous != '.') {
            return false;
        }
        // Bei sensiblen Elementen hat der Schutz des Inhalts auch ohne End-Tag Vorrang.
        if (rules.matchesKey(tag.substring(tag.lastIndexOf(':') + 1))) {
            return false;
        }
        // Auch direkt an Text angehängtes XML wie "body<user>Ada</user>" erkennen.
        int nextTag = event.indexOf('<', part.end());
        return nextTag < 0 || (nextTag != part.end() && !event.startsWith("</" + tag, nextTag));
    }

    /** Reads one XML root, leaving trailing log text for the regular event scanner. */
    static int mask(char[] input, int offset, StringBuilder result, AnonymizationRules rules,
                    UnaryOperator<String> maskText) {
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_COALESCING, true);
        var buffer = new StringWriter();
        try {
            var reader = factory.createXMLStreamReader(new CharArrayReader(input, offset, input.length - offset));
            var writer = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(buffer);
            try {
                int depth = 0;
                int hidden = 0;
                while (reader.hasNext()) {
                    switch (reader.next()) {
                        case XMLStreamConstants.START_ELEMENT -> {
                            depth++;
                            if (hidden == 0) {
                                boolean sensitive = rules.matchesKey(reader.getLocalName());
                                writeStart(reader, writer, rules, sensitive ? value -> MASK : maskText);
                                if (sensitive) {
                                    writer.writeCharacters(MASK);
                                    hidden = depth;
                                }
                            }
                        }
                        case XMLStreamConstants.END_ELEMENT -> {
                            if (hidden == depth) {
                                hidden = 0;
                            }
                            if (hidden == 0) {
                                writer.writeEndElement();
                            }
                            if (--depth == 0) {
                                writer.flush();
                                int end = offset + reader.getLocation().getCharacterOffset();
                                if (end <= offset || end > input.length || input[end - 1] != '>') {
                                    throw new XMLStreamException("Unknown XML boundary");
                                }
                                result.append(buffer);
                                return end;
                            }
                        }
                        case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                            if (hidden == 0) {
                                writer.writeCharacters(maskText.apply(reader.getText()));
                            }
                        }
                        case XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE ->
                                throw new XMLStreamException("Unsupported XML declaration");
                    }
                }
                throw new XMLStreamException("Missing XML root");
            } finally {
                reader.close();
                writer.close();
            }
        } catch (XMLStreamException ex) {
            throw new IllegalArgumentException("Invalid XML log payload", ex);
        }
    }

    private static void writeStart(XMLStreamReader reader, XMLStreamWriter writer, AnonymizationRules rules,
                                   UnaryOperator<String> maskText) throws XMLStreamException {
        writer.writeStartElement(qualified(reader.getPrefix(), reader.getLocalName()));
        for (int i = 0; i < reader.getNamespaceCount(); i++) {
            writer.writeNamespace(reader.getNamespacePrefix(i), reader.getNamespaceURI(i));
        }
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            String name = reader.getAttributeLocalName(i);
            String value = rules.matchesKey(name) ? MASK : maskText.apply(reader.getAttributeValue(i));
            writer.writeAttribute(qualified(reader.getAttributePrefix(i), name), value);
        }
    }

    private static String qualified(String prefix, String name) {
        return prefix == null || prefix.isEmpty() ? name : prefix + ":" + name;
    }
}

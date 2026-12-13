package de.splunklogger;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Delegate;
import org.slf4j.event.KeyValuePair;

/** Optional Logback adapter for the central logger, appender or encoder. */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class LogbackAnonymizer {

    private final LogAnonymizer anonymizer;
    private final boolean enabled;

    public IThrowableProxy anonymizeThrowable(IThrowableProxy proxy) {
        return !enabled || proxy == null ? proxy : new AnonymizedThrowableProxy(proxy, anonymizer);
    }

    /** Retains the structured exception for Logback layouts such as %ex and JSON encoders. */
    public ILoggingEvent anonymizeEvent(ILoggingEvent event) {
        return !enabled || event == null ? event : new MaskedEvent(event);
    }

    /** For plain SLF4J sinks, render the masked proxy once without forwarding the raw throwable. */
    public void log(String message, Throwable error, BiConsumer<String, Throwable> sink) {
        if (!enabled) {
            sink.accept(message, error);
            return;
        }
        if (error == null) {
            anonymizer.log(message, masked -> sink.accept(masked, null));
            return;
        }
        String trace = ThrowableProxyUtil.asString(anonymizeThrowable(new ThrowableProxy(error)));
        anonymizer.log(message, masked -> {
            String prefix = masked == null || masked.isEmpty() ? "" : masked + System.lineSeparator();
            sink.accept(prefix + trace, null);
        });
    }

    private final class MaskedEvent implements ILoggingEvent {
        @Delegate
        private final ILoggingEvent source;
        private final String message;
        private final Map<String, String> mdc;
        private final IThrowableProxy throwable;
        private final List<KeyValuePair> pairs;

        MaskedEvent(ILoggingEvent source) {
            this.source = source;
            message = anonymizer.anonymize(source.getFormattedMessage());
            mdc = anonymizer.anonymizeMdc(source.getMDCPropertyMap());
            throwable = anonymizeThrowable(source.getThrowableProxy());
            var raw = source.getKeyValuePairs();
            pairs = raw == null ? null : raw.stream().map(this::maskPair).toList();
        }

        private KeyValuePair maskPair(KeyValuePair pair) {
            if (pair.value == null) {
                return pair;
            }
            return new KeyValuePair(pair.key, anonymizer.anonymizeValue(pair.key, pair.value.toString()));
        }

        @Override public String getMessage() { return message; }
        @Override public String getFormattedMessage() { return message; }
        // The message has already been formatted. Re-exporting the arguments would expose raw values.
        @Override public Object[] getArgumentArray() { return null; }
        @Override public IThrowableProxy getThrowableProxy() { return throwable; }
        @Override public Map<String, String> getMDCPropertyMap() { return mdc; }
        @Override @Deprecated public Map<String, String> getMdc() { return mdc; }
        @Override public List<KeyValuePair> getKeyValuePairs() { return pairs; }
    }
}

package de.splunklogger;

import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import lombok.Getter;

/** A snapshot without a reference to the original exception or its unmasked messages. */
@Getter
final class AnonymizedThrowableProxy implements IThrowableProxy {

    private final String className;
    private final String message;
    private final String overridingMessage;
    private final StackTraceElementProxy[] stackTraceElementProxyArray;
    private final int commonFrames;
    private final boolean cyclic;
    private final IThrowableProxy cause;
    private final IThrowableProxy[] suppressed;

    AnonymizedThrowableProxy(IThrowableProxy source, LogAnonymizer anonymizer) {
        this(source, anonymizer, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private AnonymizedThrowableProxy(IThrowableProxy source, LogAnonymizer anonymizer,
                                     Set<IThrowableProxy> path) {
        className = source.getClassName();
        message = anonymizer.anonymize(source.getMessage());
        overridingMessage = anonymizer.anonymize(source.getOverridingMessage());
        stackTraceElementProxyArray = source.getStackTraceElementProxyArray();
        commonFrames = source.getCommonFrames();
        cyclic = source.isCyclic() || !path.add(source);
        if (cyclic) {
            cause = null;
            suppressed = new IThrowableProxy[0];
            return;
        }
        var nested = source.getCause();
        cause = nested == null ? null : new AnonymizedThrowableProxy(nested, anonymizer, path);
        var others = source.getSuppressed();
        suppressed = others == null ? new IThrowableProxy[0] : Arrays.stream(others)
                .map(item -> new AnonymizedThrowableProxy(item, anonymizer, path))
                .toArray(IThrowableProxy[]::new);
        path.remove(source);
    }
}

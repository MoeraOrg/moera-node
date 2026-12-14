package org.moera.node.global;

import java.util.Collections;
import java.util.Map;

import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ConsoleEventEvaluatorTest {

    private final ConsoleEventEvaluator evaluator = new ConsoleEventEvaluator();

    @Test
    void suppressesRequestEventsUntilTheRequestIdIsCleared() {
        String logger = "org.moera.node.global.RequestCounter";

        Assertions.assertTrue(evaluator.evaluate(event(logger, Map.of())));
        Assertions.assertFalse(evaluator.evaluate(event(logger, Map.of("rid", "123abc"))));
        Assertions.assertTrue(evaluator.evaluate(event(logger, Collections.singletonMap("rid", null))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"NamingClient", "EventManager", "NotificationSender"})
    void suppressesOnlyExactLoggerSuffixes(String name) {
        Assertions.assertFalse(evaluator.evaluate(event("org.moera.node." + name, Map.of())));
        Assertions.assertTrue(evaluator.evaluate(event("org.moera.node.Other" + name, Map.of())));
        Assertions.assertTrue(evaluator.evaluate(event("org.moera.node." + name + "Pool", Map.of())));
    }

    private static LoggingEvent event(String logger, Map<String, String> mdc) {
        var event = new LoggingEvent();
        event.setLoggerName(logger);
        event.setMDCPropertyMap(mdc);
        return event;
    }

}

package org.moera.node.global;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.boolex.EventEvaluatorBase;

public class ConsoleEventEvaluator extends EventEvaluatorBase<ILoggingEvent> {

    @Override
    public boolean evaluate(ILoggingEvent event) {
        String logger = event.getLoggerName();
        return event.getMDCPropertyMap().get("rid") == null
            && !logger.endsWith(".NamingClient")
            && !logger.endsWith(".EventManager")
            && !logger.endsWith(".NotificationSender");
    }

}

package org.moera.node.event;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;

class SeenHeaderTest {

    @ParameterizedTest
    @CsvSource({"'123, 45', 123", "'invalid, 45', "})
    void parsesSeenHeaderPartsIndependently(String header, Long queueStartedAt) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setNativeHeader("seen", header);

        Assertions.assertEquals(new SeenHeader.Details(queueStartedAt, 45), SeenHeader.parse(accessor));
    }

}

package org.moera.node.liberin.receptor;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.moera.node.auth.TokenHash;
import org.moera.node.data.Token;
import org.moera.node.liberin.Liberin;
import org.moera.node.liberin.model.TokenAddedLiberin;
import org.moera.node.liberin.model.TokenUpdatedLiberin;
import org.moera.node.model.event.Event;
import org.moera.node.model.event.TokenAddedEvent;
import org.moera.node.model.event.TokenUpdatedEvent;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TokenReceptorTest {

    @Test
    void tokenEventsRevealOnlyTheOriginalPrefix() {
        Token token = new Token();
        token.setId(UUID.randomUUID());
        token.setTokenPrefix("ABCD");
        token.setTokenHash(TokenHash.hash("ABCDsecret"));
        var receptor = new CapturingTokenReceptor();

        receptor.added(new TokenAddedLiberin(token));
        assertEquals("ABCD\u2026", ((TokenAddedEvent) receptor.event).getToken().getToken());
        receptor.updated(new TokenUpdatedLiberin(token));
        assertEquals("ABCD\u2026", ((TokenUpdatedEvent) receptor.event).getToken().getToken());
    }

    private static class CapturingTokenReceptor extends TokenReceptor {

        private Event event;

        @Override
        protected void send(Liberin liberin, Event event) {
            this.event = event;
        }

    }

}

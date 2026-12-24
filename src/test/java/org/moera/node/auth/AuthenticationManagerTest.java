package org.moera.node.auth;

import java.sql.Timestamp;
import java.util.HexFormat;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.moera.node.data.TokenRepository;
import org.moera.node.util.Util;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@ExtendWith(MockitoExtension.class)
class AuthenticationManagerTest {

    private static final String SECRET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopq";

    private final UUID nodeId = UUID.randomUUID();

    @Mock
    private TokenRepository tokenRepository;

    @InjectMocks
    private AuthenticationManager authenticationManager;

    @Test
    void tokenLookupUsesTheRequestedNodeAndCurrentTime() {
        Timestamp before = Util.now();

        assertThrows(InvalidTokenException.class, () -> authenticationManager.getToken(SECRET, nodeId));

        Timestamp after = Util.now();
        var cutoff = ArgumentCaptor.forClass(Timestamp.class);
        verify(tokenRepository).findByTokenHash(eq(nodeId), eq(TokenHash.hash(SECRET)), cutoff.capture());
        assertFalse(cutoff.getValue().before(before));
        assertFalse(cutoff.getValue().after(after));
    }

    @Test
    void storedHashIsNeverUsedDirectlyAsACredential() {
        byte[] hash = TokenHash.hash(SECRET);
        String hex = HexFormat.of().formatHex(hash);
        String encoded = Util.base64urlencode(hash);

        assertThrows(InvalidTokenException.class, () -> authenticationManager.getToken(hex, nodeId));
        assertThrows(InvalidTokenException.class, () -> authenticationManager.getToken(encoded, nodeId));

        verify(tokenRepository).findByTokenHash(eq(nodeId), eq(TokenHash.hash(hex)), any(Timestamp.class));
        verify(tokenRepository).findByTokenHash(eq(nodeId), eq(TokenHash.hash(encoded)), any(Timestamp.class));
        verifyNoMoreInteractions(tokenRepository);
    }

}

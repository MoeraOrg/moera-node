package org.moera.node.api.node;

import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.validate.ValidationFailure;
import org.moera.node.rest.CommentController;
import org.moera.node.rest.ExceptionsControllerAdvice;
import org.moera.node.rest.PostingController;
import org.moera.node.rest.RemoteCommentController;
import org.moera.node.rest.RemotePostingController;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class IdempotencyKeyTest {

    @Test
    void optionalCaseSensitiveToken() {
        var headers = new HttpHeaders();
        assertNull(IdempotencyKey.parse(headers));
        String idempotencyKey = "A0-._~" + "b".repeat(122);
        headers.add("idempotency-key", idempotencyKey);
        assertEquals(idempotencyKey, IdempotencyKey.parse(headers));
        headers.add("Idempotency-Key", idempotencyKey);
        assertInvalid(headers);
    }

    @Test
    void rejectsEmptyCombinedMalformedAndOversizedValues() {
        for (String idempotencyKey : new String[]{"", "a,b", "two words", "кириллица", "a".repeat(129)}) {
            var headers = new HttpHeaders();
            headers.add("Idempotency-Key", idempotencyKey);
            assertInvalid(headers);
        }
    }

    @Test
    void allCreateRoutesRejectRepeatedHeaderLinesBeforeCreatingAnything() throws Exception {
        var advice = new ExceptionsControllerAdvice();
        var messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        ReflectionTestUtils.setField(advice, "messageSource", messages);
        var mvc = MockMvcBuilders.standaloneSetup(
            new PostingController(),
            new CommentController(),
            new RemotePostingController(),
            new RemoteCommentController()
        ).setControllerAdvice(advice).build();
        for (String path : new String[]{
            "/postings",
            "/postings/id/comments",
            "/nodes/peer_0/postings",
            "/nodes/peer_0/postings/id/comments"
        }) {
            var response = mvc.perform(post("/moera/api" + path)
                .header("Idempotency-Key", "key", "key")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andReturn().getResponse();
            assertEquals(400, response.getStatus());
            assertTrue(response.getContentAsString().contains("idempotency-key.invalid"));
        }
    }

    private static void assertInvalid(HttpHeaders headers) {
        var failure = assertThrows(ValidationFailure.class, () -> IdempotencyKey.parse(headers));
        assertEquals("idempotency-key.invalid", failure.getErrorCode());
    }

}

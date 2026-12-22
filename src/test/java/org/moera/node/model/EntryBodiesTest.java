package org.moera.node.model;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.principal.AccessCheckers;
import org.moera.node.data.Comment;
import org.moera.node.data.EntryRevision;
import org.moera.node.data.Posting;
import org.moera.node.operations.MediaAttachmentsProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class EntryBodiesTest {

    @Test
    void onlyIdenticalRequestedSourcesShareTheDecodedBody() {
        var posting = new Posting();
        posting.setId(UUID.randomUUID());
        var revision = new EntryRevision();
        revision.setId(UUID.randomUUID());
        revision.setEntry(posting);
        revision.setBodyPreview(Body.EMPTY);
        revision.setBody("{\"text\":\"<p>HTML</p>\"}");
        revision.setBodySrc(new String(revision.getBody()));
        posting.setCurrentRevision(revision);
        var info = PostingInfoUtil.build(posting, true, AccessCheckers.ADMIN, null, null);
        assertSame(info.getBody(), info.getBodySrc());
        assertNull(PostingInfoUtil.build(posting, false, AccessCheckers.ADMIN, null, null).getBodySrc());

        var comment = new Comment();
        comment.setId(UUID.randomUUID());
        comment.setPosting(posting);
        comment.setMoment(1L);
        var reply = new EntryRevision();
        reply.setId(UUID.randomUUID());
        reply.setEntry(comment);
        reply.setParent(revision);
        reply.setBodyPreview(Body.EMPTY);
        reply.setBody(revision.getBody());
        reply.setBodySrc(revision.getBodySrc());
        comment.setCurrentRevision(reply);
        var commentInfo = CommentInfoUtil.build(
            comment, MediaAttachmentsProvider.NONE, true, AccessCheckers.ADMIN, null, null
        );
        assertSame(commentInfo.getBody(), commentInfo.getBodySrc());

        reply.setBodySrc("{\"text\":\"HTML\"}");
        var plainText = CommentInfoUtil.build(
            comment, MediaAttachmentsProvider.NONE, true, AccessCheckers.ADMIN, null, null
        );
        assertEquals("HTML", plainText.getBodySrc().getText());
        assertEquals("<p>HTML</p>", plainText.getBody().getText());
    }
}

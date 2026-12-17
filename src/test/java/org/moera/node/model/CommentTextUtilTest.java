package org.moera.node.model;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.CommentText;
import org.moera.node.data.Entry;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommentTextUtilTest {

    @Test
    void externalSourceUrisAreCopiedAndRecognizedAsUnchanged() {
        var text = new CommentText();
        var sources = List.of("https://one.example/item", "https://two.example/item");
        text.setExternalSourceUri(sources);
        Entry entry = new Entry();

        CommentTextUtil.toEntry(text, entry);

        assertArrayEquals(sources.toArray(String[]::new), entry.getExternalSourceUri());
        assertTrue(CommentTextUtil.sameAsEntry(text, entry));
    }

}

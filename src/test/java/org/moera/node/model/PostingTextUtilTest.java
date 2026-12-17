package org.moera.node.model;

import java.util.List;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.PostingText;
import org.moera.node.data.Entry;

public class PostingTextUtilTest {

    @Test
    void externalSourceUrisAreCopiedAndRecognizedAsUnchanged() {
        var text = new PostingText();
        var sources = List.of("https://one.example/item", "https://two.example/item");
        text.setExternalSourceUri(sources);
        Entry entry = new Entry();

        PostingTextUtil.toEntry(text, entry);

        Assertions.assertArrayEquals(sources.toArray(String[]::new), entry.getExternalSourceUri());
        Assertions.assertTrue(PostingTextUtil.sameAsEntry(text, entry));
    }

}

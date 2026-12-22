package org.moera.node.model;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.AvatarImage;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.body.LinkPreview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class BodyUtilTest {

    @Test
    void cloneWithoutTextOmitsSubjectAndTextAndKeepsAnEmptyBodyEmpty() {
        var source = new Body();
        source.setSubject("Title");
        source.setText("Text");

        assertEquals(Body.EMPTY, BodyUtil.cloneWithoutText(source).getEncoded());
    }

    @Test
    void clonedPreviewsKeepTheirMetadataAndInvalidateOnlyTheirOwnBody() {
        var avatar = new AvatarImage();
        avatar.setMediaId("avatar");
        avatar.setExtra(new Object());
        var first = new LinkPreview();
        first.setTitle("First");
        first.setOwnerName("owner_0");
        first.setOwnerAvatar(avatar);
        var second = new LinkPreview();
        second.setUrl("https://example.org/");
        second.setImageHash("image");
        var source = new Body();
        source.setLinkPreviews(List.of(first, second));
        String metadata = source.getEncoded();
        source.setSubject("Title");
        source.setText("Text");
        String original = source.getEncoded();

        Body copy = BodyUtil.cloneWithoutText(source);

        assertEquals(metadata, copy.getEncoded());
        var preview = copy.getLinkPreviews().getFirst();
        assertNotSame(first, preview);
        assertNotSame(second, copy.getLinkPreviews().getLast());
        assertNotSame(avatar, preview.getOwnerAvatar());
        assertNull(preview.getOwnerAvatar().getExtra());
        preview.getOwnerAvatar().setMediaId("changed");
        preview.setTitle("Changed");
        assertEquals("Changed", new Body(copy.getEncoded()).getLinkPreviews().getFirst().getTitle());
        assertEquals("avatar", avatar.getMediaId());
        assertSame(original, source.getEncoded());

        first.setTitle("Updated");
        assertEquals("Updated", new Body(source.getEncoded()).getLinkPreviews().getFirst().getTitle());
        assertEquals("Changed", preview.getTitle());
    }

}

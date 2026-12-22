package org.moera.node.model;

import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.body.LinkPreview;
import org.springframework.beans.BeanUtils;

public class BodyUtil {

    public static Body cloneWithoutText(Body source) {
        Body copy = new Body();
        // Copy other metadata without reading the encoded JSON or reparenting the original previews.
        BeanUtils.copyProperties(source, copy, "encoded", "subject", "text", "linkPreviews");
        var previews = source.getLinkPreviews();
        if (!previews.isEmpty()) {
            copy.setLinkPreviews(previews.stream().map(BodyUtil::cloneLinkPreview).toList());
        }
        return copy;
    }

    private static LinkPreview cloneLinkPreview(LinkPreview source) {
        LinkPreview copy = new LinkPreview();
        BeanUtils.copyProperties(source, copy, "ownerAvatar");
        if (source.getOwnerAvatar() != null) {
            var avatar = source.getOwnerAvatar().clone();
            avatar.setExtra(null);
            copy.setOwnerAvatar(avatar);
        }
        return copy;
    }

}

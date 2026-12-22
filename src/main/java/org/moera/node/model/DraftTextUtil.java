package org.moera.node.model;

import java.util.List;
import java.util.Set;

import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.DraftText;
import org.moera.lib.node.types.SourceFormat;
import org.moera.lib.node.types.body.Body;
import org.moera.node.data.Draft;
import org.moera.node.data.MediaFile;
import org.moera.node.media.LocalRemoteMedia;
import org.moera.node.text.HeadingExtractor;
import org.moera.node.text.MediaExtractor;
import org.moera.node.text.TextConverter;
import org.moera.node.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.ObjectUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

public class DraftTextUtil {

    private static final Logger log = LoggerFactory.getLogger(DraftTextUtil.class);

    public static EntryBodies toDraft(
        DraftText draftText,
        Draft draft,
        TextConverter textConverter,
        List<LocalRemoteMedia> media
    ) {
        draft.setDraftType(draftText.getDraftType());
        draft.setEditedAt(Util.now());
        draft.setRepliedToId(draftText.getRepliedToId());
        if (draftText.getOwnerFullName() != null) {
            draft.setOwnerFullName(draftText.getOwnerFullName());
        }
        if (draftText.getOwnerSourceUri() != null) {
            draft.setOwnerSourceUri(draftText.getOwnerSourceUri());
        }
        if (draftText.getOwnerAvatar() != null) {
            MediaFile ownerAvatarMediaFile = AvatarDescriptionUtil.getMediaFile(draftText.getOwnerAvatar());
            if (ownerAvatarMediaFile != null) {
                draft.setOwnerAvatarMediaFile(ownerAvatarMediaFile);
            }
            if (draftText.getOwnerAvatar().getShape() != null) {
                draft.setOwnerAvatarShape(draftText.getOwnerAvatar().getShape());
            }
        }

        if (draftText.getRejectedReactions() != null) {
            if (draftText.getRejectedReactions().getPositive() != null) {
                draft.setRejectedReactionsPositive(draftText.getRejectedReactions().getPositive());
            }
            if (draftText.getRejectedReactions().getNegative() != null) {
                draft.setRejectedReactionsNegative(draftText.getRejectedReactions().getNegative());
            }
        }
        if (draftText.getCommentRejectedReactions() != null) {
            if (draftText.getCommentRejectedReactions().getPositive() != null) {
                draft.setChildRejectedReactionsPositive(draftText.getCommentRejectedReactions().getPositive());
            }
            if (draftText.getCommentRejectedReactions().getNegative() != null) {
                draft.setChildRejectedReactionsNegative(draftText.getCommentRejectedReactions().getNegative());
            }
        }
        if (draftText.getBodySrcFormat() != null) {
            draft.setBodySrcFormat(draftText.getBodySrcFormat());
        }

        EntryBodies bodies = updateBody(draftText.getBodySrc(), draft, textConverter, media);

        if (draftText.getMediaCaptions() != null) {
            try {
                draft.setMediaCaptions(new ObjectMapper().writeValueAsString(draftText.getMediaCaptions()));
            } catch (JacksonException e) {
                log.error("Error serializing DraftText.mediaCaptions", e);
            }
        }

        if (draftText.getPublishAt() != null) {
            draft.setPublishAt(Util.toTimestamp(draftText.getPublishAt()));
        }

        if (draftText.getUpdateInfo() != null) {
            if (draftText.getUpdateInfo().getImportant() != null) {
                draft.setUpdateImportant(draftText.getUpdateInfo().getImportant());
            }
            if (draftText.getUpdateInfo().getDescription() != null) {
                draft.setUpdateDescription(draftText.getUpdateInfo().getDescription());
            }
        }

        if (draftText.getOperations() != null) {
            try {
                draft.setOperations(new ObjectMapper().writeValueAsString(draftText.getOperations()));
            } catch (JacksonException e) {
                log.error("Error serializing DraftText.operations", e);
            }
        }

        if (draftText.getCommentOperations() != null) {
            try {
                draft.setChildOperations(new ObjectMapper().writeValueAsString(draftText.getCommentOperations()));
            } catch (JacksonException e) {
                log.error("Error serializing DraftText.commentOperations", e);
            }
        }

        return bodies;
    }

    private static EntryBodies updateBody(
        Body source,
        Draft draft,
        TextConverter textConverter,
        List<LocalRemoteMedia> media
    ) {
        if (source == null) {
            return EntryBodies.decode(draft.getBodySrc(), draft.getBody());
        }
        if (draft.getBodySrcFormat() == SourceFormat.APPLICATION) {
            draft.setBodySrc(Body.EMPTY);
            draft.setBody(source.getEncoded());
            draft.setBodyFormat(BodyFormat.APPLICATION.getValue());
            return new EntryBodies(new Body(Body.EMPTY), source);
        }

        draft.setBodySrc(source.getEncoded());
        Body body = textConverter.toHtml(draft.getBodySrcFormat(), source);
        draft.setBody(body.getEncoded());
        draft.setBodyFormat(BodyFormat.MESSAGE.getValue());
        String heading = HeadingExtractor.extractHeading(body, null, true);
        if (ObjectUtils.isEmpty(heading)) {
            heading = getAttachmentIcons(body, media);
        }
        draft.setHeading(heading != null ? heading : "");

        return new EntryBodies(source, body);
    }

    private static String getAttachmentIcons(Body body, List<LocalRemoteMedia> media) {
        if (ObjectUtils.isEmpty(media)) {
            return null;
        }

        Set<String> embeds = MediaExtractor.extractMediaFileIds(body);
        if (media.size() <= embeds.size()) {
            return null;
        }

        boolean hasGallery = false;
        boolean hasAttachedFiles = false;
        for (var item : media) {
            if (embeds.contains(item.hash())) {
                continue;
            }
            if (item.attachment()) {
                hasAttachedFiles = true;
            } else {
                hasGallery = true;
            }
        }

        String icons = "";
        if (hasAttachedFiles) {
            icons += HeadingExtractor.EMOJI_FILE;
        }
        if (hasGallery) {
            icons += HeadingExtractor.EMOJI_PICTURE;
        }

        return icons;
    }

}

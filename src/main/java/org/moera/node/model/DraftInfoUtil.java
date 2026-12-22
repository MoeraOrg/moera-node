package org.moera.node.model;

import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.CommentOperations;
import org.moera.lib.node.types.DraftInfo;
import org.moera.lib.node.types.PostingOperations;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.data.Draft;
import org.moera.node.media.grant.MediaGrantGenerator;
import org.moera.node.option.Options;
import org.moera.node.operations.DraftAttachmentsProvider;
import org.moera.node.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

public class DraftInfoUtil {

    private static final Logger log = LoggerFactory.getLogger(DraftInfoUtil.class);

    public static DraftInfo build(
        Draft draft, DraftAttachmentsProvider attachmentsProvider, DirectServeOperations directServe, Options options
    ) {
        EntryBodies bodies = EntryBodies.decode(draft.getBodySrc(), draft.getBody());
        return build(draft, bodies, attachmentsProvider, directServe, options);
    }

    public static DraftInfo build(
        Draft draft,
        EntryBodies bodies,
        DraftAttachmentsProvider attachmentsProvider,
        DirectServeOperations directServe,
        Options options
    ) {
        DraftInfo draftInfo = new DraftInfo();
        
        draftInfo.setId(draft.getId().toString());
        draftInfo.setDraftType(draft.getDraftType());
        draftInfo.setReceiverName(draft.getReceiverName());
        draftInfo.setReceiverPostingId(draft.getReceiverPostingId());
        draftInfo.setReceiverCommentId(draft.getReceiverCommentId());
        draftInfo.setRepliedToId(draft.getRepliedToId());
        draftInfo.setCreatedAt(Util.toEpochSecond(draft.getCreatedAt()));
        draftInfo.setEditedAt(Util.toEpochSecond(draft.getEditedAt()));
        draftInfo.setDeadline(Util.toEpochSecond(draft.getDeadline()));
        draftInfo.setOwnerFullName(draft.getOwnerFullName());
        draftInfo.setOwnerSourceUri(draft.getOwnerSourceUri());

        if (draft.getOwnerAvatarMediaFile() != null) {
            draftInfo.setOwnerAvatar(
                AvatarImageUtil.build(draft.getOwnerAvatarMediaFile(), draft.getOwnerAvatarShape(), directServe)
            );
        }

        draftInfo.setRejectedReactions(
            RejectedReactionsUtil.build(draft.getRejectedReactionsPositive(), draft.getRejectedReactionsNegative())
        );
        draftInfo.setCommentRejectedReactions(
            RejectedReactionsUtil.build(
                draft.getChildRejectedReactionsPositive(),
                draft.getChildRejectedReactionsNegative()
            )
        );

        draftInfo.setBodySrc(bodies.source());
        draftInfo.setBodySrcFormat(draft.getBodySrcFormat());
        draftInfo.setBody(bodies.body());
        draftInfo.setBodyFormat(BodyFormat.forValue(draft.getBodyFormat()));

        var grantSupplier = options != null ? new MediaGrantGenerator(options) : null;
        draftInfo.setMedia(attachmentsProvider.getMediaAttachments(draft, grantSupplier));

        if (draft.getMediaCaptions() != null) {
            try {
                draftInfo.setMediaCaptions(
                    new ObjectMapper().readValue(draft.getMediaCaptions(), new TypeReference<>() {
                    })
                );
            } catch (JacksonException e) {
                log.error("Error deserializing Draft.mediaCaptions", e);
            }
        }

        draftInfo.setHeading(draft.getHeading());
        draftInfo.setPublishAt(Util.toEpochSecond(draft.getPublishAt()));

        if (!UpdateInfoUtil.isEmpty(draft)) {
            draftInfo.setUpdateInfo(UpdateInfoUtil.build(draft));
        }

        try {
            draftInfo.setOperations(new ObjectMapper().readValue(draft.getOperations(), PostingOperations.class));
        } catch (JacksonException e) {
            log.error("Error deserializing Draft.operations", e);
        }

        try {
            draftInfo.setCommentOperations(
                new ObjectMapper().readValue(draft.getChildOperations(), CommentOperations.class)
            );
        } catch (JacksonException e) {
            log.error("Error deserializing Draft.childOperations", e);
        }

        return draftInfo;
    }

}

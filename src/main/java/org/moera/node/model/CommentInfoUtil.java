package org.moera.node.model;

import java.util.ArrayList;
import java.util.List;

import org.moera.lib.crypto.CryptoUtil;
import org.moera.lib.node.types.AvatarImage;
import org.moera.lib.node.types.BlockedOperation;
import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.CommentInfo;
import org.moera.lib.node.types.CommentOperations;
import org.moera.lib.node.types.EmojiList;
import org.moera.lib.node.types.ReactionOperations;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.principal.AccessChecker;
import org.moera.lib.node.types.principal.AccessCheckers;
import org.moera.lib.node.types.principal.Principal;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.data.Comment;
import org.moera.node.data.EntryRevision;
import org.moera.node.data.OwnComment;
import org.moera.node.media.grant.MediaGrantGenerator;
import org.moera.node.operations.MediaAttachmentsProvider;
import org.moera.node.option.Options;
import org.moera.node.util.SheriffUtil;
import org.moera.node.util.Util;

public class CommentInfoUtil {

    // for liberin models
    public static CommentInfo build(
        Comment comment, AccessChecker accessChecker, Options options, DirectServeOperations directServe
    ) {
        return build(
            comment,
            comment.getCurrentRevision(),
            MediaAttachmentsProvider.relations(directServe),
            false,
            accessChecker,
            options,
            directServe
        );
    }

    public static CommentInfo build(
        Comment comment,
        MediaAttachmentsProvider mediaAttachmentsProvider,
        AccessChecker accessChecker,
        Options options,
        DirectServeOperations directServe
    ) {
        return build(
            comment,
            comment.getCurrentRevision(),
            mediaAttachmentsProvider,
            false,
            accessChecker,
            options,
            directServe
        );
    }

    public static CommentInfo build(
        Comment comment,
        MediaAttachmentsProvider mediaAttachmentsProvider,
        boolean includeSource,
        AccessChecker accessChecker,
        Options options,
        DirectServeOperations directServe
    ) {
        return build(
            comment,
            comment.getCurrentRevision(),
            mediaAttachmentsProvider,
            includeSource,
            accessChecker,
            options,
            directServe
        );
    }

    public static CommentInfo build(
        Comment comment,
        EntryRevision revision,
        MediaAttachmentsProvider mediaAttachmentsProvider,
        boolean includeSource,
        AccessChecker accessChecker,
        Options options,
        DirectServeOperations directServe
    ) {
        CommentInfo commentInfo = new CommentInfo();
        buildTo(
            commentInfo,
            comment,
            revision,
            mediaAttachmentsProvider,
            includeSource,
            accessChecker,
            options,
            directServe
        );
        return commentInfo;
    }

    private static void buildTo(
        CommentInfo commentInfo,
        Comment comment,
        EntryRevision revision,
        MediaAttachmentsProvider mediaAttachmentsProvider,
        boolean includeSource,
        AccessChecker accessChecker,
        Options options,
        DirectServeOperations directServe
    ) {
        commentInfo.setId(comment.getId().toString());
        commentInfo.setOwnerName(comment.getOwnerName());
        commentInfo.setOwnerFullName(comment.getOwnerFullName());
        commentInfo.setOwnerSourceUri(comment.getOwnerSourceUri());
        commentInfo.setOwnerGender(comment.getOwnerGender());
        if (comment.getOwnerAvatarMediaFile() != null) {
            commentInfo.setOwnerAvatar(
                AvatarImageUtil.build(comment.getOwnerAvatarMediaFile(), comment.getOwnerAvatarShape(), directServe)
            );
        }
        commentInfo.setPostingId(comment.getPosting().getId().toString());
        commentInfo.setPostingRevisionId(revision.getParent().getId().toString());
        commentInfo.setRevisionId(revision.getId().toString());
        commentInfo.setTotalRevisions(comment.getTotalRevisions());
        commentInfo.setBodyPreview(new Body(revision.getBodyPreview()));
        EntryBodies bodies = EntryBodies.decode(includeSource ? revision.getBodySrc() : null, revision.getBody());
        commentInfo.setBodySrc(bodies.source());
        commentInfo.setBodySrcHash(CryptoUtil.digest(CryptoUtil.fingerprint(revision.getBodySrc())));
        commentInfo.setBodySrcFormat(revision.getBodySrcFormat());
        commentInfo.setBody(bodies.body());
        commentInfo.setBodyFormat(BodyFormat.forValue(revision.getBodyFormat()));
        var grantSupplier = options != null ? new MediaGrantGenerator(options) : null;
        commentInfo.setMedia(mediaAttachmentsProvider.getMediaAttachments(revision, grantSupplier));
        commentInfo.setHeading(revision.getHeading());
        commentInfo.setDescription(revision.getDescription());
        if (comment.getRepliedTo() != null) {
            commentInfo.setRepliedTo(RepliedToUtil.build(comment, directServe));
        }
        commentInfo.setMoment(comment.getMoment());
        commentInfo.setCreatedAt(Util.toEpochSecond(comment.getCreatedAt()));
        commentInfo.setEditedAt(Util.toEpochSecond(comment.getEditedAt()));
        commentInfo.setDeletedAt(Util.toEpochSecond(comment.getDeletedAt()));
        commentInfo.setRevisionCreatedAt(Util.toEpochSecond(revision.getCreatedAt()));
        commentInfo.setDeadline(Util.toEpochSecond(comment.getDeadline()));
        commentInfo.setDigest(revision.getDigest());
        commentInfo.setSignature(revision.getSignature());
        commentInfo.setSignatureVersion(revision.getSignatureVersion());
        if (comment.isPremoderating()) {
            commentInfo.setPremoderating(comment.isPremoderating());
        }

        CommentOperations operations = new CommentOperations();
        operations.setView(comment.getViewCompound(), Principal.PUBLIC);
        operations.setEdit(comment.getEditCompound(), Principal.OWNER);
        operations.setDelete(comment.getDeleteCompound(), Principal.PRIVATE);
        operations.setViewExternalSource(comment.getViewExternalSourceCompound(), Principal.PUBLIC);
        operations.setViewReactions(comment.getViewReactionsCompound(), Principal.PUBLIC);
        operations.setViewNegativeReactions(comment.getViewNegativeReactionsCompound(), Principal.PUBLIC);
        operations.setViewReactionTotals(comment.getViewReactionTotalsCompound(), Principal.PUBLIC);
        operations.setViewNegativeReactionTotals(comment.getViewNegativeReactionTotalsCompound(), Principal.PUBLIC);
        operations.setViewReactionRatios(comment.getViewReactionRatiosCompound(), Principal.PUBLIC);
        operations.setViewNegativeReactionRatios(comment.getViewNegativeReactionRatiosCompound(), Principal.PUBLIC);
        operations.setAddReaction(comment.getAddReactionCompound(), Principal.SIGNED);
        operations.setAddNegativeReaction(comment.getAddNegativeReactionCompound(), Principal.SIGNED);
        commentInfo.setOperations(operations);

        ReactionOperations reactionOperations = new ReactionOperations();
        reactionOperations.setView(comment.getReactionOperations().getView(), Principal.UNSET);
        reactionOperations.setDelete(comment.getReactionOperations().getDelete(), Principal.UNSET);
        commentInfo.setReactionOperations(reactionOperations);

        if (accessChecker.isPrincipal(comment.getViewOperationsE(), Scope.VIEW_CONTENT)) {
            CommentOperations ownerOperations = new CommentOperations();
            ownerOperations.setView(comment.getViewPrincipal(), Principal.PUBLIC);
            ownerOperations.setEdit(comment.getEditPrincipal(), Principal.OWNER);
            ownerOperations.setDelete(comment.getDeletePrincipal(), Principal.PRIVATE);
            ownerOperations.setViewExternalSource(comment.getViewExternalSourcePrincipal(), Principal.PUBLIC);
            ownerOperations.setViewReactions(comment.getViewReactionsPrincipal(), Principal.PUBLIC);
            ownerOperations.setViewNegativeReactions(comment.getViewNegativeReactionsPrincipal(), Principal.PUBLIC);
            ownerOperations.setViewReactionTotals(comment.getViewReactionTotalsPrincipal(), Principal.PUBLIC);
            ownerOperations.setViewNegativeReactionTotals(
                comment.getViewNegativeReactionTotalsPrincipal(), Principal.PUBLIC
            );
            ownerOperations.setViewReactionRatios(comment.getViewReactionRatiosPrincipal(), Principal.PUBLIC);
            ownerOperations.setViewNegativeReactionRatios(
                comment.getViewNegativeReactionRatiosPrincipal(), Principal.PUBLIC
            );
            ownerOperations.setAddReaction(comment.getAddReactionPrincipal(), Principal.SIGNED);
            ownerOperations.setAddNegativeReaction(comment.getAddNegativeReactionPrincipal(), Principal.SIGNED);
            commentInfo.setOwnerOperations(ownerOperations);

            CommentOperations seniorOperations = new CommentOperations();
            seniorOperations.setView(comment.getParentViewPrincipal(), Principal.UNSET);
            seniorOperations.setEdit(comment.getParentEditPrincipal(), Principal.UNSET);
            seniorOperations.setDelete(comment.getParentDeletePrincipal(), Principal.UNSET);
            seniorOperations.setViewExternalSource(
                comment.getParentViewExternalSourcePrincipal(), Principal.UNSET
            );
            seniorOperations.setViewReactions(comment.getParentViewReactionsPrincipal(), Principal.UNSET);
            seniorOperations.setViewNegativeReactions(
                comment.getParentViewNegativeReactionsPrincipal(), Principal.UNSET
            );
            seniorOperations.setViewReactionTotals(comment.getParentViewReactionTotalsPrincipal(), Principal.UNSET);
            seniorOperations.setViewNegativeReactionTotals(
                comment.getParentViewNegativeReactionTotalsPrincipal(), Principal.UNSET
            );
            seniorOperations.setViewReactionRatios(comment.getParentViewReactionRatiosPrincipal(), Principal.UNSET);
            seniorOperations.setViewNegativeReactionRatios(
                comment.getParentViewNegativeReactionRatiosPrincipal(), Principal.UNSET
            );
            seniorOperations.setAddReaction(comment.getParentAddReactionPrincipal(), Principal.UNSET);
            seniorOperations.setAddNegativeReaction(comment.getParentAddNegativeReactionPrincipal(), Principal.UNSET);
            commentInfo.setSeniorOperations(seniorOperations);
        }

        commentInfo.setSheriffMarks(SheriffUtil.deserializeSheriffMarks(comment.getSheriffMarks()).orElse(null));
        setSheriffUserListReferred(commentInfo, comment.isSheriffUserListReferred());

        commentInfo.setOwnerRejectedReactions(
            RejectedReactionsUtil.build(comment.getRejectedReactionsPositive(), comment.getRejectedReactionsNegative())
        );
        commentInfo.setSeniorRejectedReactions(
            RejectedReactionsUtil.build(
                comment.getParentRejectedReactionsPositive(),
                comment.getParentRejectedReactionsNegative()
            )
        );
        commentInfo.setRejectedReactions(
            RejectedReactionsUtil.build(
                EmojiList.combine(comment.getParentRejectedReactionsPositive(), comment.getRejectedReactionsPositive()),
                EmojiList.combine(comment.getParentRejectedReactionsNegative(), comment.getRejectedReactionsNegative())
            )
        );

        commentInfo.setReactions(ReactionTotalsInfoUtil.build(comment.getReactionTotals(), comment, accessChecker));
        if (
            accessChecker.isPrincipal(comment.getViewExternalSourceE(), Scope.VIEW_CONTENT)
            && comment.getExternalSourceUri().length > 0
        ) {
            commentInfo.setExternalSourceUri(List.of(comment.getExternalSourceUri()));
        }
    }

    public static CommentUiInfo buildForUi(
        Comment comment,
        MediaAttachmentsProvider mediaAttachmentsProvider,
        DirectServeOperations directServe
    ) {
        CommentUiInfo info = new CommentUiInfo();

        buildTo(
            info,
            comment,
            comment.getCurrentRevision(),
            mediaAttachmentsProvider,
            false,
            AccessCheckers.PUBLIC,
            null,
            directServe
        );
        String saneBodyPreview = comment.getCurrentRevision().getSaneBodyPreview();
        setSaneBodyPreview(info, saneBodyPreview != null ? saneBodyPreview : info.getBodyPreview().getText());
        String saneBody = comment.getCurrentRevision().getSaneBody();
        setSaneBody(info, saneBody != null ? saneBody : info.getBody().getText());

        return info;
    }

    public static String getRepliedToId(CommentInfo info) {
        return info.getRepliedTo() != null ? info.getRepliedTo().getId() : null;
    }

    public static String getRepliedToRevisionId(CommentInfo info) {
        return info.getRepliedTo() != null ? info.getRepliedTo().getRevisionId() : null;
    }

    public static String getRepliedToName(CommentInfo info) {
        return info.getRepliedTo() != null ? info.getRepliedTo().getName() : null;
    }

    public static String getRepliedToFullName(CommentInfo info) {
        return info.getRepliedTo() != null ? info.getRepliedTo().getFullName() : null;
    }

    public static String getRepliedToSourceUri(CommentInfo info) {
        return info.getRepliedTo() != null ? info.getRepliedTo().getSourceUri() : null;
    }

    public static AvatarImage getRepliedToAvatar(CommentInfo info) {
        return info.getRepliedTo() != null ? info.getRepliedTo().getAvatar() : null;
    }

    public static void putBlockedOperations(CommentInfo info, List<BlockedOperation> operations) {
        if (operations != null) {
            if (info.getBlockedOperations() == null) {
                info.setBlockedOperations(new ArrayList<>());
            }
            for (BlockedOperation operation : operations) {
                if (operation == BlockedOperation.REACTION && !info.getBlockedOperations().contains("addReaction")) {
                    info.getBlockedOperations().add("addReaction");
                }
            }
        }
    }

    public static String getSaneBodyPreview(CommentInfo info) {
        return info.getOrCreateExtra(CommentInfoExtra::new).getSaneBodyPreview();
    }

    public static void setSaneBodyPreview(CommentInfo info, String saneBodyPreview) {
        info.getOrCreateExtra(CommentInfoExtra::new).setSaneBodyPreview(saneBodyPreview);
    }

    public static String getSaneBody(CommentInfo info) {
        return info.getOrCreateExtra(CommentInfoExtra::new).getSaneBody();
    }

    public static void setSaneBody(CommentInfo info, String saneBody) {
        info.getOrCreateExtra(CommentInfoExtra::new).setSaneBody(saneBody);
    }

    public static boolean isSheriffUserListReferred(CommentInfo info) {
        return info.getOrCreateExtra(CommentInfoExtra::new).isSheriffUserListReferred();
    }

    public static void setSheriffUserListReferred(CommentInfo info, boolean sheriffUserListReferred) {
        info.getOrCreateExtra(CommentInfoExtra::new).setSheriffUserListReferred(sheriffUserListReferred);
    }

    public static void toOwnComment(CommentInfo info, OwnComment ownComment) {
        ownComment.setRemotePostingId(info.getPostingId());
        ownComment.setRemoteCommentId(info.getId());
        ownComment.setRemoteRepliedToName(getRepliedToName(info));
        ownComment.setRemoteRepliedToFullName(getRepliedToFullName(info));
        ownComment.setRemoteRepliedToSourceUri(getRepliedToSourceUri(info));
        ownComment.setHeading(info.getHeading());
        ownComment.setCreatedAt(Util.now());
    }

}

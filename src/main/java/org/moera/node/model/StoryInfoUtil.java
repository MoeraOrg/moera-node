package org.moera.node.model;

import java.util.List;
import java.util.function.Function;

import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.ReadLaterInfo;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.StoryInfo;
import org.moera.lib.node.types.StoryOperations;
import org.moera.lib.node.types.StorySummaryData;
import org.moera.lib.node.types.principal.AccessChecker;
import org.moera.lib.node.types.principal.Principal;
import org.moera.node.data.Feed;
import org.moera.node.data.Story;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.util.Util;

public class StoryInfoUtil {

    // See also StoryEvent constructor
    private static void buildTo(StoryInfo info, Story story, AccessChecker accessChecker) {
        info.setId(story.getId().toString());
        info.setFeedName(story.getFeedName());
        info.setStoryType(story.getStoryType());
        info.setCreatedAt(Util.toEpochSecond(story.getCreatedAt()));
        info.setPublishedAt(Util.toEpochSecond(story.getPublishedAt()));
        info.setPinned(story.isPinned());
        info.setMoment(story.getMoment());
        if (accessChecker.isPrincipal(Principal.ADMIN, Scope.VIEW_FEEDS)) {
            info.setViewed(story.isViewed());
            info.setRead(story.isRead());
            info.setSatisfied(story.isSatisfied());
            if (Feed.READ_LATER.equals(story.getFeedName())) {
                info.setEnableReminders(story.isRemindersEnabled());
            }
            if (story.getReadLaterSavedAt() != null) {
                var readLater = new ReadLaterInfo();
                if (story.getReadLaterStoryId() != null) {
                    readLater.setStoryId(story.getReadLaterStoryId().toString());
                    readLater.setMoment(story.getReadLaterMoment());
                }
                readLater.setSavedAt(Util.toEpochSecond(story.getReadLaterSavedAt()));
                info.setReadLater(readLater);
            }
        }
        if (story.getSummary().startsWith("{")) {
            info.setSummaryData(story.getSummaryData());
        } else if (story.getSummary().isEmpty()) {
            info.setSummaryData(new StorySummaryData());
        } else {
            info.setSummary(story.getSummary());
        }
        if (
            accessChecker.isPrincipal(Principal.ADMIN, Scope.VIEW_CONTENT)
            && story.getExternalSourceUri().length > 0
        ) {
            info.setExternalSourceUri(List.of(story.getExternalSourceUri()));
        }
        StoryOperations operations = new StoryOperations();
        operations.setView(story.getViewPrincipal());
        operations.setEdit(Principal.ADMIN);
        operations.setDelete(Principal.ADMIN);
        info.setOperations(operations);
    }

    public static StoryInfo build(
        Story story,
        AccessChecker accessChecker,
        Function<Story, PostingInfo> buildPostingInfo,
        DirectServeOperations directServe
    ) {
        StoryInfo info = new StoryInfo();
        buildTo(info, story, accessChecker);

        switch (story.getStoryType()) {
            case POSTING_ADDED:
                info.setRemoteNodeName(story.getRemoteNodeName());
                info.setRemotePostingId(story.getRemotePostingId());
                if (
                    story.getViewPrincipal().isUnset()
                    || accessChecker.isPrincipal(story.entryViewPrincipalFilter(), Scope.VIEW_CONTENT)
                ) {
                    info.setPosting(buildPostingInfo.apply(story));
                }
                break;

            case POSTING_SHARED:
                info.setPostingId(story.getEntry().getId().toString());
                info.setSummaryNodeName(story.getRemoteOwnerName());
                info.setSummaryFullName(story.getRemoteOwnerFullName());
                info.setSummarySourceUri(story.getRemoteOwnerSourceUri());
                if (story.getRemoteOwnerAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteOwnerAvatarMediaFile(), story.getRemoteOwnerAvatarShape(), directServe
                    ));
                }
                if (story.getSharing() != null) {
                    info.setRemoteStoryMoment(story.getSharing().getRemoteStoryMoment());
                }
                break;

            case POSTING_REFERRED:
                info.setPostingId(story.getEntry().getId().toString());
                info.setSummaryNodeName(story.getRemoteOwnerName());
                info.setSummaryFullName(story.getRemoteOwnerFullName());
                info.setSummarySourceUri(story.getRemoteOwnerSourceUri());
                if (story.getRemoteOwnerAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteOwnerAvatarMediaFile(), story.getRemoteOwnerAvatarShape(), directServe
                    ));
                }
                if (story.getSharing() != null) {
                    info.setRemoteStoryMoment(story.getSharing().getRemoteStoryMoment());
                    info.setRemoteNodeName(story.getSharing().getRemoteNodeName());
                    info.setRemotePostingId(story.getSharing().getRemotePostingId());
                }
                break;

            case REACTION_ADDED_POSITIVE:
            case REACTION_ADDED_NEGATIVE:
                info.setPostingId(story.getEntry().getId().toString());
                info.setSummaryNodeName(story.getRemoteOwnerName());
                info.setSummaryFullName(story.getRemoteOwnerFullName());
                info.setSummarySourceUri(story.getRemoteOwnerSourceUri());
                if (story.getRemoteOwnerAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteOwnerAvatarMediaFile(), story.getRemoteOwnerAvatarShape(), directServe
                    ));
                }
                break;

            case MENTION_POSTING:
            case POSTING_SUBSCRIBE_TASK_FAILED:
            case POSTING_UPDATED:
            case POSTING_REACTION_TASK_FAILED:
                info.setRemoteNodeName(story.getRemoteNodeName());
                info.setRemoteFullName(story.getRemoteFullName());
                info.setRemoteSourceUri(story.getRemoteSourceUri());
                info.setSummaryNodeName(story.getRemotePostingNodeName());
                info.setSummaryFullName(story.getRemotePostingFullName());
                info.setSummarySourceUri(story.getRemotePostingSourceUri());
                if (story.getRemotePostingAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemotePostingAvatarMediaFile(), story.getRemotePostingAvatarShape(), directServe
                    ));
                }
                info.setRemotePostingId(story.getRemotePostingId());
                break;

            case POSTING_UPDATE_TASK_FAILED:
            case BLOCKED_USER_IN_POSTING:
            case UNBLOCKED_USER_IN_POSTING:
            case VIDEO_POSTING_PUBLISHED:
                info.setRemoteNodeName(story.getRemoteNodeName());
                info.setRemoteFullName(story.getRemoteFullName());
                info.setRemoteSourceUri(story.getRemoteSourceUri());
                info.setSummaryNodeName(story.getRemoteNodeName());
                info.setSummaryFullName(story.getRemoteFullName());
                info.setSummarySourceUri(story.getRemoteSourceUri());
                if (story.getRemoteAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteAvatarMediaFile(), story.getRemoteAvatarShape(), directServe
                    ));
                }
                info.setRemotePostingId(story.getRemotePostingId());
                break;

            case SUBSCRIBER_ADDED:
            case SUBSCRIBER_DELETED:
            case POSTING_POST_TASK_FAILED:
            case FRIEND_ADDED:
            case FRIEND_DELETED:
            case FRIEND_GROUP_DELETED:
            case ASKED_TO_SUBSCRIBE:
            case ASKED_TO_FRIEND:
            case BLOCKED_USER:
            case UNBLOCKED_USER:
                info.setRemoteNodeName(story.getRemoteNodeName());
                info.setRemoteFullName(story.getRemoteFullName());
                info.setRemoteSourceUri(story.getRemoteSourceUri());
                info.setSummaryNodeName(story.getRemoteNodeName());
                info.setSummaryFullName(story.getRemoteFullName());
                info.setSummarySourceUri(story.getRemoteSourceUri());
                if (story.getRemoteAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteAvatarMediaFile(), story.getRemoteAvatarShape(), directServe
                    ));
                }
                break;

            case COMMENT_ADDED:
                info.setPostingId(story.getEntry().getId().toString());
                info.setRemoteCommentId(story.getRemoteCommentId());
                info.setSummaryNodeName(story.getRemoteOwnerName());
                info.setSummaryFullName(story.getRemoteOwnerFullName());
                info.setSummarySourceUri(story.getRemoteOwnerSourceUri());
                if (story.getRemoteOwnerAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteOwnerAvatarMediaFile(), story.getRemoteOwnerAvatarShape(), directServe
                    ));
                }
                break;

            case COMMENT_NEEDS_APPROVAL:
                info.setPostingId(story.getEntry().getParent().getId().toString());
                info.setCommentId(story.getEntry().getId().toString());
                info.setSummaryNodeName(story.getRemoteOwnerName());
                info.setSummaryFullName(story.getRemoteOwnerFullName());
                info.setSummarySourceUri(story.getRemoteOwnerSourceUri());
                if (story.getRemoteOwnerAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteOwnerAvatarMediaFile(), story.getRemoteOwnerAvatarShape(), directServe
                    ));
                }
                break;

            case MENTION_COMMENT:
            case REPLY_COMMENT:
            case COMMENT_REACTION_ADDED_POSITIVE:
            case COMMENT_REACTION_ADDED_NEGATIVE:
            case COMMENT_REACTION_TASK_FAILED:
            case REMOTE_COMMENT_ADDED:
                info.setRemoteNodeName(story.getRemoteNodeName());
                info.setRemoteFullName(story.getRemoteFullName());
                info.setRemoteSourceUri(story.getRemoteSourceUri());
                info.setSummaryNodeName(story.getRemoteOwnerName());
                info.setSummaryFullName(story.getRemoteOwnerFullName());
                info.setSummarySourceUri(story.getRemoteOwnerSourceUri());
                if (story.getRemoteOwnerAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteOwnerAvatarMediaFile(), story.getRemoteOwnerAvatarShape(), directServe
                    ));
                }
                info.setRemotePostingId(story.getRemotePostingId());
                info.setRemoteCommentId(story.getRemoteCommentId());
                break;

            case COMMENT_UPDATE_TASK_FAILED:
            case PREMODERATED_COMMENT_ACCEPTED:
            case PREMODERATED_COMMENT_REJECTED:
            case VIDEO_COMMENT_PUBLISHED:
                info.setRemoteNodeName(story.getRemoteNodeName());
                info.setSummaryNodeName(story.getRemotePostingNodeName());
                info.setSummaryFullName(story.getRemotePostingFullName());
                info.setSummarySourceUri(story.getRemotePostingSourceUri());
                if (story.getRemotePostingAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemotePostingAvatarMediaFile(), story.getRemotePostingAvatarShape(), directServe
                    ));
                }
                info.setRemotePostingId(story.getRemotePostingId());
                info.setRemoteCommentId(story.getRemoteCommentId());
                break;

            case COMMENT_POST_TASK_FAILED:
                info.setRemoteNodeName(story.getRemoteNodeName());
                info.setSummaryNodeName(story.getRemotePostingNodeName());
                info.setSummaryFullName(story.getRemotePostingFullName());
                info.setSummarySourceUri(story.getRemotePostingSourceUri());
                if (story.getRemotePostingAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemotePostingAvatarMediaFile(), story.getRemotePostingAvatarShape(), directServe
                    ));
                }
                info.setRemotePostingId(story.getRemotePostingId());
                break;

            case POSTING_MEDIA_REACTION_ADDED_POSITIVE:
            case POSTING_MEDIA_REACTION_ADDED_NEGATIVE:
                info.setRemoteNodeName(story.getRemoteNodeName());
                info.setRemoteFullName(story.getRemoteFullName());
                info.setRemoteSourceUri(story.getRemoteSourceUri());
                info.setSummaryNodeName(story.getRemoteOwnerName());
                info.setSummaryFullName(story.getRemoteOwnerFullName());
                info.setSummarySourceUri(story.getRemoteOwnerSourceUri());
                if (story.getRemoteOwnerAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteOwnerAvatarMediaFile(), story.getRemoteOwnerAvatarShape(), directServe
                    ));
                }
                info.setRemotePostingId(story.getRemoteParentPostingId());
                info.setRemoteMediaId(story.getRemoteParentMediaId());
                break;

            case COMMENT_MEDIA_REACTION_ADDED_POSITIVE:
            case COMMENT_MEDIA_REACTION_ADDED_NEGATIVE:
            case COMMENT_MEDIA_REACTION_FAILED:
                info.setRemoteNodeName(story.getRemoteNodeName());
                info.setRemoteFullName(story.getRemoteFullName());
                info.setRemoteSourceUri(story.getRemoteSourceUri());
                info.setSummaryNodeName(story.getRemoteOwnerName());
                info.setSummaryFullName(story.getRemoteOwnerFullName());
                info.setSummarySourceUri(story.getRemoteOwnerSourceUri());
                if (story.getRemoteOwnerAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteOwnerAvatarMediaFile(), story.getRemoteOwnerAvatarShape(), directServe
                    ));
                }
                info.setRemotePostingId(story.getRemoteParentPostingId());
                info.setRemoteCommentId(story.getRemoteParentCommentId());
                info.setRemoteMediaId(story.getRemoteParentMediaId());
                break;

            case POSTING_MEDIA_REACTION_FAILED:
                info.setRemoteNodeName(story.getRemoteNodeName());
                info.setRemoteFullName(story.getRemoteFullName());
                info.setRemoteSourceUri(story.getRemoteSourceUri());
                info.setSummaryNodeName(story.getRemotePostingNodeName());
                info.setSummaryFullName(story.getRemotePostingFullName());
                info.setSummarySourceUri(story.getRemotePostingSourceUri());
                if (story.getRemotePostingAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemotePostingAvatarMediaFile(), story.getRemotePostingAvatarShape(), directServe
                    ));
                }
                info.setRemotePostingId(story.getRemoteParentPostingId());
                info.setRemoteMediaId(story.getRemoteParentMediaId());
                break;

            case SHERIFF_MARKED:
            case SHERIFF_UNMARKED:
            case SHERIFF_COMPLAINT_DECIDED:
                info.setRemoteNodeName(story.getRemoteNodeName());
                info.setSummaryNodeName(story.getSummaryData().getSheriff().getSheriffName());
                if (story.getRemoteAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteAvatarMediaFile(), story.getRemoteAvatarShape(), directServe
                    ));
                }
                info.setRemotePostingId(story.getRemotePostingId());
                info.setRemoteCommentId(story.getRemoteCommentId());
                break;

            case SHERIFF_COMPLAINT_ADDED:
                info.setSummaryNodeName(story.getSummaryData().getSheriff().getSheriffName());
                if (story.getRemoteAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteAvatarMediaFile(), story.getRemoteAvatarShape(), directServe
                    ));
                }
                break;

            case DEFROSTING:
                info.setSummaryNodeName(story.getRemoteOwnerName());
                info.setSummaryFullName(story.getRemoteOwnerFullName());
                info.setSummarySourceUri(story.getRemoteOwnerSourceUri());
                if (story.getRemoteOwnerAvatarMediaFile() != null) {
                    info.setSummaryAvatar(AvatarImageUtil.build(
                        story.getRemoteOwnerAvatarMediaFile(), story.getRemoteOwnerAvatarShape(), directServe
                    ));
                }
                break;
        }

        return info;
    }

}

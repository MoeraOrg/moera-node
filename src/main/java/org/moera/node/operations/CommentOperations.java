package org.moera.node.operations;

import java.security.interfaces.ECPrivateKey;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import jakarta.inject.Inject;

import org.moera.lib.Rules;
import org.moera.lib.crypto.CryptoUtil;
import org.moera.lib.node.types.CommentText;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.principal.Principal;
import org.moera.lib.util.LogUtil;
import org.moera.node.data.Comment;
import org.moera.node.data.CommentRepository;
import org.moera.node.data.Entry;
import org.moera.node.data.EntryAttachment;
import org.moera.node.data.EntryAttachmentRepository;
import org.moera.node.data.EntryRevision;
import org.moera.node.data.EntryRevisionRepository;
import org.moera.node.data.MediaFile;
import org.moera.node.data.MediaFileOwner;
import org.moera.node.data.Posting;
import org.moera.node.data.PostingRepository;
import org.moera.node.data.RemoteMediaFile;
import org.moera.node.data.RemoteMediaFileRepository;
import org.moera.node.fingerprint.CommentFingerprintBuilder;
import org.moera.node.global.RequestContext;
import org.moera.node.global.RequestCounter;
import org.moera.node.liberin.Liberin;
import org.moera.node.liberin.LiberinManager;
import org.moera.node.liberin.model.CommentDeletedLiberin;
import org.moera.node.liberin.model.CommentUpdatedLiberin;
import org.moera.node.media.LocalRemoteMedia;
import org.moera.node.media.MediaOperations;
import org.moera.node.model.AvatarDescriptionUtil;
import org.moera.node.model.CommentTextUtil;
import org.moera.node.operations.publicpages.UpdateCommentPublicPagesJob;
import org.moera.node.task.Jobs;
import org.moera.node.text.MediaExtractor;
import org.moera.node.userlist.SheriffUserListOperations;
import org.moera.node.util.ExtendedDuration;
import org.moera.node.util.MomentFinder;
import org.moera.node.util.Transaction;
import org.moera.node.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.ObjectUtils;

@Component
public class CommentOperations {

    public static final int MAX_COMMENTS_PER_REQUEST = 200;
    public static final Duration UNSIGNED_TTL = Duration.of(15, ChronoUnit.MINUTES);

    private static final Logger log = LoggerFactory.getLogger(CommentOperations.class);

    @Inject
    private RequestCounter requestCounter;

    @Inject
    private RequestContext requestContext;

    @Inject
    private CommentRepository commentRepository;

    @Inject
    private PostingRepository postingRepository;

    @Inject
    private EntryRevisionRepository entryRevisionRepository;

    @Inject
    private EntryAttachmentRepository entryAttachmentRepository;

    @Inject
    private RemoteMediaFileRepository remoteMediaFileRepository;

    @Inject
    private MediaOperations mediaOperations;

    @Inject
    private PostingOperations postingOperations;

    @Inject
    private SheriffUserListOperations sheriffUserListOperations;

    @Inject
    private RecommendationLanguageOperations recommendationLanguageOperations;

    @Inject
    private Transaction tx;

    @Inject
    private LiberinManager liberinManager;

    @Inject
    private Jobs jobs;

    private final MomentFinder momentFinder = new MomentFinder();

    public Comment newComment(Posting posting, CommentText commentText, Comment repliedTo, String idempotencyKey) {
        Comment comment = new Comment();
        comment.setId(UUID.randomUUID());
        comment.setNodeId(requestContext.nodeId());
        comment.setOwnerName(commentText.getOwnerName());
        comment.setOwnerFullName(commentText.getOwnerFullName());
        comment.setOwnerSourceUri(commentText.getOwnerSourceUri());
        comment.setOwnerGender(commentText.getOwnerGender());
        if (commentText.getOwnerAvatar() != null) {
            MediaFile ownerAvatarMediaFile = AvatarDescriptionUtil.getMediaFile(commentText.getOwnerAvatar());
            if (ownerAvatarMediaFile != null) {
                comment.setOwnerAvatarMediaFile(ownerAvatarMediaFile);
            }
            if (commentText.getOwnerAvatar().getShape() != null) {
                comment.setOwnerAvatarShape(commentText.getOwnerAvatar().getShape());
            }
        }
        if (Rules.ANONYMOUS_NODE_NAME.equals(commentText.getOwnerName())) {
            comment.setClientId(requestContext.getSessionId());
        }
        comment.setPosting(posting);
        comment.setIdempotencyKey(idempotencyKey);
        if (repliedTo != null) {
            comment.setRepliedTo(repliedTo);
            comment.setRepliedToRevision(repliedTo.getCurrentRevision());
            comment.setRepliedToName(repliedTo.getOwnerName());
            comment.setRepliedToFullName(repliedTo.getOwnerFullName());
            comment.setRepliedToSourceUri(repliedTo.getOwnerSourceUri());
            comment.setRepliedToGender(repliedTo.getOwnerGender());
            if (repliedTo.getOwnerAvatarMediaFile() != null) {
                comment.setRepliedToAvatarMediaFile(repliedTo.getOwnerAvatarMediaFile());
                comment.setRepliedToAvatarShape(repliedTo.getOwnerAvatarShape());
            }
            comment.setRepliedToHeading(repliedTo.getCurrentRevision().getHeading());
            comment.setRepliedToDigest(repliedTo.getCurrentRevision().getDigest());
        }

        comment.setParentViewPrincipal(orUnset(posting.getChildOperations().getView()));
        comment.setParentEditPrincipal(orUnset(posting.getChildOperations().getEdit()));
        comment.setParentDeletePrincipal(orUnset(posting.getChildOperations().getDelete()));
        comment.setParentViewExternalSourcePrincipal(
            orUnset(posting.getChildOperations().getViewExternalSource())
        );
        comment.setParentViewReactionsPrincipal(orUnset(posting.getChildOperations().getViewReactions()));
        comment.setParentViewNegativeReactionsPrincipal(
            orUnset(posting.getChildOperations().getViewNegativeReactions())
        );
        comment.setParentViewReactionTotalsPrincipal(orUnset(posting.getChildOperations().getViewReactionTotals()));
        comment.setParentViewNegativeReactionTotalsPrincipal(
            orUnset(posting.getChildOperations().getViewNegativeReactionTotals())
        );
        comment.setParentViewReactionRatiosPrincipal(orUnset(posting.getChildOperations().getViewReactionRatios()));
        comment.setParentViewNegativeReactionRatiosPrincipal(
            orUnset(posting.getChildOperations().getViewNegativeReactionRatios())
        );
        comment.setParentAddReactionPrincipal(orUnset(posting.getChildOperations().getAddReaction()));
        comment.setParentAddNegativeReactionPrincipal(orUnset(posting.getChildOperations().getAddNegativeReaction()));
        comment.setParentOverrideReactionPrincipal(orUnset(posting.getChildOperations().getOverrideReaction()));

        comment.setParentRejectedReactionsPositive(posting.getRejectedReactionsPositive());
        comment.setParentRejectedReactionsNegative(posting.getRejectedReactionsNegative());

        CommentTextUtil.toEntry(commentText, comment);
        comment.setMoment(
            momentFinder.find(
                moment -> commentRepository.countMoments(posting.getId(), moment) == 0,
                Util.now()
            )
        );

        sheriffUserListOperations.sheriffListReference(comment);

        log.debug(
            "Total comments for posting {} = {} + 1: new comment {}",
            LogUtil.format(posting.getId()),
            LogUtil.format(posting.getTotalChildren()),
            LogUtil.format(comment.getId())
        );
        posting.setTotalChildren(posting.getTotalChildren() + 1);

        return commentRepository.save(comment);
    }

    private Principal orUnset(Principal principal) {
        return principal != null ? principal : Principal.UNSET;
    }

    public void premoderate(Posting posting, Comment comment) {
        if (
            comment.getParentViewPrincipal().equals(Principal.UNSET)
            && !requestContext.isPrincipal(posting.getTrustCommentE(), Scope.ADD_COMMENT)
        ) {
            comment.setParentViewPrincipal(Principal.PRIVATE);
            comment.setPremoderating(true);
        }
    }

    public EntryUpdateResult<Comment> createOrUpdateComment(
        Entry posting,
        Comment comment,
        EntryRevision revision,
        List<LocalRemoteMedia> media,
        Predicate<EntryRevision> isNothingChanged,
        Consumer<EntryRevision> revisionUpdater,
        Consumer<Entry> mediaEntryUpdater
    ) {
        List<MediaFileOwner> affectedMedia = media.stream()
            .map(LocalRemoteMedia::mediaFileOwner)
            .filter(Objects::nonNull)
            .collect(Collectors.toList());
        EntryRevision latest = comment.getCurrentRevision();
        Scope scope = latest == null ? Scope.ADD_COMMENT : Scope.UPDATE_COMMENT;
        if (latest != null) {
            if (isNothingChanged != null && isNothingChanged.test(latest)) {
                comment = commentRepository.saveAndFlush(comment);
                updateRelatedObjects(comment, Collections.emptyList(), scope);
                return new EntryUpdateResult<>(
                    comment,
                    MediaPostingIds.load(
                        postingRepository,
                        comment.getId(),
                        latest.getAttachments()
                    )
                );
            }
            if (latest.getSignature() == null) {
                latest.getAttachments().stream()
                    .map(EntryAttachment::getMediaFileOwner)
                    .forEach(affectedMedia::add);
                comment.removeRevision(latest);
                comment.setTotalRevisions(comment.getTotalRevisions() - 1);
                comment.setCurrentRevision(null);
                entryRevisionRepository.delete(latest);
            }
        }

        EntryRevision current = newCommentRevision(comment, revision);
        current.setParent(posting.getCurrentRevision());
        if (revisionUpdater != null) {
            revisionUpdater.accept(current);
        }
        comment = commentRepository.saveAndFlush(comment);

        var mediaPostingIds = new MediaPostingIds(comment.getId());
        if (!media.isEmpty()) {
            Set<String> embedded = MediaExtractor.extractMediaFileIds(new Body(current.getBody()));
            List<RemoteMediaFile> remoteMedia = latest != null
                ? latest.getAttachments().stream()
                    .map(EntryAttachment::getRemoteMediaFile)
                    .filter(Objects::nonNull)
                    .toList()
                : Collections.emptyList();
            int ordinal = 0;
            for (LocalRemoteMedia lrm : media) {
                EntryAttachment attachment = new EntryAttachment(current, lrm.mediaFileOwner(), ordinal++);
                if (lrm.remoteMediaFile() != null) {
                    var existing = remoteMedia.stream()
                        .filter(rmf ->
                            Objects.equals(rmf.getNodeName(), lrm.remoteMediaFile().getNodeName())
                            && Objects.equals(rmf.getMediaId(), lrm.remoteMediaFile().getMediaId())
                        )
                        .findFirst()
                        .orElse(null);
                    if (existing != null) {
                        existing.setTitle(lrm.remoteMediaFile().getTitle());
                        attachment.setRemoteMediaFile(existing);
                    } else {
                        attachment.setRemoteMediaFile(remoteMediaFileRepository.save(lrm.remoteMediaFile()));
                    }
                }
                attachment.setEmbedded(embedded.contains(lrm.hash()));
                attachment = entryAttachmentRepository.save(attachment);
                current.addAttachment(attachment);

                var savedLrm = new LocalRemoteMedia(
                    attachment.getMediaFileOwner(), attachment.getRemoteMediaFile(), lrm.mediaLease()
                );
                Posting mediaPosting = savedLrm.postingByParentMediaEntry(comment);
                if (mediaPosting == null) {
                    mediaPosting = postingOperations.newPosting(savedLrm, comment);
                }
                if (mediaEntryUpdater != null) {
                    mediaEntryUpdater.accept(mediaPosting);
                }
                mediaPostingIds.add(mediaPosting);
            }
        }

        comment.setEditedAt(Util.now());
        signIfOwnedOrAnonymous(comment);

        updateRelatedObjects(comment, affectedMedia, scope);
        startDownloadingRemoteMedia(comment, media);

        return new EntryUpdateResult<>(comment, mediaPostingIds);
    }

    private EntryRevision newCommentRevision(Comment comment, EntryRevision template) {
        EntryRevision revision;

        if (template == null) {
            revision = newRevision(comment, null);
            comment.setTotalRevisions(1);
        } else {
            revision = newRevision(comment, template);
            if (comment.getCurrentRevision() != null && comment.getCurrentRevision().getDeletedAt() == null) {
                comment.getCurrentRevision().setDeletedAt(Util.now());
            }
            comment.setTotalRevisions(comment.getTotalRevisions() + 1);
        }
        comment.setCurrentRevision(revision);

        return revision;
    }

    private EntryRevision newRevision(Comment comment, EntryRevision template) {
        EntryRevision revision = new EntryRevision();
        revision.setId(UUID.randomUUID());
        revision.setEntry(comment);
        revision = entryRevisionRepository.save(revision);
        comment.addRevision(revision);

        if (template != null) {
            revision.setBodyPreview(template.getBodyPreview());
            revision.setSaneBodyPreview(template.getSaneBodyPreview());
            revision.setBodySrc(template.getBodySrc());
            revision.setBodySrcFormat(template.getBodySrcFormat());
            revision.setBody(template.getBody());
            revision.setSaneBody(template.getSaneBody());
            revision.setHeading(template.getHeading());
        }

        return revision;
    }

    private void signIfOwnedOrAnonymous(Comment comment) {
        EntryRevision current = comment.getCurrentRevision();

        if (current.getSignature() == null) {
            boolean owned = comment.getOwnerName().equals(requestContext.nodeName());
            boolean anonymous = comment.getOwnerName().equals(Rules.ANONYMOUS_NODE_NAME);
            if (owned || anonymous) {
                byte[] fingerprint = CommentFingerprintBuilder.build(comment);
                current.setDigest(CryptoUtil.digest(fingerprint));
                current.setSignature(CryptoUtil.sign(fingerprint, getSigningKey(anonymous)));
                current.setSignatureVersion(CommentFingerprintBuilder.LATEST_VERSION);
            } else {
                current.setDeadline(Timestamp.from(Instant.now().plus(UNSIGNED_TTL)));
            }
        }
    }

    private void updateRelatedObjects(
        Comment comment,
        Collection<MediaFileOwner> affectedMedia,
        Scope scope
    ) {
        mediaOperations.updatePermissions(comment);
        mediaOperations.deleteObsoleteMediaPostings(affectedMedia);

        if (
            comment.getPosting().getViewCompound().isPublic()
            && comment.getPosting().getViewCommentsCompound().isPublic()
            && comment.getViewCompound().isPublic()
        ) {
            jobs.runAfterCommit(
                UpdateCommentPublicPagesJob.class,
                new UpdateCommentPublicPagesJob.Parameters(comment.getPosting().getId(), comment.getMoment()),
                requestContext.nodeId()
            );
        }

        EntryRevision revision = comment.getCurrentRevision();
        if (revision != null && (requestContext.isOwner() || requestContext.isAdmin(scope))) {
            recommendationLanguageOperations.scan(comment.getNodeId(), revision.getBody());
        }
    }

    private void startDownloadingRemoteMedia(Comment comment, List<LocalRemoteMedia> media) {
        if (comment.getCurrentRevision().getSignature() == null || ObjectUtils.isEmpty(media)) {
            return;
        }
        boolean hasMediaToDownload = media.stream().anyMatch(m ->
            m.mediaFileOwner() == null && m.remoteMediaFile() != null
        );
        if (!hasMediaToDownload) {
            return;
        }

        jobs.runAfterCommit(
            DownloadEntryAttachmentsJob.class,
            new DownloadEntryAttachmentsJob.Parameters(comment.getPosting().getId(), comment.getId()),
            requestContext.nodeId()
        );
    }

    private ECPrivateKey getSigningKey(boolean anonymous) {
        return anonymous
            ? CryptoUtil.rawToPrivateKey(Rules.ANONYMOUS_NODE_PRIVATE_KEY)
            : (ECPrivateKey) requestContext.getOptions().getPrivateKey("profile.signing-key");
    }

    public void deleteComment(Comment comment) {
        comment.setDeletedAt(Util.now());
        ExtendedDuration postingTtl = requestContext.getOptions().getDuration("comment.deleted.lifetime");
        if (!postingTtl.isNever()) {
            comment.setDeadline(Timestamp.from(Instant.now().plus(postingTtl.getDuration())));
        }
        comment.getCurrentRevision().setDeletedAt(Util.now());
        if (comment.getPosting().getTotalChildren() > 0) {
            log.debug(
                "Total comments for posting {} = {} - 1: deleted comment {}",
                LogUtil.format(comment.getPosting().getId()),
                LogUtil.format(comment.getPosting().getTotalChildren()),
                LogUtil.format(comment.getId())
            );
            comment.getPosting().setTotalChildren(comment.getPosting().getTotalChildren() - 1);
        } else {
            log.debug(
                "Total comments for posting {} = 0 before deleting comment {}",
                LogUtil.format(comment.getPosting().getId()),
                LogUtil.format(comment.getId())
            );
        }

        postingOperations.deletePostings(
            mediaOperations.updatePermissionsAndFindObsoletePostings(List.of(comment.getId()))
        );
    }

    @Scheduled(fixedDelayString = "PT15M")
    public void purgeExpired() {
        try (var ignored = requestCounter.allot()) {
            log.info("Purging expired unsigned comments");

            List<Liberin> liberins = new ArrayList<>();

            tx.executeWrite(() -> {
                try {
                    List<Comment> comments = commentRepository.findExpiredUnsigned(Util.now());
                    comments.addAll(commentRepository.findExpired(Util.now()));
                    for (Comment comment : comments) {
                        EntryRevision latest = comment.getCurrentRevision();
                        Entry posting = comment.getPosting();
                        if (comment.getDeletedAt() != null || comment.getTotalRevisions() <= 1) {
                            if (comment.getDeletedAt() == null) {
                                log.debug(
                                    "Total comments for posting {} = {} - 1: purging expired unsigned comment {}",
                                    LogUtil.format(posting.getId()),
                                    LogUtil.format(posting.getTotalChildren()),
                                    LogUtil.format(comment.getId())
                                );
                                posting.setTotalChildren(posting.getTotalChildren() - 1);
                            }
                            commentRepository.delete(comment);

                            liberins.add(new CommentDeletedLiberin(
                                comment, comment.getDeletedAt() == null ? latest : null
                            ).withNodeId(posting.getNodeId()));
                        } else {
                            EntryRevision revision = comment.getRevisions().stream()
                                .min(Comparator.comparing(EntryRevision::getCreatedAt))
                                .orElse(null);
                            if (revision != null) { // always
                                EntryRevision previousSigned = comment.resolvePreviousRevision(null, latest);
                                revision.setDeletedAt(null);
                                entryRevisionRepository.delete(comment.getCurrentRevision());
                                comment.setCurrentRevision(revision);
                                comment.setTotalRevisions(comment.getTotalRevisions() - 1);

                                liberins.add(
                                    new CommentUpdatedLiberin(
                                        comment, previousSigned, comment.getViewE(), comment.isPremoderating()
                                    ).withNodeId(posting.getNodeId())
                                );
                            }
                        }
                    }
                } catch (Exception e) {
                    log.error("Error purging", e);
                }
            });

            liberins.forEach(liberinManager::send);
        }
    }

    @Scheduled(fixedDelayString = "PT1H")
    public void purgeExpiredClientIds() {
        try (var ignored = requestCounter.allot()) {
            Timestamp before = Timestamp.from(Instant.now().minus(3, ChronoUnit.HOURS));
            tx.executeWrite(() -> commentRepository.resetClientId(before));
        }
    }

}

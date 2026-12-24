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
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;

import org.moera.lib.crypto.CryptoUtil;
import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.PostingText;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.SourceFormat;
import org.moera.lib.node.types.StoryAttributes;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.principal.Principal;
import org.moera.lib.util.LogUtil;
import org.moera.node.data.Entry;
import org.moera.node.data.EntryAttachment;
import org.moera.node.data.EntryAttachmentRepository;
import org.moera.node.data.EntryRevision;
import org.moera.node.data.EntryRevisionRepository;
import org.moera.node.data.Feed;
import org.moera.node.data.LinkedEntryRepository;
import org.moera.node.data.MediaFileOwner;
import org.moera.node.data.Posting;
import org.moera.node.data.PostingRepository;
import org.moera.node.data.RemoteMediaFile;
import org.moera.node.data.RemoteMediaFileRepository;
import org.moera.node.domain.Domains;
import org.moera.node.fingerprint.PostingFingerprintBuilder;
import org.moera.node.global.RequestCounter;
import org.moera.node.global.UniversalContext;
import org.moera.node.liberin.model.PostingDeletedLiberin;
import org.moera.node.liberin.model.PostingHeadingUpdatedLiberin;
import org.moera.node.liberin.model.PostingMediaTextUpdatedLiberin;
import org.moera.node.liberin.model.PostingRecommendationUpdatedLiberin;
import org.moera.node.liberin.model.PostingUpdatedLiberin;
import org.moera.node.media.LocalRemoteMedia;
import org.moera.node.media.MediaOperations;
import org.moera.node.model.PostingTextUtil;
import org.moera.node.operations.publicpages.UpdateTimelinePublicPagesJob;
import org.moera.node.task.Jobs;
import org.moera.node.text.MediaExtractor;
import org.moera.node.util.ExtendedDuration;
import org.moera.node.util.Transaction;
import org.moera.node.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class PostingOperations {

    public static final int MAX_POSTINGS_PER_REQUEST = 200;
    private static final int UNLINKED_BATCH_SIZE = 100;
    private static final Duration UNSIGNED_TTL = Duration.of(15, ChronoUnit.MINUTES);

    private static final Logger log = LoggerFactory.getLogger(PostingOperations.class);

    @Inject
    private RequestCounter requestCounter;

    @Inject
    private UniversalContext universalContext;

    @Inject
    private Domains domains;

    @Inject
    private PostingRepository postingRepository;

    @Inject
    private EntryRevisionRepository entryRevisionRepository;

    @Inject
    private EntryAttachmentRepository entryAttachmentRepository;

    @Inject
    private LinkedEntryRepository linkedEntryRepository;

    @Inject
    private RemoteMediaFileRepository remoteMediaFileRepository;

    @Inject
    private MediaOperations mediaOperations;

    @Inject
    private StoryOperations storyOperations;

    @Inject
    private LinkedEntryOperations linkedEntryOperations;

    @Inject
    private RecommendationLanguageOperations recommendationLanguageOperations;

    @Inject
    private Jobs jobs;

    @Inject
    private Transaction tx;

    @Inject
    @PersistenceContext
    private EntityManager entityManager;

    private Posting buildNewPosting(String ownerName) {
        Posting posting = new Posting();
        posting.setId(UUID.randomUUID());
        posting.setNodeId(universalContext.nodeId());
        if (ownerName == null) {
            posting.setOwnerName(universalContext.nodeName());
            posting.setOwnerFullName(universalContext.fullName());
            posting.setOwnerSourceUri(universalContext.sourceUri());
            posting.setOwnerGender(universalContext.gender());
            if (universalContext.getAvatar() != null) {
                posting.setOwnerAvatarMediaFile(universalContext.getAvatar().getMediaFile());
                posting.setOwnerAvatarShape(universalContext.getAvatar().getShape());
            }
        } else {
            posting.setOwnerName(ownerName);
        }
        return posting;
    }

    public Posting newPosting(PostingText postingText, String idempotencyKey) {
        Posting posting = buildNewPosting(null);
        PostingTextUtil.toEntry(postingText, posting);
        posting.setIdempotencyKey(idempotencyKey);
        return postingRepository.save(posting);
    }

    public Posting newPosting(LocalRemoteMedia media, Entry parentMediaEntry) {
        Posting posting = postingRepository.save(buildNewPosting(parentMediaEntry.getOwnerName()));
        posting.setParentMediaEntry(parentMediaEntry);
        if (media.mediaFileOwner() != null) {
            media.mediaFileOwner().addPosting(posting);
        }
        if (media.remoteMediaFile() != null) {
            media.remoteMediaFile().addPosting(posting);
        }
        mediaOperations.updateMediaPostingPermissions(posting);

        EntryRevision revision = newRevision(posting, null);
        revision.setBodySrc(Body.EMPTY);
        revision.setBodySrcFormat(SourceFormat.MARKDOWN);
        revision.setBody(Body.EMPTY);
        revision.setSaneBody(null);
        revision.setBodyFormat(BodyFormat.MESSAGE.getValue());
        revision.setBodyPreview(Body.EMPTY);
        revision.setSaneBodyPreview(null);

        signIfOwned(posting);

        return posting;
    }

    public EntryUpdateResult<Posting> createOrUpdatePosting(
        Posting posting,
        EntryRevision revision,
        List<LocalRemoteMedia> media,
        List<StoryAttributes> publications,
        Predicate<EntryRevision> isNothingChanged,
        Consumer<EntryRevision> revisionUpdater,
        Consumer<Entry> mediaEntryUpdater
    ) {
        EntryRevision latest = posting.getCurrentRevision();
        Scope scope;
        if (
            posting.getDeletedAt() != null
            || latest != null && revision != null && !latest.getId().equals(revision.getId())
        ) {
            scope = Scope.DELETE_OWN_CONTENT;
            posting.setDeletedAt(null);
            posting.setDeadline(null);
        } else {
            scope = latest == null ? Scope.ADD_POST : Scope.UPDATE_POST;
        }

        if (!posting.isOriginal()) {
            posting = postingRepository.saveAndFlush(posting);
            updateRelatedObjects(posting, Collections.emptyList(), scope);
            return new EntryUpdateResult<>(
                posting,
                MediaPostingIds.load(
                    postingRepository,
                    posting.getId(),
                    posting.getCurrentRevision().getAttachments()
                )
            );
        }

        List<MediaFileOwner> affectedMedia = media.stream()
            .map(LocalRemoteMedia::mediaFileOwner)
            .filter(Objects::nonNull)
            .collect(Collectors.toList());
        if (latest != null) {
            if (isNothingChanged != null && isNothingChanged.test(latest)) {
                posting = postingRepository.saveAndFlush(posting);
                updateRelatedObjects(posting, Collections.emptyList(), scope);
                return new EntryUpdateResult<>(
                    posting,
                    MediaPostingIds.load(
                        postingRepository,
                        posting.getId(),
                        latest.getAttachments()
                    )
                );
            }
            if (latest.getSignature() == null) {
                latest.getAttachments().stream()
                    .map(EntryAttachment::getMediaFileOwner)
                    .forEach(affectedMedia::add);
                posting.removeRevision(latest);
                posting.setTotalRevisions(posting.getTotalRevisions() - 1);
                posting.setCurrentRevision(null);
                entryRevisionRepository.delete(latest);
            }
        }

        EntryRevision current = newRevision(posting, revision);
        if (revisionUpdater != null) {
            revisionUpdater.accept(current);
        }
        linkedEntryOperations.create(current);

        var mediaPostingIds = new MediaPostingIds(posting.getId());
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
                var attachment = new EntryAttachment(current, lrm.mediaFileOwner(), ordinal++);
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
                Posting mediaPosting = savedLrm.postingByParentMediaEntry(posting);
                if (mediaPosting == null) {
                    mediaPosting = newPosting(savedLrm, posting);
                }
                if (mediaEntryUpdater != null) {
                    mediaEntryUpdater.accept(mediaPosting);
                }
                mediaPostingIds.add(mediaPosting);
            }
        }

        posting.setEditedAt(Util.now());
        posting = postingRepository.saveAndFlush(posting);
        signIfOwned(posting);

        storyOperations.publish(posting, publications);

        updateRelatedObjects(posting, affectedMedia, scope);

        return new EntryUpdateResult<>(posting, mediaPostingIds);
    }

    public PostingUpdatedLiberin buildUpdatedLiberin(Posting posting, EntryRevision latest, Principal latestView) {
        // When signing an unsigned edit, compare notifications with the last signed text without loading history.
        EntryRevision current = posting.getCurrentRevision();
        if (latest != null && latest.getSignature() == null && current.getSignature() != null) {
            latest = entryRevisionRepository.findPreviousSigned(posting.getId(), current.getId()).orElse(null);
        }
        return new PostingUpdatedLiberin(posting, latest, latestView);
    }

    private void signIfOwned(Posting posting) {
        EntryRevision current = posting.getCurrentRevision();

        if (current.getSignature() == null) {
            if (posting.getOwnerName().equals(universalContext.nodeName())) {
                byte[] fingerprint = PostingFingerprintBuilder.build(posting, current);
                current.setDigest(CryptoUtil.digest(fingerprint));
                current.setSignature(CryptoUtil.sign(fingerprint, getSigningKey()));
                current.setSignatureVersion(PostingFingerprintBuilder.LATEST_VERSION);
            } else {
                current.setDeadline(Timestamp.from(Instant.now().plus(UNSIGNED_TTL)));
            }
        }
    }

    private void updateRelatedObjects(
        Posting posting,
        Collection<MediaFileOwner> affectedMedia,
        Scope scope
    ) {
        mediaOperations.updatePermissions(posting);
        mediaOperations.deleteObsoleteMediaPostings(affectedMedia);

        if (posting.getViewCompound().isPublic()) {
            var timelineStories = posting.getStories(Feed.TIMELINE);
            for (var story : timelineStories) {
                jobs.runAfterCommit(
                    UpdateTimelinePublicPagesJob.class,
                    new UpdateTimelinePublicPagesJob.Parameters(story.getMoment()),
                    universalContext.nodeId()
                );
            }
        }

        EntryRevision revision = posting.getCurrentRevision();
        if (revision != null && (universalContext.isOwner() || universalContext.isAdmin(scope))) {
            recommendationLanguageOperations.scan(posting.getNodeId(), revision.getBody());
        }
    }

    private ECPrivateKey getSigningKey() {
        return (ECPrivateKey) universalContext.getOptions().getPrivateKey("profile.signing-key");
    }

    private EntryRevision newRevision(Posting posting, EntryRevision template) {
        EntryRevision revision = new EntryRevision();
        revision.setId(UUID.randomUUID());
        revision.setEntry(posting);
        revision = entryRevisionRepository.save(revision);

        posting.addRevision(revision);

        if (template == null) {
            posting.setTotalRevisions(1);
        } else {
            revision.setBodyPreview(template.getBodyPreview());
            revision.setSaneBodyPreview(template.getSaneBodyPreview());
            revision.setBodySrc(template.getBodySrc());
            revision.setBodySrcFormat(template.getBodySrcFormat());
            revision.setBody(template.getBody());
            revision.setSaneBody(template.getSaneBody());
            revision.setHeading(template.getHeading());
            revision.setDescription(template.getDescription());

            if (posting.getCurrentRevision() != null && posting.getCurrentRevision().getDeletedAt() == null) {
                posting.getCurrentRevision().setDeletedAt(Util.now());
            }
            posting.setTotalRevisions(posting.getTotalRevisions() + 1);
        }

        posting.setCurrentRevision(revision);

        return revision;
    }

    private void markDeleted(Posting posting) {
        posting.setDeletedAt(Util.now());
        ExtendedDuration postingTtl = universalContext.getOptions().getDuration("posting.deleted.lifetime");
        if (!postingTtl.isNever()) {
            posting.setDeadline(Timestamp.from(Instant.now().plus(postingTtl.getDuration())));
        }

        if (posting.getCurrentRevision() != null) {
            posting.getCurrentRevision().setDeletedAt(Util.now());
        }
    }

    public void deletePosting(Posting posting) {
        markDeleted(posting);
        posting = postingRepository.save(posting);
        if (posting.getParentMediaEntry() == null) {
            deletePostings(mediaOperations.updatePermissionsAndFindObsoletePostings(List.of(posting.getId())));
        }
    }

    public void deletePostings(Collection<Posting> postings) {
        Set<UUID> deletedIds = new HashSet<>();
        List<Posting> deleted = new ArrayList<>();
        for (Posting posting : postings) {
            if (posting == null || posting.getDeletedAt() != null || !deletedIds.add(posting.getId())) {
                continue;
            }
            deletePosting(posting);
            deleted.add(posting);
        }
        if (!deleted.isEmpty()) {
            storyOperations.unpublish(deletedIds);
            deleted.forEach(this::sendPostingDeleted);
        }
    }

    private void sendPostingDeleted(Posting posting) {
        universalContext.send(new PostingDeletedLiberin(posting, posting.getCurrentRevision()));
    }

    public void deletePickedPosting(Posting posting) {
        // Wait for any concurrent save to commit before checking feed membership.
        entityManager.lock(posting, LockModeType.PESSIMISTIC_WRITE);
        EntryRevision latest = posting.getCurrentRevision();
        if (
            universalContext.getOptions().getBool("posting.picked.hide-on-delete")
            || storyOperations.isInSaved(posting)
            || universalContext.getOptions().getBool("posting.referenced.hide-on-delete")
                && linkedEntryRepository.countByLinkedEntryId(posting.getId()) > 0
        ) {
            Principal latestView = posting.getViewE();
            posting.setViewPrincipal(Principal.ADMIN);
            posting.setEditedAt(Util.now());
            posting.setReceiverDeletedAt(Util.now());

            universalContext.send(new PostingUpdatedLiberin(posting, latest, latestView));
        } else {
            deletePosting(posting);
            storyOperations.unpublish(posting.getId());

            universalContext.send(new PostingDeletedLiberin(posting, latest));
        }
    }

    public void updatePickedMediaText(
        UUID postingId, String mediaNodeName, String mediaId, String title, String text
    ) {
        MediaFileOwner mediaFileOwner = postingRepository
            .findAttachedMediaByRemoteId(universalContext.nodeId(), postingId, mediaNodeName, mediaId)
            .orElse(null);
        if (mediaFileOwner == null) {
            return;
        }
        if (title != null) {
            mediaFileOwner.setTitle(title.isEmpty() ? null : title);
        }
        if (text != null) {
            mediaFileOwner.getMediaFile().setRecognizedText(text.isEmpty() ? null : text);
            mediaFileOwner.getMediaFile().setRecognizeAt(Util.now());
        }
        entryRevisionRepository.clearAttachmentsCacheByMedia(mediaFileOwner.getId());
        universalContext.send(
            new PostingMediaTextUpdatedLiberin(postingId, mediaFileOwner.getId(), title, text)
        );
    }

    public void updatePickedHeading(UUID postingId, String receiverRevisionId, String heading, String description) {
        EntryRevision revision = entryRevisionRepository
            .findByEntryIdAndReceiverId(universalContext.nodeId(), postingId, receiverRevisionId)
            .orElse(null);
        if (revision == null) {
            return;
        }
        revision.setHeading(heading);
        revision.setDescription(description);
        universalContext.send(
            new PostingHeadingUpdatedLiberin(postingId, revision.getId(), heading, description)
        );
    }

    public void unsetRecommended(Posting posting) {
        if (posting.isRecommended()) {
            posting.setRecommended(false);
            universalContext.send(new PostingRecommendationUpdatedLiberin(posting.getId()));
        }
    }

    @Scheduled(fixedDelayString = "PT1H")
    public void purgeUnlinked() {
        try (var ignored = requestCounter.allot()) {
            log.info("Purging unlinked postings");

            for (String domainName : domains.getAllDomainNames()) {
                UUID nodeId = domains.getDomainNodeId(domainName);
                universalContext.associate(nodeId);
                UUID cursor = null;
                do {
                    UUID afterId = cursor;
                    cursor = tx.executeWrite(() -> purgeUnlinkedBatch(nodeId, afterId));
                } while (cursor != null);
            }
        }
    }

    private UUID purgeUnlinkedBatch(UUID nodeId, UUID afterId) {
        List<UUID> ids = postingRepository.findUnlinkedIdsForUpdate(nodeId, afterId, UNLINKED_BATCH_SIZE);
        if (ids.isEmpty()) {
            return null;
        }
        // A reference may have been committed while the candidate query was waiting for a posting lock.
        List<Posting> postings = postingRepository.findUnlinkedWithRevision(nodeId, ids);
        if (!postings.isEmpty()) {
            for (Posting posting : postings) {
                log.info("Deleting unlinked posting {}", posting.getId());
                markDeleted(posting);
            }
            postingRepository.flush();
            List<UUID> deletedIds = postings.stream().map(Posting::getId).toList();
            deletePostings(mediaOperations.updatePermissionsAndFindObsoletePostings(deletedIds));
            postings.forEach(this::sendPostingDeleted);
        }
        return ids.size() == UNLINKED_BATCH_SIZE ? ids.getLast() : null;
    }

    @Scheduled(fixedDelayString = "PT15M")
    public void purgeExpired() {
        try (var ignored = requestCounter.allot()) {
            log.info("Purging expired unsigned postings");

            tx.executeWrite(() -> {
                List<Posting> postings = postingRepository.findExpiredUnsigned(Util.now());
                for (Posting posting : postings) {
                    universalContext.associate(posting.getNodeId());
                    EntryRevision latest = posting.getCurrentRevision();
                    if (posting.getDeletedAt() != null || posting.getTotalRevisions() <= 1) {
                        log.debug("Purging expired unsigned posting {}", LogUtil.format(posting.getId()));
                        storyOperations.unpublish(posting.getId());
                        postingRepository.delete(posting);

                        universalContext.send(new PostingDeletedLiberin(posting, latest));
                    } else {
                        EntryRevision revision = posting.getRevisions().stream()
                            .min(Comparator.comparing(EntryRevision::getCreatedAt))
                            .orElse(null);
                        if (revision != null) { // always
                            EntryRevision previousSigned = posting.resolvePreviousRevision(null, latest);
                            revision.setDeletedAt(null);
                            entryRevisionRepository.delete(posting.getCurrentRevision());
                            posting.setCurrentRevision(revision);
                            posting.setTotalRevisions(posting.getTotalRevisions() - 1);

                            universalContext.send(new PostingUpdatedLiberin(posting, previousSigned, posting.getViewE()));
                        }
                    }
                }
            });
        }
    }

}

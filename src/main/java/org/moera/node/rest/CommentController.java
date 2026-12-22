package org.moera.node.rest;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import jakarta.transaction.Transactional;

import com.querydsl.core.BooleanBuilder;
import com.querydsl.core.types.Order;
import com.querydsl.core.types.OrderSpecifier;
import com.querydsl.core.types.Predicate;
import com.querydsl.core.types.dsl.SimplePath;
import com.querydsl.jpa.impl.JPAQueryFactory;
import org.moera.lib.Rules;
import org.moera.lib.crypto.CryptoUtil;
import org.moera.lib.node.types.BlockedOperation;
import org.moera.lib.node.types.CommentCreated;
import org.moera.lib.node.types.CommentInfo;
import org.moera.lib.node.types.CommentMassAttributes;
import org.moera.lib.node.types.CommentText;
import org.moera.lib.node.types.CommentTotalInfo;
import org.moera.lib.node.types.CommentsSliceInfo;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.Result;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.SourceFormat;
import org.moera.lib.node.types.principal.Principal;
import org.moera.lib.node.types.validate.ValidationUtil;
import org.moera.lib.util.LogUtil;
import org.moera.node.api.naming.NamingCache;
import org.moera.node.api.node.IdempotencyKey;
import org.moera.node.auth.AuthenticationException;
import org.moera.node.auth.IncorrectSignatureException;
import org.moera.node.auth.UserBlockedException;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.data.Comment;
import org.moera.node.data.CommentRepository;
import org.moera.node.data.Entry;
import org.moera.node.data.EntryAttachmentRepository;
import org.moera.node.data.EntryRevision;
import org.moera.node.data.Posting;
import org.moera.node.data.PostingRepository;
import org.moera.node.data.QComment;
import org.moera.node.data.QEntryRevision;
import org.moera.node.data.Reaction;
import org.moera.node.data.ReactionRepository;
import org.moera.node.data.Story;
import org.moera.node.data.StoryRepository;
import org.moera.node.fingerprint.CommentFingerprintBuilder;
import org.moera.node.friends.FriendCache;
import org.moera.node.global.ApiController;
import org.moera.node.global.NoCache;
import org.moera.node.global.NoClientId;
import org.moera.node.global.RequestContext;
import org.moera.node.liberin.model.CommentAddedLiberin;
import org.moera.node.liberin.model.CommentDeletedLiberin;
import org.moera.node.liberin.model.CommentUpdatedLiberin;
import org.moera.node.media.LocalRemoteMedia;
import org.moera.node.media.MediaManager;
import org.moera.node.media.MediaOperations;
import org.moera.node.model.ClientReactionInfoUtil;
import org.moera.node.model.CommentCreatedUtil;
import org.moera.node.model.CommentInfoUtil;
import org.moera.node.model.CommentMassAttributesUtil;
import org.moera.node.model.CommentTextUtil;
import org.moera.node.model.CommentTotalInfoUtil;
import org.moera.node.model.ObjectNotFoundFailure;
import org.moera.node.model.PostingInfoUtil;
import org.moera.node.operations.BlockedUserOperations;
import org.moera.node.operations.CommentOperations;
import org.moera.node.operations.EntryOperations;
import org.moera.node.operations.FavorOperations;
import org.moera.node.data.FavorType;
import org.moera.node.operations.FeedOperations;
import org.moera.node.operations.MediaAttachmentsProvider;
import org.moera.node.operations.MediaPostingIds;
import org.moera.node.operations.OperationsValidator;
import org.moera.node.text.TextConverter;
import org.moera.node.userlist.SheriffUserListOperations;
import org.moera.node.util.SafeInteger;
import org.moera.node.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.ObjectUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

@ApiController
@RequestMapping("/moera/api/postings/{postingId}/comments")
@NoCache
public class CommentController {

    private static final Logger log = LoggerFactory.getLogger(CommentController.class);

    private static final Duration CREATED_AT_MARGIN = Duration.ofMinutes(10);
    private static final int MASS_UPDATE_PAGE_SIZE = 100;

    @Inject
    private DirectServeOperations directServeOperations;

    @Inject
    private RequestContext requestContext;

    @Inject
    private PostingRepository postingRepository;

    @Inject
    private CommentRepository commentRepository;

    @Inject
    private ReactionRepository reactionRepository;

    @Inject
    private EntryAttachmentRepository entryAttachmentRepository;

    @Inject
    private StoryRepository storyRepository;

    @Inject
    private NamingCache namingCache;

    @Inject
    private FriendCache friendCache;

    @Inject
    private CommentOperations commentOperations;

    @Inject
    private EntryOperations entryOperations;

    @Inject
    private FavorOperations favorOperations;

    @Inject
    private MediaOperations mediaOperations;

    @Inject
    private BlockedUserOperations blockedUserOperations;

    @Inject
    private FeedOperations feedOperations;

    @Inject
    private SheriffUserListOperations sheriffUserListOperations;

    @Inject
    private TextConverter textConverter;

    @Inject
    private MediaManager mediaManager;

    @Inject
    @PersistenceContext
    private EntityManager entityManager;

    private int getMaxCommentSize() {
        return Math.min(
            requestContext.getOptions().getInt("comment.max-size"),
            requestContext.getOptions().getInt("comment.max-size.soft")
        );
    }

    @PostMapping
    @Transactional
    public ResponseEntity<CommentCreated> post(
        @PathVariable String postingId,
        @RequestBody CommentText commentText,
        @RequestHeader HttpHeaders headers
    ) {
        log.info(
            "POST /postings/{postingId}/comments (postingId = {}, bodySrc = {}, bodySrcFormat = {})",
            LogUtil.format(postingId),
            LogUtil.format(commentText.getBodySrc(), 64),
            LogUtil.format(SourceFormat.toValue(commentText.getBodySrcFormat()))
        );

        String idempotencyKey = IdempotencyKey.parse(headers);
        commentText.validate();

        UUID postingUuid = Util.uuid(postingId).orElseThrow(() -> new ObjectNotFoundFailure("posting.not-found"));
        Posting posting = postingRepository.findFullByNodeIdAndId(requestContext.nodeId(), postingUuid)
            .orElseThrow(() -> new ObjectNotFoundFailure("posting.not-found"));
        ValidationUtil.notNull(posting.getCurrentRevision().getSignature(), "posting.not-signed");
        Comment repliedTo = null;
        if (commentText.getRepliedToId() != null) {
            UUID repliedToId = Util.uuid(commentText.getRepliedToId())
                .orElseThrow(() -> new ObjectNotFoundFailure("comment.replied-to-id.not-found"));
            repliedTo = commentRepository.findFullByNodeIdAndId(requestContext.nodeId(), repliedToId).orElse(null);
            if (repliedTo == null || !repliedTo.getPosting().getId().equals(posting.getId())) {
                throw new ObjectNotFoundFailure("comment.replied-to-id.not-found");
            }
        }
        byte[] repliedToDigest = repliedTo != null ? repliedTo.getCurrentRevision().getDigest() : null;
        byte[] digest = validateCommentText(
            posting, null, commentText, commentText.getOwnerName(), repliedToDigest
        );
        // permission checks only AFTER this point
        if (!requestContext.isPrincipal(posting.getViewE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("posting.not-found");
        }
        if (repliedTo != null && !requestContext.isPrincipal(repliedTo.getViewE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("comment.replied-to-id.not-found");
        }
        if (!requestContext.isPrincipal(posting.getViewCommentsE(), Scope.VIEW_CONTENT)) {
            throw new AuthenticationException();
        }
        if (!requestContext.isPrincipal(posting.getAddCommentE(), Scope.ADD_COMMENT)) {
            throw new AuthenticationException();
        }
        if (blockedUserOperations.isBlocked(BlockedOperation.COMMENT, postingUuid)) {
            throw new UserBlockedException();
        }
        if (idempotencyKey != null) {
            var existing = entryOperations.lockAndFindCreation(commentText.getOwnerName(), postingUuid, idempotencyKey);
            if (existing.isPresent()) {
                return replayComment(posting, existing.get());
            }
        }
        mediaOperations.validateAvatar(commentText.getOwnerAvatar());
        List<LocalRemoteMedia> media = mediaOperations.validateAttachments(
            commentText.getMedia(),
            null,
            requestContext.isAdmin(Scope.VIEW_CONTENT)
        );

        Comment comment = commentOperations.newComment(posting, commentText, repliedTo, idempotencyKey);
        commentOperations.premoderate(posting, comment);
        var updatedComment = commentOperations.createOrUpdateComment(
            posting,
            comment,
            null,
            media,
            null,
            revision ->
                CommentTextUtil.toEntryRevision(
                    commentText, revision, digest, textConverter, media, !requestContext.isAdmin(Scope.ADD_COMMENT)
                ),
            entry -> CommentTextUtil.toEntry(commentText, entry)
        );
        comment = updatedComment.entry();

        if (comment.getCurrentRevision().getSignature() != null) {
            if (comment.getOwnerName().equals(requestContext.nodeName())) {
                favorOperations.asyncAddFavor(comment.getRepliedToName(), FavorType.REPLY_TO_COMMENT);
            }
        }

        requestContext.send(new CommentAddedLiberin(posting, comment));
        requestContext.visitPosting(posting.getId());

        return commentResponse(
            posting,
            comment,
            MediaAttachmentsProvider.relations(directServeOperations, updatedComment.mediaPostingIds()),
            HttpStatus.CREATED
        );
    }

    private ResponseEntity<CommentCreated> replayComment(Posting posting, UUID commentId) {
        // The parent was loaded before the lock and may still have the previous count and permissions.
        entityManager.refresh(posting);
        if (
            posting.getDeletedAt() != null
            || !requestContext.isPrincipal(posting.getViewE(), Scope.VIEW_CONTENT)
            || !requestContext.isPrincipal(posting.getViewCommentsE(), Scope.VIEW_CONTENT)
        ) {
            throw new ObjectNotFoundFailure("posting.not-found");
        }

        Comment comment = commentRepository.findFullByNodeIdAndId(requestContext.nodeId(), commentId)
            .orElseThrow(() -> new ObjectNotFoundFailure("comment.not-found"));

        boolean ownAnonymous = Rules.ANONYMOUS_NODE_NAME.equals(comment.getOwnerName())
            && comment.getViewCompound().isPrivate()
            && requestContext.getClientName(Scope.VIEW_CONTENT) == null
            && comment.getClientId() != null && comment.getClientId().equals(requestContext.getSessionId());
        if (!ownAnonymous && !requestContext.isPrincipal(comment.getViewE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("comment.not-found");
        }

        return commentResponse(
            posting,
            comment,
            MediaAttachmentsProvider.database(entryAttachmentRepository, directServeOperations),
            HttpStatus.OK
        );
    }

    private ResponseEntity<CommentCreated> commentResponse(
        Posting posting, Comment comment, MediaAttachmentsProvider attachments, HttpStatus status
    ) {
        var blockedOperations = blockedUserOperations.findBlockedOperations(posting.getId());
        return ResponseEntity
            .status(status)
            .location(URI.create("/postings/" + posting.getId() + "/comments/" + comment.getId()))
            .body(CommentCreatedUtil.build(
                comment,
                posting.getTotalChildren(),
                attachments,
                requestContext,
                blockedOperations,
                requestContext.getOptions(),
                directServeOperations
            ));
    }

    @PutMapping("/{commentId}")
    @Transactional
    public CommentInfo put(
        @PathVariable String postingId, @PathVariable String commentId, @RequestBody CommentText commentText
    ) {
        log.info(
            "PUT /postings/{postingId}/comments/{commentId}"
                + " (postingId = {}, commentId = {}, bodySrc = {}, bodySrcFormat = {})",
            LogUtil.format(postingId),
            LogUtil.format(commentId),
            LogUtil.format(commentText.getBodySrc(), 64),
            LogUtil.format(SourceFormat.toValue(commentText.getBodySrcFormat()))
        );

        commentText.validate();

        UUID postingUuid = Util.uuid(postingId).orElseThrow(() -> new ObjectNotFoundFailure("posting.not-found"));
        UUID commentUuid = Util.uuid(commentId).orElseThrow(() -> new ObjectNotFoundFailure("comment.not-found"));
        Comment comment = commentRepository.findFullByNodeIdAndId(requestContext.nodeId(), commentUuid)
            .orElseThrow(() -> new ObjectNotFoundFailure("comment.not-found"));
        EntryRevision latest = comment.getCurrentRevision();
        Principal latestView = comment.getViewE();
        boolean latestPremoderating = comment.isPremoderating();
        if (!comment.getPosting().getId().equals(postingUuid)) {
            throw new ObjectNotFoundFailure("comment.wrong-posting");
        }
        byte[] repliedToDigest = comment.getRepliedTo() != null
            ? comment.getRepliedTo().getCurrentRevision().getDigest()
            : null;
        byte[] digest = validateCommentText(
            comment.getPosting(), comment, commentText, comment.getOwnerName(), repliedToDigest
        );
        // permission checks only AFTER this point
        if (!requestContext.isPrincipal(comment.getPosting().getViewE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("posting.not-found");
        }
        if (!requestContext.isPrincipal(comment.getPosting().getViewCommentsE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("comment.not-found");
        }
        if (!requestContext.isPrincipal(comment.getViewE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("comment.not-found");
        }
        if (blockedUserOperations.isBlocked(BlockedOperation.COMMENT, postingUuid)) {
            throw new UserBlockedException();
        }
        mediaOperations.validateAvatar(commentText.getOwnerAvatar());
        List<LocalRemoteMedia> media = mediaOperations.validateAttachments(
            commentText.getMedia(),
            latest.getAttachments(),
            requestContext.isAdmin(Scope.VIEW_CONTENT)
        );

        MediaPostingIds mediaPostingIds;
        entityManager.lock(comment, LockModeType.PESSIMISTIC_WRITE);
        if (requestContext.isPrincipal(comment.getEditE(), Scope.UPDATE_COMMENT)) {
            CommentTextUtil.toEntry(commentText, comment);
            var updatedComment = commentOperations.createOrUpdateComment(
                comment.getPosting(),
                comment,
                comment.getCurrentRevision(),
                media,
                revision -> CommentTextUtil.sameAsRevision(commentText, revision),
                revision ->
                    CommentTextUtil.toEntryRevision(
                        commentText, revision, digest, textConverter, media, !requestContext.isAdmin(Scope.ADD_COMMENT)
                    ),
                entry -> CommentTextUtil.toEntry(commentText, entry)
            );
            comment = updatedComment.entry();
            mediaPostingIds = updatedComment.mediaPostingIds();
        } else {
            // senior, but not owner
            CommentTextUtil.toEntrySenior(commentText, comment);
            mediaPostingIds = MediaPostingIds.load(
                postingRepository, comment.getId(), comment.getCurrentRevision().getAttachments()
            );
        }

        requestContext.send(new CommentUpdatedLiberin(comment, latest, latestView, latestPremoderating));

        return withBlockings(
            withSeniorReaction(
                withClientReaction(
                    CommentInfoUtil.build(
                        comment,
                        MediaAttachmentsProvider.relations(directServeOperations, mediaPostingIds),
                        requestContext,
                        requestContext.getOptions(),
                        directServeOperations
                    )
                ),
                comment.getPosting().getOwnerName()
            )
        );
    }

    private byte[] validateCommentText(
        Entry posting,
        Comment comment,
        CommentText commentText,
        String ownerName,
        byte[] repliedToDigest
    ) {
        normalizeBodySource(comment, commentText);
        byte[] digest = null;
        boolean isSenior;
        if (Rules.ANONYMOUS_NODE_NAME.equals(ownerName) && comment == null) {
            // permission checks only AFTER this point
            isSenior = false;
            commentText.setOwnerAvatar(null); // make anonymous comments visually distinct
            commentText.setSignature(null);
            commentText.setSignatureVersion(null);
            ValidationUtil.assertion(hasBodyTextOrMedia(commentText), "comment.body-src.blank");
            ValidationUtil.assertion(
                commentText.getBodySrc().getEncoded().length() <= getMaxCommentSize(),
                "comment.body-src.wrong-size"
            );
        } else if (commentText.getSignature() == null) {
            // permission checks only AFTER this point
            Scope scope = comment == null ? Scope.ADD_COMMENT : Scope.UPDATE_COMMENT;
            String clientName = requestContext.getClientName(scope);
            isSenior = requestContext.isPrincipal(posting.getOverrideCommentE(), Scope.DELETE_OTHERS_CONTENT);
            boolean valid = false;
            if (!ObjectUtils.isEmpty(ownerName)) {
                valid = ownerName.equals(clientName)
                        || ownerName.equals(requestContext.nodeName()) && requestContext.isAdmin(scope);
            } else {
                if (!ObjectUtils.isEmpty(clientName)) {
                    commentText.setOwnerName(clientName);
                    valid = true;
                } else if (requestContext.isAdmin(scope)) {
                    commentText.setOwnerName(requestContext.nodeName());
                    valid = true;
                }
            }
            valid = valid && (requestContext.isAdmin(scope) || commentText.getExternalSourceUri() == null);
            if (!valid) {
                // posting owner may change seniorOperations or senior rejected reactions
                if (comment == null || !isSenior) {
                    throw new AuthenticationException();
                }
            }

            ValidationUtil.assertion(comment != null || hasBodyTextOrMedia(commentText), "comment.body-src.blank");
            if (commentText.getBodySrc() != null) {
                ValidationUtil.maxSize(
                    commentText.getBodySrc().getEncoded(),
                    getMaxCommentSize(),
                    "comment.body-src.wrong-size"
                );
            }
        } else {
            byte[] signingKey = namingCache.get(ownerName).signingKey();
            byte[] fingerprint = CommentFingerprintBuilder.build(
                commentText.getSignatureVersion(),
                commentText,
                mediaManager::getTrustedPrivateMediaDigest,
                posting.getCurrentRevision().getDigest(),
                repliedToDigest
            );
            if (!CryptoUtil.verifySignature(fingerprint, commentText.getSignature(), signingKey)) {
                throw new IncorrectSignatureException();
            }
            requestContext.authenticatedWithSignature(commentText.getOwnerName());
            // permission checks only AFTER this point
            digest = CryptoUtil.digest(fingerprint);
            isSenior = requestContext.isPrincipal(posting.getOverrideCommentE(), Scope.DELETE_OTHERS_CONTENT);

            ValidationUtil.assertion(
                commentText.getBody() != null || !ObjectUtils.isEmpty(commentText.getMedia()),
                "comment.body.blank"
            );
            ValidationUtil.assertion(
                commentText.getBody().getEncoded().length() <= getMaxCommentSize(),
                "comment.body.wrong-size"
            );
            ValidationUtil.notNull(commentText.getBodyFormat(), "comment.body-format.missing");
            ValidationUtil.notNull(commentText.getCreatedAt(), "comment.created-at.missing");
            ValidationUtil.assertion(
                Duration.between(Instant.ofEpochSecond(commentText.getCreatedAt()), Instant.now())
                    .abs()
                    .compareTo(CREATED_AT_MARGIN) <= 0,
                "comment.created-at.out-of-range"
            );
        }
        OperationsValidator.validateOperations(
            commentText.getOperations(),
            false,
            "comment.operations.wrong-principal"
        );
        if (!isSenior) {
            if (commentText.getSeniorOperations() != null && !commentText.getSeniorOperations().isEmpty()) {
                throw new AuthenticationException();
            }
            if (
                commentText.getSeniorRejectedReactions() != null
                && (
                    !ObjectUtils.isEmpty(commentText.getSeniorRejectedReactions().getPositive())
                    || !ObjectUtils.isEmpty(commentText.getSeniorRejectedReactions().getNegative())
                )
            ) {
                throw new AuthenticationException();
            }
        }
        OperationsValidator.validateOperations(
            commentText.getSeniorOperations(),
            true,
            "comment.senior-operations.wrong-principal"
        );
        OperationsValidator.validateOperations(
            true,
            commentText.getReactionOperations(),
            false,
            "comment.reaction-operations.wrong-principal"
        );

        return digest;
    }

    private static void normalizeBodySource(Comment comment, CommentText commentText) {
        if (comment == null) {
            ValidationUtil.notNull(commentText.getBodySrc(), "comment.body-src.blank");
        }
        if (
            commentText.getSignature() == null
            && commentText.getBodySrcFormat() != SourceFormat.APPLICATION
            && commentText.getBodySrc() != null
            && commentText.getBodySrc().getText() == null
        ) {
            commentText.getBodySrc().setText("");
        }
    }

    private static boolean hasBodyTextOrMedia(CommentText commentText) {
        return commentText.getBodySrcFormat() == SourceFormat.APPLICATION
            || !ObjectUtils.isEmpty(commentText.getBodySrc().getText())
            || !ObjectUtils.isEmpty(commentText.getMedia());
    }

    @PutMapping
    @Transactional
    @NoClientId
    public Result putAll(@PathVariable String postingId, @RequestBody CommentMassAttributes commentMassAttributes) {
        log.info("PUT /postings/{postingId}/comments (postingId = {})", LogUtil.format(postingId));

        UUID postingUuid = Util.uuid(postingId).orElseThrow(() -> new ObjectNotFoundFailure("posting.not-found"));
        Posting posting = postingRepository.findByNodeIdAndId(requestContext.nodeId(), postingUuid)
                .orElseThrow(() -> new ObjectNotFoundFailure("posting.not-found"));
        if (!requestContext.isPrincipal(posting.getViewE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("posting.not-found");
        }
        if (!requestContext.isPrincipal(posting.getOverrideCommentE(), Scope.DELETE_OTHERS_CONTENT)) {
            throw new AuthenticationException();
        }
        if (blockedUserOperations.isBlocked(BlockedOperation.COMMENT, postingUuid)) {
            throw new UserBlockedException();
        }
        OperationsValidator.validateOperations(
            commentMassAttributes.getSeniorOperations(),
            true,
            "comment.senior-operations.wrong-principal"
        );

        Page<Comment> page;
        int n = 0;
        do {
            // TODO despite pagination, objects and liberins may still take a lot of memory
            // It is possible to perform the update in a single query, making a backup of the previous state
            // Then, use the backup to generate liberins
            page = commentRepository.findByNodeIdAndParentId(
                requestContext.nodeId(), postingUuid, PageRequest.of(n++, MASS_UPDATE_PAGE_SIZE)
            );
            for (Comment comment : page.getContent()) {
                if (!CommentMassAttributesUtil.sameAsEntry(commentMassAttributes, comment)) {
                    Principal latestView = comment.getViewE();
                    boolean latestPremoderating = comment.isPremoderating();
                    CommentMassAttributesUtil.toEntry(commentMassAttributes, comment);
                    requestContext.send(
                        new CommentUpdatedLiberin(
                            comment, comment.getCurrentRevision(), latestView, latestPremoderating
                        )
                    );
                }
            }
            commentRepository.flush();
        } while (!page.isLast());

        return Result.OK;
    }

    @GetMapping
    @Transactional
    public CommentsSliceInfo getAll(
        @PathVariable String postingId,
        @RequestParam(required = false) Long before,
        @RequestParam(required = false) Long after,
        @RequestParam(required = false) Integer limit
    ) {
        log.info(
            "GET /postings/{postingId}/comments (postingId = {}, before = {}, after = {}, limit = {})",
            LogUtil.format(postingId), LogUtil.format(before), LogUtil.format(after), LogUtil.format(limit)
        );

        UUID postingUuid = Util.uuid(postingId).orElseThrow(() -> new ObjectNotFoundFailure("posting.not-found"));
        Posting posting = postingRepository.findByNodeIdAndId(requestContext.nodeId(), postingUuid)
            .orElseThrow(() -> new ObjectNotFoundFailure("posting.not-found"));
        List<Story> stories = requestContext.isPossibleSheriff()
            ? storyRepository.findByEntryId(requestContext.nodeId(), posting.getId())
            : Collections.emptyList();
        if (
            !requestContext.isPrincipal(posting.getViewE(), Scope.VIEW_CONTENT)
            && !feedOperations.isSheriffAllowed(stories, posting.getViewE())
        ) {
            throw new ObjectNotFoundFailure("posting.not-found");
        }
        if (
            !requestContext.isPrincipal(posting.getViewCommentsE(), Scope.VIEW_CONTENT)
            && !feedOperations.isSheriffAllowed(stories, posting.getViewCommentsE())
        ) {
            CommentsSliceInfo sliceInfo = new CommentsSliceInfo();
            sliceInfo.setBefore(SafeInteger.MAX_VALUE);
            sliceInfo.setAfter(SafeInteger.MIN_VALUE);
            sliceInfo.setComments(Collections.emptyList());
            return sliceInfo;
        }
        ValidationUtil.assertion(before == null || after == null, "comments.before-after-exclusive");

        limit = limit != null && limit <= CommentOperations.MAX_COMMENTS_PER_REQUEST
            ? limit
            : CommentOperations.MAX_COMMENTS_PER_REQUEST;
        ValidationUtil.assertion(limit >= 0, "limit.invalid");

        boolean sheriff = feedOperations.isSheriff(stories);

        CommentsSliceInfo sliceInfo;
        if (after == null) {
            before = before != null ? before : SafeInteger.MAX_VALUE;
            sliceInfo = getCommentsBefore(posting, before, limit, sheriff);
        } else {
            sliceInfo = getCommentsAfter(posting, after, limit, sheriff);
        }
        calcSliceTotals(sliceInfo, posting);

        return sliceInfo;
    }

    private CommentsSliceInfo getCommentsBefore(Posting posting, long before, int limit, boolean sheriff) {
        CommentsSliceInfo sliceInfo = new CommentsSliceInfo();
        sliceInfo.setBefore(before);
        long sliceBefore = before;
        do {
            List<Long> slice = findSlice(
                requestContext.nodeId(),
                posting.getId(),
                SafeInteger.MIN_VALUE,
                sliceBefore,
                limit + 1,
                Sort.Direction.DESC,
                sheriff
            );
            if (slice.size() < limit + 1) {
                sliceInfo.setAfter(SafeInteger.MIN_VALUE);
            } else {
                sliceInfo.setAfter(slice.get(limit));
            }
            fillSlice(sliceInfo, posting, limit, sheriff);
            sliceBefore = sliceInfo.getAfter();
        } while (sliceBefore > SafeInteger.MIN_VALUE && sliceInfo.getComments().size() < limit / 2);
        return sliceInfo;
    }

    private CommentsSliceInfo getCommentsAfter(Posting posting, long after, int limit, boolean sheriff) {
        CommentsSliceInfo sliceInfo = new CommentsSliceInfo();
        sliceInfo.setAfter(after);
        long sliceAfter = after;
        do {
            List<Long> slice = findSlice(
                requestContext.nodeId(),
                posting.getId(),
                sliceAfter,
                SafeInteger.MAX_VALUE,
                limit + 1,
                Sort.Direction.ASC,
                sheriff
            );
            if (slice.size() < limit + 1) {
                sliceInfo.setBefore(SafeInteger.MAX_VALUE);
            } else {
                sliceInfo.setBefore(slice.get(limit - 1));
            }
            fillSlice(sliceInfo, posting, limit, sheriff);
            sliceAfter = sliceInfo.getBefore();
        } while (sliceAfter < SafeInteger.MAX_VALUE && sliceInfo.getComments().size() < limit / 2);
        return sliceInfo;
    }

    private Predicate commentFilter(UUID nodeId, UUID parentId, long afterMoment, long beforeMoment, boolean sheriff) {
        QComment comment = QComment.comment;
        BooleanBuilder where = new BooleanBuilder();
        where
            .and(comment.nodeId.eq(nodeId))
            .and(comment.parent.id.eq(parentId))
            .and(comment.moment.gt(afterMoment))
            .and(comment.moment.loe(beforeMoment))
            .and(comment.deletedAt.isNull());
        if (!requestContext.isAdmin(Scope.VIEW_CONTENT)) {
            BooleanBuilder visibility = new BooleanBuilder();
            visibility.or(visibilityFilter(comment, comment.parentViewPrincipal, sheriff));
            BooleanBuilder expr = new BooleanBuilder();
            expr.and(comment.parentViewPrincipal.eq(Principal.UNSET));
            expr.and(visibilityFilter(comment, comment.viewPrincipal, sheriff));
            visibility.or(expr);
            where.and(visibility);
        }
        return where;
    }

    private Predicate visibilityFilter(QComment comment, SimplePath<Principal> viewPrincipal, boolean sheriff) {
        BooleanBuilder visibility = new BooleanBuilder();
        visibility.or(viewPrincipal.eq(Principal.PUBLIC));
        String clientName = requestContext.getClientName(Scope.VIEW_CONTENT);
        if (!ObjectUtils.isEmpty(clientName)) {
            visibility.or(viewPrincipal.eq(Principal.SIGNED));
            BooleanBuilder secret = new BooleanBuilder();
            secret.and(viewPrincipal.eq(Principal.SECRET));
            secret.and(comment.parent.ownerName.eq(clientName));
            visibility.or(secret);
            BooleanBuilder priv = new BooleanBuilder();
            priv.and(viewPrincipal.eq(Principal.PRIVATE));
            priv.and(comment.ownerName.eq(clientName));
            visibility.or(priv);
        } else if (requestContext.getSessionId() != null) {
            BooleanBuilder priv = new BooleanBuilder();
            priv.and(viewPrincipal.eq(Principal.PRIVATE));
            priv.and(comment.ownerName.eq(Rules.ANONYMOUS_NODE_NAME));
            priv.and(comment.clientId.eq(requestContext.getSessionId()));
            visibility.or(priv);
        }
        if (requestContext.isSubscribedToClient(Scope.VIEW_CONTENT) || sheriff) {
            visibility.or(viewPrincipal.eq(Principal.SUBSCRIBED));
        }
        String[] friendGroups = sheriff
            ? friendCache.getNodeGroupIds()
            : requestContext.getFriendGroups(Scope.VIEW_CONTENT);
        if (friendGroups != null) {
            for (String friendGroupName : friendGroups) {
                visibility.or(viewPrincipal.eq(Principal.ofFriendGroup(friendGroupName)));
            }
        }
        return visibility;
    }

    private List<Long> findSlice(
        UUID nodeId,
        UUID parentId,
        long afterMoment,
        long beforeMoment,
        int limit,
        Sort.Direction direction,
        boolean sheriff
    ) {
        QComment comment = QComment.comment;
        return new JPAQueryFactory(entityManager)
            .select(comment.moment)
            .from(comment)
            .where(commentFilter(nodeId, parentId, afterMoment, beforeMoment, sheriff))
            .orderBy(new OrderSpecifier<>(direction.isAscending() ? Order.ASC : Order.DESC, comment.moment))
            .limit(limit + 1)
            .fetch();
    }

    private void fillSlice(CommentsSliceInfo sliceInfo, Posting posting, int limit, boolean sheriff) {
        QComment comment = QComment.comment;
        QEntryRevision currentRevision = QEntryRevision.entryRevision;
        var foundComments = new JPAQueryFactory(entityManager)
            .selectFrom(comment)
            .leftJoin(comment.currentRevision, currentRevision).fetchJoin()
            .leftJoin(comment.ownerAvatarMediaFile).fetchJoin()
            .leftJoin(comment.reactionTotals).fetchJoin()
            .distinct()
            .where(commentFilter(
                requestContext.nodeId(), posting.getId(), sliceInfo.getAfter(), sliceInfo.getBefore(), sheriff
            ))
            .fetch();
        var mediaAttachments = entryOperations.prepareMediaAttachments(
            foundComments.stream().map(Comment::getCurrentRevision).toList()
        );
        List<CommentInfo> comments = foundComments.stream()
            .map(c -> CommentInfoUtil.build(
                c, mediaAttachments, requestContext, requestContext.getOptions(), directServeOperations
            ))
            .sorted(Comparator.comparing(CommentInfo::getMoment))
            .collect(Collectors.toList());

        if (comments.size() > limit) {
            comments.remove(limit);
        }

        Map<String, CommentInfo> commentMap = comments.stream()
            .filter(Objects::nonNull)
            .collect(Collectors.toMap(CommentInfo::getId, Function.identity(), (p1, p2) -> p1));
        String clientName = !requestContext.isOwner()
            ? requestContext.getClientName(Scope.IDENTIFY)
            : requestContext.nodeName();
        boolean viewContent = !requestContext.isOwner()
            ? requestContext.hasClientScope(Scope.VIEW_CONTENT)
            : requestContext.isAdmin(Scope.VIEW_CONTENT);
        if (!ObjectUtils.isEmpty(clientName)) {
            reactionRepository
                .findByCommentsInRangeAndOwner(
                    requestContext.nodeId(), posting.getId(), sliceInfo.getAfter(), sliceInfo.getBefore(), clientName
                )
                .stream()
                .filter(r -> r.getViewE().isPublic() || viewContent)
                .map(ClientReactionInfoUtil::build)
                .filter(r -> commentMap.containsKey(ClientReactionInfoUtil.getEntryId(r)))
                .forEach(r -> commentMap.get(ClientReactionInfoUtil.getEntryId(r)).setClientReaction(r));
        }
        reactionRepository
            .findByCommentsInRangeAndOwner(requestContext.nodeId(), posting.getId(),
                sliceInfo.getAfter(), sliceInfo.getBefore(), posting.getOwnerName()
            )
            .stream()
            .filter(r -> requestContext.isPrincipal(r.getViewE(), Scope.VIEW_CONTENT))
            .map(ClientReactionInfoUtil::build)
            .filter(r -> commentMap.containsKey(ClientReactionInfoUtil.getEntryId(r)))
            .forEach(r -> commentMap.get(ClientReactionInfoUtil.getEntryId(r)).setSeniorReaction(r));

        var blockedOperations = blockedUserOperations.findBlockedOperations(posting.getId());
        comments.forEach(c -> CommentInfoUtil.putBlockedOperations(c, blockedOperations));

        sheriffUserListOperations.fillSheriffListMarks(posting, comments);

        sliceInfo.setComments(comments);
    }

    private void calcSliceTotals(CommentsSliceInfo sliceInfo, Posting posting) {
        sliceInfo.setTotal(posting.getTotalChildren());
        if (sliceInfo.getAfter() <= SafeInteger.MIN_VALUE) {
            sliceInfo.setTotalInPast(0);
            sliceInfo.setTotalInFuture(posting.getTotalChildren() - sliceInfo.getComments().size());
        } else if (sliceInfo.getBefore() >= SafeInteger.MAX_VALUE) {
            sliceInfo.setTotalInFuture(0);
            sliceInfo.setTotalInPast(posting.getTotalChildren() - sliceInfo.getComments().size());
        } else {
            int totalInFuture = commentRepository.countInRange(
                requestContext.nodeId(), posting.getId(), sliceInfo.getBefore(), SafeInteger.MAX_VALUE
            );
            sliceInfo.setTotalInFuture(totalInFuture);
            sliceInfo.setTotalInPast(posting.getTotalChildren() - totalInFuture - sliceInfo.getComments().size());
        }
    }

    @GetMapping("/{commentId}")
    @Transactional
    public CommentInfo get(
        @PathVariable String postingId,
        @PathVariable String commentId,
        @RequestParam(required = false) String include
    ) {
        log.info(
            "GET /postings/{postingId}/comments/{commentId}, (postingId = {}, commentId = {}, include = {})",
            LogUtil.format(postingId), LogUtil.format(commentId), LogUtil.format(include)
        );

        Set<String> includeSet = Util.setParam(include);

        UUID postingUuid = Util.uuid(postingId).orElseThrow(() -> new ObjectNotFoundFailure("posting.not-found"));
        UUID commentUuid = Util.uuid(commentId).orElseThrow(() -> new ObjectNotFoundFailure("comment.not-found"));
        Comment comment = commentRepository.findFullByNodeIdAndId(requestContext.nodeId(), commentUuid)
            .orElseThrow(() -> new ObjectNotFoundFailure("comment.not-found"));
        Entry posting = comment.getPosting();
        List<Story> stories = requestContext.isPossibleSheriff()
            ? storyRepository.findByEntryId(requestContext.nodeId(), posting.getId())
            : Collections.emptyList();
        if (
            !requestContext.isPrincipal(comment.getViewE(), Scope.VIEW_CONTENT)
            && !feedOperations.isSheriffAllowed(stories, comment.getViewE())
        ) {
            throw new ObjectNotFoundFailure("comment.not-found");
        }
        if (
            !requestContext.isPrincipal(posting.getViewE(), Scope.VIEW_CONTENT)
            && !feedOperations.isSheriffAllowed(stories, posting.getViewE())
        ) {
            throw new ObjectNotFoundFailure("posting.not-found");
        }
        if (
            !requestContext.isPrincipal(posting.getViewCommentsE(), Scope.VIEW_CONTENT)
            && !feedOperations.isSheriffAllowed(stories, posting.getViewCommentsE())
        ) {
            throw new ObjectNotFoundFailure("comment.not-found");
        }
        if (!posting.getId().equals(postingUuid)) {
            throw new ObjectNotFoundFailure("comment.wrong-posting");
        }

        return withSheriffUserListMarks(withBlockings(withSeniorReaction(
            withClientReaction(
                CommentInfoUtil.build(
                    comment,
                    entryOperations,
                    includeSet.contains("source"),
                    requestContext,
                    requestContext.getOptions(),
                    directServeOperations
                )
            ),
            posting.getOwnerName()
        )), posting);
    }

    @DeleteMapping("/{commentId}")
    @Transactional
    public CommentTotalInfo delete(@PathVariable String postingId, @PathVariable String commentId) {
        log.info(
            "DELETE /postings/{postingId}/comments/{commentId} (postingId = {}, commentId = {})",
            LogUtil.format(postingId), LogUtil.format(commentId)
        );

        UUID postingUuid = Util.uuid(postingId).orElseThrow(() -> new ObjectNotFoundFailure("posting.not-found"));
        UUID commentUuid = Util.uuid(commentId).orElseThrow(() -> new ObjectNotFoundFailure("comment.not-found"));
        Comment comment = commentRepository.findFullByNodeIdAndId(requestContext.nodeId(), commentUuid)
            .orElseThrow(() -> new ObjectNotFoundFailure("comment.not-found"));
        EntryRevision latest = comment.getCurrentRevision();
        if (!requestContext.isPrincipal(comment.getViewE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("comment.not-found");
        }
        if (!requestContext.isPrincipal(comment.getPosting().getViewE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("posting.not-found");
        }
        if (!requestContext.isPrincipal(comment.getPosting().getViewCommentsE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("comment.not-found");
        }
        if (!comment.getPosting().getId().equals(postingUuid)) {
            throw new ObjectNotFoundFailure("comment.wrong-posting");
        }
        Scope clientScope = requestContext.isClient(comment.getOwnerName(), Scope.IDENTIFY)
            ? Scope.DELETE_OWN_CONTENT
            : Scope.DELETE_OTHERS_CONTENT;
        Scope adminScope = Objects.equals(comment.getOwnerName(), requestContext.nodeName())
            ? Scope.DELETE_OWN_CONTENT
            : Scope.DELETE_OTHERS_CONTENT;
        if (!requestContext.isPrincipal(comment.getDeleteE(), clientScope, adminScope)) {
            throw new AuthenticationException();
        }
        if (blockedUserOperations.isBlocked(BlockedOperation.COMMENT, postingUuid)) {
            throw new UserBlockedException();
        }
        entityManager.lock(comment, LockModeType.PESSIMISTIC_WRITE);
        commentOperations.deleteComment(comment);
        if (comment.getOwnerName().equals(requestContext.nodeName())) {
            favorOperations.asyncAddFavor(comment.getRepliedToName(), FavorType.UNREPLY_TO_COMMENT);
        }

        requestContext.send(new CommentDeletedLiberin(comment, latest));

        return CommentTotalInfoUtil.build(comment.getPosting().getTotalChildren());
    }

    @GetMapping("/{commentId}/attached")
    @Transactional
    public List<PostingInfo> getAttached(@PathVariable String postingId, @PathVariable String commentId) {
        log.info(
            "GET /postings/{postingId}/comments/{commentId}/attached, (postingId = {}, commentId = {})",
            LogUtil.format(postingId), LogUtil.format(commentId)
        );

        UUID postingUuid = Util.uuid(postingId).orElseThrow(() -> new ObjectNotFoundFailure("posting.not-found"));
        UUID commentUuid = Util.uuid(commentId).orElseThrow(() -> new ObjectNotFoundFailure("comment.not-found"));
        Comment comment = commentRepository.findFullByNodeIdAndId(requestContext.nodeId(), commentUuid)
            .orElseThrow(() -> new ObjectNotFoundFailure("comment.not-found"));
        if (!requestContext.isPrincipal(comment.getViewE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("comment.not-found");
        }
        if (!requestContext.isPrincipal(comment.getPosting().getViewE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("posting.not-found");
        }
        if (!requestContext.isPrincipal(comment.getPosting().getViewCommentsE(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("comment.not-found");
        }
        if (!comment.getPosting().getId().equals(postingUuid)) {
            throw new ObjectNotFoundFailure("comment.wrong-posting");
        }
        List<Posting> attached = entryAttachmentRepository.findAttachedPostings(
            requestContext.nodeId(), comment.getCurrentRevision().getId()
        );
        return attached.stream()
            .map(p -> withBlockings(withClientReaction(
                PostingInfoUtil.build(
                    p, false, requestContext, requestContext.getOptions(), directServeOperations
                )
            )))
            .collect(Collectors.toList());
    }

    private CommentInfo withClientReaction(CommentInfo commentInfo) {
        String clientName = !requestContext.isOwner()
            ? requestContext.getClientName(Scope.IDENTIFY)
            : requestContext.nodeName();
        boolean viewContent = !requestContext.isOwner()
            ? requestContext.hasClientScope(Scope.VIEW_CONTENT)
            : requestContext.isAdmin(Scope.VIEW_CONTENT);
        if (ObjectUtils.isEmpty(clientName)) {
            return commentInfo;
        }
        Reaction reaction = reactionRepository.findByEntryIdAndOwner(UUID.fromString(commentInfo.getId()), clientName);
        if (reaction != null && (reaction.getViewE().isPublic() || viewContent)) {
            commentInfo.setClientReaction(ClientReactionInfoUtil.build(reaction));
        }
        return commentInfo;
    }

    private CommentInfo withSeniorReaction(CommentInfo commentInfo, String seniorName) {
        Reaction reaction = reactionRepository.findByEntryIdAndOwner(UUID.fromString(commentInfo.getId()), seniorName);
        if (reaction != null && requestContext.isPrincipal(reaction.getViewE(), Scope.VIEW_CONTENT)) {
            commentInfo.setSeniorReaction(ClientReactionInfoUtil.build(reaction));
        }
        return commentInfo;
    }

    private PostingInfo withClientReaction(PostingInfo postingInfo) {
        String clientName = !requestContext.isOwner()
            ? requestContext.getClientName(Scope.IDENTIFY)
            : requestContext.nodeName();
        boolean viewContent = !requestContext.isOwner()
            ? requestContext.hasClientScope(Scope.VIEW_CONTENT)
            : requestContext.isAdmin(Scope.VIEW_CONTENT);
        if (ObjectUtils.isEmpty(clientName)) {
            return postingInfo;
        }
        Reaction reaction = reactionRepository.findByEntryIdAndOwner(UUID.fromString(postingInfo.getId()), clientName);
        if (reaction != null && (reaction.getViewE().isPublic() || viewContent)) {
            postingInfo.setClientReaction(ClientReactionInfoUtil.build(reaction));
        }
        return postingInfo;
    }

    private PostingInfo withBlockings(PostingInfo postingInfo) {
        PostingInfoUtil.putBlockedOperations(
            postingInfo,
            blockedUserOperations.findBlockedOperations(UUID.fromString(postingInfo.getId()))
        );
        return postingInfo;
    }

    private CommentInfo withBlockings(CommentInfo commentInfo) {
        CommentInfoUtil.putBlockedOperations(
            commentInfo,
            blockedUserOperations.findBlockedOperations(UUID.fromString(commentInfo.getPostingId()))
        );
        return commentInfo;
    }

    private CommentInfo withSheriffUserListMarks(CommentInfo commentInfo, Entry posting) {
        sheriffUserListOperations.fillSheriffListMarks(posting, commentInfo);
        return commentInfo;
    }

}

package org.moera.node.rest;

import java.net.URI;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import org.moera.lib.node.types.DraftInfo;
import org.moera.lib.node.types.DraftText;
import org.moera.lib.node.types.DraftType;
import org.moera.lib.node.types.Result;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.SourceFormat;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.validate.ValidationUtil;
import org.moera.lib.util.LogUtil;
import org.moera.node.auth.Admin;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.data.Draft;
import org.moera.node.data.DraftRepository;
import org.moera.node.data.EntryAttachment;
import org.moera.node.data.EntryAttachmentRepository;
import org.moera.node.data.MediaFile;
import org.moera.node.data.MediaFileRepository;
import org.moera.node.data.PostingRepository;
import org.moera.node.data.RemoteMediaFile;
import org.moera.node.data.RemoteMediaFileRepository;
import org.moera.node.domain.DomainsConfiguredEvent;
import org.moera.node.global.ApiController;
import org.moera.node.global.Entitled;
import org.moera.node.global.NoCache;
import org.moera.node.global.RequestContext;
import org.moera.node.global.RequestCounter;
import org.moera.node.liberin.model.DraftAddedLiberin;
import org.moera.node.liberin.model.DraftDeletedLiberin;
import org.moera.node.liberin.model.DraftUpdatedLiberin;
import org.moera.node.media.LocalRemoteMedia;
import org.moera.node.media.MediaOperations;
import org.moera.node.model.AvatarDescriptionUtil;
import org.moera.node.model.DraftInfoUtil;
import org.moera.node.model.DraftTextUtil;
import org.moera.node.model.EntryBodies;
import org.moera.node.model.ObjectNotFoundFailure;
import org.moera.node.operations.DraftAttachmentsProvider;
import org.moera.node.operations.MediaPostingIds;
import org.moera.node.operations.PostingOperations;
import org.moera.node.text.MediaExtractor;
import org.moera.node.text.TextConverter;
import org.moera.node.util.ExtendedDuration;
import org.moera.node.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.util.ObjectUtils;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

@ApiController
@RequestMapping("/moera/api/drafts")
@NoCache
public class DraftController {

    private static final Logger log = LoggerFactory.getLogger(DraftController.class);

    @Inject
    private DirectServeOperations directServeOperations;

    @Inject
    private RequestCounter requestCounter;

    @Inject
    private RequestContext requestContext;

    @Inject
    private DraftRepository draftRepository;

    @Inject
    private PostingRepository postingRepository;

    @Inject
    private MediaFileRepository mediaFileRepository;

    @Inject
    private RemoteMediaFileRepository remoteMediaFileRepository;

    @Inject
    private EntryAttachmentRepository entryAttachmentRepository;

    @Inject
    private TextConverter textConverter;

    @Inject
    private MediaOperations mediaOperations;

    @GetMapping
    @Admin(Scope.DRAFTS)
    @Transactional
    public List<DraftInfo> getAll(
        @RequestParam DraftType draftType,
        @RequestParam String nodeName,
        @RequestParam(required = false) String postingId,
        @RequestParam(required = false) String commentId,
        @RequestParam(required = false) Integer page,
        @RequestParam(required = false) Integer limit
    ) throws MissingServletRequestParameterException {
        log.info(
            "GET /drafts (draftType = {}, nodeName = {}, postingId = {}, commentId = {}, page = {}, limit = {})",
            LogUtil.format(draftType.toString()), LogUtil.format(nodeName), LogUtil.format(postingId),
            LogUtil.format(commentId), LogUtil.format(page), LogUtil.format(limit)
        );

        if (
            (
                draftType == DraftType.POSTING_UPDATE
                || draftType == DraftType.NEW_COMMENT
                || draftType == DraftType.COMMENT_UPDATE
            )
            && ObjectUtils.isEmpty(postingId)
        ) {
            throw new MissingServletRequestParameterException("postingId", "string");
        }
        if (draftType == DraftType.COMMENT_UPDATE && ObjectUtils.isEmpty(commentId)) {
            throw new MissingServletRequestParameterException("commentId", "string");
        }

        page = page != null ? page : 0;
        ValidationUtil.assertion(page >= 0, "page.invalid");
        limit = limit != null && limit <= PostingOperations.MAX_POSTINGS_PER_REQUEST
            ? limit
            : PostingOperations.MAX_POSTINGS_PER_REQUEST;
        ValidationUtil.assertion(limit >= 0, "limit.invalid");
        Pageable pageable = PageRequest.of(page, limit, Sort.by(Sort.Direction.DESC, "createdAt"));

        List<Draft> drafts;
        switch (draftType) {
            case NEW_POSTING:
                drafts = draftRepository.findAllNewPosting(
                    requestContext.nodeId(), requestContext.nodeName(), pageable
                );
                break;

            case POSTING_UPDATE: {
                drafts = draftRepository.findPostingUpdate(
                    requestContext.nodeId(), requestContext.nodeName(), postingId, pageable
                );
                break;
            }

            case NEW_COMMENT:
                drafts = draftRepository.findAllNewComment(
                    requestContext.nodeId(), nodeName, postingId, pageable
                );
                break;

            case COMMENT_UPDATE: {
                drafts = draftRepository.findCommentUpdate(
                    requestContext.nodeId(), nodeName, postingId, commentId, pageable
                );
                break;
            }

            default:
                drafts = Collections.emptyList();
                break;
        }
        var mediaAttachments = DraftAttachmentsProvider.database(
            entryAttachmentRepository, directServeOperations, drafts
        );
        return drafts.stream()
            .map(draft -> DraftInfoUtil.build(
                draft, mediaAttachments, directServeOperations, requestContext.getOptions()
            ))
            .collect(Collectors.toList());
    }

    @PostMapping
    @Admin(Scope.DRAFTS)
    @Entitled
    @Transactional
    public ResponseEntity<DraftInfo> post(@RequestBody DraftText draftText) {
        log.info(
            "POST /drafts (draftType = {}, nodeName = {}, postingId = {}, commentId = {}, bodySrc = {},"
                + " bodySrcFormat = {})",
            LogUtil.format(draftText.getDraftType().toString()), LogUtil.format(draftText.getReceiverName()),
            LogUtil.format(draftText.getReceiverPostingId()), LogUtil.format(draftText.getReceiverCommentId()),
            LogUtil.format(draftText.getBodySrc(), 64),
            LogUtil.format(SourceFormat.toValue(draftText.getBodySrcFormat()))
        );

        draftText.validate();

        ValidationUtil.assertion(
            draftText.getDraftType() == DraftType.NEW_POSTING
                || !ObjectUtils.isEmpty(draftText.getReceiverPostingId()),
            "draft.receiver-posting-id.blank"
        );
        ValidationUtil.assertion(
            draftText.getDraftType() != DraftType.COMMENT_UPDATE
                || !ObjectUtils.isEmpty(draftText.getReceiverCommentId()),
            "draft.receiver-comment-id.blank"
        );

        List<LocalRemoteMedia> media = validate(draftText);

        Draft draft = new Draft();
        draft.setId(UUID.randomUUID());
        draft.setNodeId(requestContext.nodeId());
        draft.setReceiverName(draftText.getReceiverName());
        draft.setReceiverPostingId(draftText.getReceiverPostingId());
        draft.setReceiverCommentId(draftText.getReceiverCommentId());
        draft.setOwnerFullName(requestContext.fullName());
        draft.setOwnerSourceUri(requestContext.sourceUri());
        if (requestContext.getAvatar() != null) {
            draft.setOwnerAvatarMediaFile(requestContext.getAvatar().getMediaFile());
            draft.setOwnerAvatarShape(requestContext.getAvatar().getShape());
        }
        draft.setCreatedAt(Util.now());
        EntryBodies bodies = DraftTextUtil.toDraft(draftText, draft, textConverter, media);
        updateDeadline(draft);
        draft = draftRepository.save(draft);
        updateAttachments(draft, bodies.body(), media);

        requestContext.send(new DraftAddedLiberin(draft));

        return ResponseEntity
            .created(URI.create("/drafts/" + draft.getId()))
            .body(buildUpdatedDraftInfo(draft, bodies));
    }

    @PutMapping("/{id}")
    @Admin(Scope.DRAFTS)
    @Entitled
    @Transactional
    public DraftInfo put(@PathVariable String id, @RequestBody DraftText draftText) {
        log.info(
            "PUT /drafts/{id}, (id = {}, bodySrc = {}, bodySrcFormat = {})",
            LogUtil.format(id),
            LogUtil.format(draftText.getBodySrc(), 64),
            LogUtil.format(SourceFormat.toValue(draftText.getBodySrcFormat()))
        );

        draftText.validate();

        UUID draftId = Util.uuid(id).orElseThrow(() -> new ObjectNotFoundFailure("draft.not-found"));
        Draft draft = draftRepository.findByIdForUpdate(requestContext.nodeId(), draftId)
            .orElseThrow(() -> new ObjectNotFoundFailure("draft.not-found"));
        List<LocalRemoteMedia> media = validate(draftText);
        EntryBodies bodies = DraftTextUtil.toDraft(draftText, draft, textConverter, media);
        updateDeadline(draft);
        updateAttachments(draft, bodies.body(), media);

        requestContext.send(new DraftUpdatedLiberin(draft));

        return buildUpdatedDraftInfo(draft, bodies);
    }

    private DraftInfo buildUpdatedDraftInfo(Draft draft, EntryBodies bodies) {
        var postingIds = MediaPostingIds.load(postingRepository, null, draft.getAttachments());
        return DraftInfoUtil.build(
            draft,
            bodies,
            DraftAttachmentsProvider.relations(directServeOperations, postingIds),
            directServeOperations,
            requestContext.getOptions()
        );
    }

    private List<LocalRemoteMedia> validate(DraftText draftText) {
        ValidationUtil.assertion(
            draftText.getBodySrc() == null || draftText.getBodySrc().getEncoded().length() <= getMaxPostingSize(),
            "draft.body-src.wrong-size"
        );

        if (draftText.getOwnerAvatar() != null && draftText.getOwnerAvatar().getMediaId() != null) {
            MediaFile mediaFile = mediaFileRepository.findById(draftText.getOwnerAvatar().getMediaId()).orElse(null);
            if (mediaFile == null || !mediaFile.isExposed()) {
                throw new ObjectNotFoundFailure("avatar.not-found");
            }
            AvatarDescriptionUtil.setMediaFile(draftText.getOwnerAvatar(), mediaFile);
        }

        return mediaOperations.validateAttachments(
            draftText.getMedia(),
            null,
            requestContext.isAdmin(Scope.VIEW_CONTENT),
            true
        );
    }

    private void updateAttachments(Draft draft, Body body, List<LocalRemoteMedia> media) {
        Set<EntryAttachment> attachments = new HashSet<>(draft.getAttachments());
        List<RemoteMediaFile> remoteMediaFiles = new ArrayList<>();
        for (EntryAttachment ea : attachments) {
            if (ea.getRemoteMediaFile() != null) {
                remoteMediaFiles.add(ea.getRemoteMediaFile());
            }
            draft.removeAttachment(ea);
            entryAttachmentRepository.delete(ea);
        }

        if (media.isEmpty()) {
            return;
        }

        Set<String> embedded = MediaExtractor.extractMediaFileIds(body);

        int ordinal = 0;
        for (LocalRemoteMedia lrm : media) {
            EntryAttachment attachment = new EntryAttachment(draft, lrm.mediaFileOwner(), ordinal++);
            if (lrm.remoteMediaFile() != null) {
                var existing = remoteMediaFiles.stream()
                    .filter(rmf ->
                        Objects.equals(rmf.getNodeName(), lrm.remoteMediaFile().getNodeName())
                        && Objects.equals(rmf.getMediaId(), lrm.remoteMediaFile().getMediaId())
                    )
                    .findFirst()
                    .orElse(null);
                if (existing != null) {
                    attachment.setRemoteMediaFile(existing);
                } else {
                    attachment.setRemoteMediaFile(remoteMediaFileRepository.save(lrm.remoteMediaFile()));
                }
            }
            attachment.setEmbedded(embedded.contains(lrm.hash()));
            attachment.setMediaFileLease(lrm.mediaLease());
            attachment = entryAttachmentRepository.save(attachment);
            draft.addAttachment(attachment);
        }
    }

    private int getMaxPostingSize() {
        return requestContext.getOptions().getInt("posting.max-size");
    }

    private void updateDeadline(Draft draft) {
        String ttlOptionName =
            draft.getDraftType() == DraftType.NEW_POSTING || draft.getDraftType() == DraftType.POSTING_UPDATE
                ? "posting.draft.lifetime"
                : "comment.draft.lifetime";
        ExtendedDuration draftTtl = requestContext.getOptions().getDuration(ttlOptionName);
        if (!draftTtl.isNever()) {
            draft.setDeadline(Timestamp.from(Instant.now().plus(draftTtl.getDuration())));
        }
    }

    @GetMapping("/{id}")
    @Admin(Scope.DRAFTS)
    @Transactional
    public DraftInfo get(@PathVariable String id) {
        log.info("GET /drafts/{id}, (id = {})", LogUtil.format(id));

        UUID draftId = Util.uuid(id).orElseThrow(() -> new ObjectNotFoundFailure("draft.not-found"));
        Draft draft = draftRepository.findById(requestContext.nodeId(), draftId)
            .orElseThrow(() -> new ObjectNotFoundFailure("draft.not-found"));

        var mediaAttachments = DraftAttachmentsProvider.database(
            entryAttachmentRepository, directServeOperations, List.of(draft)
        );
        return DraftInfoUtil.build(draft, mediaAttachments, directServeOperations, requestContext.getOptions());
    }

    @DeleteMapping("/{id}")
    @Admin(Scope.DRAFTS)
    @Transactional
    public Result delete(@PathVariable String id) {
        log.info("DELETE /drafts/{id}, (id = {})", LogUtil.format(id));

        UUID draftId = Util.uuid(id).orElseThrow(() -> new ObjectNotFoundFailure("draft.not-found"));
        Draft draft = draftRepository.findByIdForUpdate(requestContext.nodeId(), draftId)
            .orElseThrow(() -> new ObjectNotFoundFailure("draft.not-found"));
        draftRepository.delete(draft);

        requestContext.send(new DraftDeletedLiberin(draft));

        return Result.OK;
    }

    @Scheduled(fixedDelayString = "P1D")
    @EventListener(DomainsConfiguredEvent.class)
    @Transactional
    public void purgeExpired() {
        try (var ignored = requestCounter.allot()) {
            log.info("Purging expired drafts");

            draftRepository.deleteExpired(Util.now());
        }
    }

}

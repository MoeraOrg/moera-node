package org.moera.node.rest;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import org.moera.lib.node.types.Result;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.StoryAttributes;
import org.moera.lib.node.types.StoryInfo;
import org.moera.lib.node.types.StoryReadLaterSettings;
import org.moera.lib.node.types.StoryType;
import org.moera.lib.node.types.validate.ValidationUtil;
import org.moera.lib.util.LogUtil;
import org.moera.node.auth.Admin;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.data.Entry;
import org.moera.node.data.Feed;
import org.moera.node.data.Story;
import org.moera.node.data.StoryRepository;
import org.moera.node.global.ApiController;
import org.moera.node.global.NoCache;
import org.moera.node.global.RequestContext;
import org.moera.node.liberin.model.StoryDeletedLiberin;
import org.moera.node.model.ObjectNotFoundFailure;
import org.moera.node.model.PostingInfoUtil;
import org.moera.node.model.StoryAttributesUtil;
import org.moera.node.model.StoryInfoUtil;
import org.moera.node.operations.EntryOperations;
import org.moera.node.operations.PostingInfoOperations;
import org.moera.node.operations.ReadLaterOperations;
import org.moera.node.operations.StoryOperations;
import org.moera.node.util.Transaction;
import org.moera.node.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.ObjectUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

@ApiController
@RequestMapping("/moera/api/stories")
@NoCache
public class StoryController {

    private static final Logger log = LoggerFactory.getLogger(StoryController.class);

    @Inject
    private PostingInfoOperations postingInfoOperations;

    @Inject
    private DirectServeOperations directServeOperations;

    @Inject
    private RequestContext requestContext;

    @Inject
    private StoryRepository storyRepository;

    @Inject
    private StoryOperations storyOperations;

    @Inject
    private ReadLaterOperations readLaterOperations;

    @Inject
    private EntryOperations entryOperations;

    @Inject
    private Transaction tx;

    @GetMapping
    @Admin({Scope.VIEW_CONTENT, Scope.VIEW_FEEDS})
    @Transactional
    public List<StoryInfo> getByExternalSourceUri(@RequestParam String external) {
        log.info("GET /stories (external = {})", LogUtil.format(external));

        var stories = storyRepository.findByExternalSourceUri(requestContext.nodeId(), external);
        var mediaAttachments = entryOperations.prepareMediaAttachments(
            stories.stream()
                .filter(s -> s.getStoryType() == StoryType.POSTING_ADDED)
                .map(Story::getEntry)
                .filter(Objects::nonNull)
                .map(Entry::getCurrentRevision)
                .filter(Objects::nonNull)
                .toList()
        );
        var infos = stories.stream()
            .map(story -> StoryInfoUtil.build(
                story,
                requestContext,
                t -> PostingInfoUtil.build(
                    t.getEntry(),
                    mediaAttachments,
                    requestContext,
                    requestContext.getOptions(),
                    directServeOperations
                ),
                directServeOperations
            ))
            .toList();
        postingInfoOperations.fillLinkedPostings(infos.stream()
            .map(StoryInfo::getPosting).filter(Objects::nonNull).toList());
        return infos;
    }

    @GetMapping("/{id}")
    @Transactional
    public StoryInfo get(@PathVariable String id) {
        log.info("GET /stories/{id} (id = {})", LogUtil.format(id));

        UUID storyId = Util.uuid(id).orElseThrow(() -> new ObjectNotFoundFailure("story.not-found"));
        Story story = storyRepository.findByNodeIdAndId(requestContext.nodeId(), storyId).orElse(null);
        if (story == null || Feed.isAdmin(story.getFeedName()) && !requestContext.isAdmin(Scope.VIEW_FEEDS)) {
            throw new ObjectNotFoundFailure("story.not-found");
        }
        if (!requestContext.isPrincipal(story.viewPrincipalFilter(), Scope.VIEW_CONTENT)) {
            throw new ObjectNotFoundFailure("story.not-found");
        }

        return StoryInfoUtil.build(
            story,
            requestContext,
            t -> postingInfoOperations.withLinkedPostings(PostingInfoUtil.build(
                t.getEntry(),
                entryOperations,
                requestContext,
                requestContext.getOptions(),
                directServeOperations
            )),
            directServeOperations
        );
    }

    @PutMapping("/{id}")
    @Admin(Scope.UPDATE_FEEDS)
    public StoryInfo put(@PathVariable String id, @RequestBody StoryAttributes storyAttributes) {
        log.info(
            "PUT /stories/{id} (id = {}, publishAt = {}, pinned = {}, viewed = {}, read = {})",
            LogUtil.format(id),
            LogUtil.formatTimestamp(storyAttributes.getPublishAt()),
            LogUtil.format(storyAttributes.getPinned()),
            LogUtil.format(storyAttributes.getViewed()),
            LogUtil.format(storyAttributes.getRead())
        );

        StoryAttributesUtil.validate(storyAttributes);

        UUID storyId = Util.uuid(id).orElseThrow(() -> new ObjectNotFoundFailure("story.not-found"));

        return tx.executeWrite(() -> {
            Story story = storyRepository.findByNodeIdAndId(requestContext.nodeId(), storyId)
                .orElseThrow(() -> new ObjectNotFoundFailure("story.not-found"));
            if (!requestContext.isPrincipal(story.viewPrincipalFilter(), Scope.VIEW_CONTENT)) {
                throw new ObjectNotFoundFailure("story.not-found");
            }
            ValidationUtil.assertion(
                storyAttributes.getFeedName() == null
                    || Objects.equals(storyAttributes.getFeedName(), story.getFeedName()),
                "story.feed-name.cannot-modify"
            );

            storyOperations.update(story, storyAttributes);

            return StoryInfoUtil.build(
                story,
                requestContext,
                t -> postingInfoOperations.withLinkedPostings(PostingInfoUtil.build(
                    t.getEntry(),
                    entryOperations,
                    requestContext,
                    requestContext.getOptions(),
                    directServeOperations
                )),
                directServeOperations
            );
        });
    }

    @GetMapping("/{id}/read-later")
    @Admin(Scope.VIEW_FEEDS)
    @Transactional
    public StoryReadLaterSettings getReadLaterSettings(@PathVariable String id) {
        log.info("GET /stories/{id}/read-later (id = {})", LogUtil.format(id));

        UUID storyId = Util.uuid(id).orElseThrow(() -> new ObjectNotFoundFailure("story.not-found"));
        Story story = storyRepository.findByNodeIdAndId(requestContext.nodeId(), storyId)
            .orElseThrow(() -> new ObjectNotFoundFailure("story.not-found"));
        var settings = new StoryReadLaterSettings();
        settings.setEnableReminders(Feed.READ_LATER.equals(story.getFeedName()) && story.isRemindersEnabled());
        return settings;
    }

    @PutMapping("/{id}/read-later")
    @Admin(Scope.UPDATE_FEEDS)
    @Transactional
    public Result putReadLaterSettings(@PathVariable String id, @RequestBody StoryReadLaterSettings settings) {
        log.info(
            "PUT /stories/{id}/read-later (id = {}, enableReminders = {})",
            LogUtil.format(id),
            settings.isEnableReminders()
        );

        UUID storyId = Util.uuid(id).orElseThrow(() -> new ObjectNotFoundFailure("story.not-found"));
        Story story = storyRepository.findByNodeIdAndIdForUpdate(requestContext.nodeId(), storyId)
            .orElseThrow(() -> new ObjectNotFoundFailure("story.not-found"));
        readLaterOperations.updateReminders(story, settings.isEnableReminders());
        return Result.OK;
    }

    @DeleteMapping
    @Admin(Scope.UPDATE_FEEDS)
    @Transactional
    public Result deleteStories(
        @RequestParam(required = false) StoryType type,
        @RequestParam(required = false) String receiver,
        @RequestParam(required = false) String receiverid,
        @RequestParam(required = false) String postingid,
        @RequestParam(required = false) Boolean recommended,
        @RequestParam(defaultValue = "false") boolean unrestricted
    ) {
        log.info(
            "DELETE /stories"
                + " (type = {}, receiver = {}, receiverid = {}, postingid = {}, recommended = {}, unrestricted = {})",
            LogUtil.format(Objects.toString(type, null)),
            LogUtil.format(receiver),
            LogUtil.format(receiverid),
            LogUtil.format(postingid),
            LogUtil.format(recommended),
            LogUtil.format(unrestricted)
        );

        UUID postingId = Util.uuid(postingid).orElse(null);
        if (!ObjectUtils.isEmpty(postingid) && postingId == null) {
            return Result.OK;
        }

        ValidationUtil.assertion(
            unrestricted
                || !ObjectUtils.isEmpty(receiver)
                || !ObjectUtils.isEmpty(receiverid)
                || postingId != null
                || type != null && type != StoryType.POSTING_ADDED
                || Boolean.TRUE.equals(recommended),
            "story.delete-unrestricted"
        );

        storyOperations.deleteMultiple(null, type, receiver, receiverid, postingId, recommended);

        return Result.OK;
    }

    @DeleteMapping("/{id}")
    @Admin(Scope.UPDATE_FEEDS)
    public Result delete(@PathVariable String id) {
        log.info("DELETE /stories/{id} (id = {})", LogUtil.format(id));

        UUID storyId = Util.uuid(id).orElseThrow(() -> new ObjectNotFoundFailure("story.not-found"));
        var liberin = tx.executeWrite(() -> {
            Story story = storyRepository.findByNodeIdAndId(requestContext.nodeId(), storyId)
                .orElseThrow(() -> new ObjectNotFoundFailure("story.not-found"));
            storyOperations.deleteSingle(story);

            return new StoryDeletedLiberin(story);
        });

        requestContext.send(liberin);

        return Result.OK;
    }

}

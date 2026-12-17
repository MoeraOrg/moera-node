package org.moera.node.rest;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.transaction.Transactional;

import com.querydsl.core.BooleanBuilder;
import com.querydsl.core.types.Order;
import com.querydsl.core.types.OrderSpecifier;
import com.querydsl.core.types.Predicate;
import com.querydsl.core.types.dsl.SimpleExpression;
import com.querydsl.core.types.dsl.StringExpression;
import com.querydsl.jpa.impl.JPAQueryFactory;
import org.moera.lib.node.types.BlockedOperation;
import org.moera.lib.node.types.FeedInfo;
import org.moera.lib.node.types.FeedPopulation;
import org.moera.lib.node.types.FeedSliceInfo;
import org.moera.lib.node.types.FeedStatus;
import org.moera.lib.node.types.FeedStatusChange;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.RemotePostingOrNode;
import org.moera.lib.node.types.Result;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.StoryInfo;
import org.moera.lib.node.types.StoryType;
import org.moera.lib.node.types.principal.Principal;
import org.moera.lib.node.types.validate.ValidationUtil;
import org.moera.lib.util.LogUtil;
import org.moera.node.auth.Admin;
import org.moera.node.auth.AuthenticationException;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.data.BlockedByUser;
import org.moera.node.data.BlockedUser;
import org.moera.node.data.Entry;
import org.moera.node.data.Feed;
import org.moera.node.data.OwnReaction;
import org.moera.node.data.OwnReactionRepository;
import org.moera.node.data.QEntry;
import org.moera.node.data.QEntryRevision;
import org.moera.node.data.QStory;
import org.moera.node.data.ReactionRepository;
import org.moera.node.data.Story;
import org.moera.node.data.StoryRepository;
import org.moera.node.global.ApiController;
import org.moera.node.global.NoCache;
import org.moera.node.global.RequestContext;
import org.moera.node.liberin.model.FeedStatusUpdatedLiberin;
import org.moera.node.model.ClientReactionInfoUtil;
import org.moera.node.model.FeedInfoUtil;
import org.moera.node.model.ObjectNotFoundFailure;
import org.moera.node.model.PostingInfoUtil;
import org.moera.node.model.RemotePostingOrNodeUtil;
import org.moera.node.model.StoryInfoUtil;
import org.moera.node.operations.BlockedByUserOperations;
import org.moera.node.operations.BlockedUserOperations;
import org.moera.node.operations.EntryOperations;
import org.moera.node.operations.InitialRecommendationOperations;
import org.moera.node.operations.MediaAttachmentsProvider;
import org.moera.node.operations.PostingOperations;
import org.moera.node.operations.PostingInfoOperations;
import org.moera.node.operations.StoryOperations;
import org.moera.node.userlist.SheriffUserListOperations;
import org.moera.node.util.SafeInteger;
import org.moera.node.util.Transaction;
import org.moera.node.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.util.ObjectUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

@ApiController
@RequestMapping("/moera/api/feeds")
@NoCache
public class FeedController {

    private static final Logger log = LoggerFactory.getLogger(FeedController.class);

    @Inject
    private PostingInfoOperations postingInfoOperations;

    @Inject
    private DirectServeOperations directServeOperations;

    @Inject
    private RequestContext requestContext;

    @Inject
    private StoryRepository storyRepository;

    @Inject
    private ReactionRepository reactionRepository;

    @Inject
    private OwnReactionRepository ownReactionRepository;

    @Inject
    private StoryOperations storyOperations;

    @Inject
    private EntryOperations entryOperations;

    @Inject
    private InitialRecommendationOperations initialRecommendationOperations;

    @Inject
    private BlockedUserOperations blockedUserOperations;

    @Inject
    private BlockedByUserOperations blockedByUserOperations;

    @Inject
    private SheriffUserListOperations sheriffUserListOperations;

    @Inject
    private Transaction tx;

    @Inject
    @PersistenceContext
    private EntityManager entityManager;

    @GetMapping
    @Transactional
    public Collection<FeedInfo> getAll() {
        log.info("GET /feeds");

        return Feed.getAllStandard(requestContext.isAdmin(Scope.VIEW_FEEDS))
            .stream()
            .map(FeedInfo::clone)
            .peek(this::fillFeedTotals)
            .peek(fi -> FeedInfoUtil.fillSheriffs(fi, requestContext.getOptions()))
            .collect(Collectors.toList());
    }

    @PostMapping("/populate")
    @Admin(Scope.UPDATE_FEEDS)
    public Result populate(@RequestBody FeedPopulation population) {
        log.info("POST /feeds/populate");

        population.validate();
        initialRecommendationOperations.populateFeeds(requestContext.getOptions(), population.getLanguages());

        return Result.OK;
    }

    @GetMapping("/{feedName}")
    @Transactional
    public FeedInfo get(@PathVariable String feedName) {
        log.info("GET /feeds/{feedName} (feedName = {})", LogUtil.format(feedName));

        if (!Feed.isStandard(feedName) || !Feed.isReadable(feedName, requestContext.isAdmin(Scope.VIEW_FEEDS))) {
            throw new ObjectNotFoundFailure("feed.not-found");
        }

        FeedInfo feedInfo = Feed.getStandard(feedName).clone();
        fillFeedTotals(feedInfo);
        FeedInfoUtil.fillSheriffs(feedInfo, requestContext.getOptions());

        return feedInfo;
    }

    private void fillFeedTotals(FeedInfo feedInfo) {
        int total = storyRepository.countInFeed(requestContext.nodeId(), feedInfo.getFeedName());
        feedInfo.setTotal(total);
        Timestamp lastCreatedAt = storyRepository.findLastCreatedAt(requestContext.nodeId(), feedInfo.getFeedName());
        feedInfo.setLastCreatedAt(Util.toEpochSecond(lastCreatedAt));
        Timestamp firstCreatedAt = storyRepository.findFirstCreatedAt(requestContext.nodeId(), feedInfo.getFeedName());
        feedInfo.setFirstCreatedAt(Util.toEpochSecond(firstCreatedAt));
    }

    @GetMapping("/{feedName}/status")
    @Transactional
    public FeedStatus getStatus(@PathVariable String feedName) {
        log.info("GET /feeds/{feedName}/status (feedName = {})", LogUtil.format(feedName));

        if (!Feed.isStandard(feedName)) {
            throw new ObjectNotFoundFailure("feed.not-found");
        }
        if (Feed.isAdmin(feedName) && !requestContext.isAdmin(Scope.VIEW_FEEDS)) {
            throw new AuthenticationException();
        }

        return storyOperations.getFeedStatus(feedName, requestContext.isAdmin(Scope.VIEW_FEEDS));
    }

    @PutMapping("/{feedName}/status")
    @Admin(Scope.UPDATE_FEEDS)
    @Transactional
    public FeedStatus putStatus(@PathVariable String feedName, @RequestBody FeedStatusChange change) {
        log.info(
            "PUT /feeds/{feedName}/status (feedName = {}, viewed = {}, read = {}, before = {})",
            LogUtil.format(feedName), LogUtil.format(change.getViewed()), LogUtil.format(change.getRead()),
            LogUtil.format(change.getBefore())
        );

        if (!Feed.isStandard(feedName)) {
            throw new ObjectNotFoundFailure("feed.not-found");
        }

        Set<Story> instantsUpdated = new HashSet<>();
        tx.executeWrite(() -> {
            if (change.getViewed() != null) {
                if (feedName.equals(Feed.INSTANT)) {
                    instantsUpdated.addAll(
                        storyRepository.findViewed(
                            requestContext.nodeId(), feedName, !change.getViewed(), change.getBefore()
                        )
                    );
                }
                storyRepository.updateViewed(
                    requestContext.nodeId(), feedName, change.getViewed(), change.getBefore(), !change.getViewed()
                );
            }
            if (change.getRead() != null) {
                storyRepository.updateRead(
                    requestContext.nodeId(), feedName, change.getRead(), change.getBefore(), !change.getRead()
                );
            }
        });

        FeedStatus feedStatus = storyOperations.getFeedStatus(feedName, true);

        requestContext.send(new FeedStatusUpdatedLiberin(feedName, feedStatus, change, instantsUpdated));

        return feedStatus;
    }

    @GetMapping("/{feedName}/stories")
    @Transactional
    public FeedSliceInfo getStories(
        @PathVariable String feedName,
        @RequestParam(required = false) Long before,
        @RequestParam(required = false) Long after,
        @RequestParam(required = false) Integer limit
    ) {
        log.info(
            "GET /feeds/{feedName}/stories (feedName = {}, before = {}, after = {}, limit = {})",
            LogUtil.format(feedName), LogUtil.format(before), LogUtil.format(after), LogUtil.format(limit)
        );

        if (!Feed.isStandard(feedName) || !Feed.isReadable(feedName, requestContext.isAdmin(Scope.VIEW_FEEDS))) {
            throw new ObjectNotFoundFailure("feed.not-found");
        }
        ValidationUtil.assertion(before == null || after == null, "feed.before-after-exclusive");

        limit = limit != null && limit <= PostingOperations.MAX_POSTINGS_PER_REQUEST
            ? limit
            : PostingOperations.MAX_POSTINGS_PER_REQUEST;
        ValidationUtil.assertion(limit >= 0, "limit.invalid");

        FeedSliceInfo sliceInfo;
        if (after == null) {
            before = before != null ? before : SafeInteger.MAX_VALUE;
            sliceInfo = getStoriesBefore(feedName, before, limit);
        } else {
            sliceInfo = getStoriesAfter(feedName, after, limit);
        }
        calcSliceTotals(sliceInfo, feedName);

        return sliceInfo;
    }

    private FeedSliceInfo getStoriesBefore(String feedName, long before, int limit) {
        FeedSliceInfo sliceInfo = new FeedSliceInfo();
        sliceInfo.setStories(new ArrayList<>());
        sliceInfo.setBefore(before);
        long sliceBefore = before;
        do {
            List<Long> slice = findSlice(
                requestContext.nodeId(), feedName, SafeInteger.MIN_VALUE, sliceBefore, limit + 1, Sort.Direction.DESC
            );
            if (slice.size() < limit + 1) {
                sliceInfo.setAfter(SafeInteger.MIN_VALUE);
            } else {
                sliceInfo.setAfter(slice.get(limit));
            }
            sliceInfo.getStories().addAll(getSliceStories(feedName, sliceInfo.getAfter(), sliceBefore));
            sliceBefore = sliceInfo.getAfter();
        } while (sliceBefore > SafeInteger.MIN_VALUE && sliceInfo.getStories().size() < limit / 2);
        return sliceInfo;
    }

    private FeedSliceInfo getStoriesAfter(String feedName, long after, int limit) {
        FeedSliceInfo sliceInfo = new FeedSliceInfo();
        sliceInfo.setStories(new ArrayList<>());
        sliceInfo.setAfter(after);
        long sliceAfter = after;
        do {
            List<Long> slice = findSlice(
                requestContext.nodeId(), feedName, sliceAfter, SafeInteger.MAX_VALUE, limit + 1, Sort.Direction.ASC
            );
            if (slice.size() < limit + 1) {
                sliceInfo.setBefore(SafeInteger.MAX_VALUE);
            } else {
                sliceInfo.setBefore(slice.get(limit - 1));
            }
            sliceInfo.getStories().addAll(0, getSliceStories(feedName, sliceAfter, sliceInfo.getBefore()));
            sliceAfter = sliceInfo.getBefore();
        } while (sliceAfter < SafeInteger.MAX_VALUE && sliceInfo.getStories().size() < limit / 2);
        return sliceInfo;
    }

    private List<Long> findSlice(
        UUID nodeId, String feedName, long afterMoment, long beforeMoment, int limit, Sort.Direction direction
    ) {
        QStory story = QStory.story;
        return new JPAQueryFactory(entityManager)
            .select(story.moment)
            .from(story)
            .leftJoin(story.entry, QEntry.entry)
            .where(storyFilter(nodeId, feedName, afterMoment, beforeMoment))
            .orderBy(new OrderSpecifier<>(direction.isAscending() ? Order.ASC : Order.DESC, story.moment))
            .limit(limit + 1)
            .fetch();
    }

    private List<StoryInfo> getSliceStories(String feedName, long after, long before) {
        QStory story = QStory.story;
        QEntry entry = QEntry.entry;
        QEntryRevision currentRevision = QEntryRevision.entryRevision;
        List<Story> foundStories = new JPAQueryFactory(entityManager)
            .selectFrom(story)
            .distinct()
            .leftJoin(story.remoteAvatarMediaFile).fetchJoin()
            .leftJoin(story.remoteOwnerAvatarMediaFile).fetchJoin()
            .leftJoin(story.entry, entry).fetchJoin()
            .leftJoin(entry.currentRevision, currentRevision).fetchJoin()
            .leftJoin(entry.reactionTotals).fetchJoin()
            .leftJoin(entry.sources).fetchJoin()
            .leftJoin(entry.ownerAvatarMediaFile).fetchJoin()
            .leftJoin(entry.blockedInstants).fetchJoin()
            .where(storyFilter(requestContext.nodeId(), feedName, after, before))
            .fetch();

        Set<UUID> postingIds = foundStories.stream()
            .filter(s -> s.getStoryType() == StoryType.POSTING_ADDED && isStoryValid(s))
            .filter(this::isStoryVisible)
            .map(s -> s.getEntry().getId())
            .collect(Collectors.toSet());
        if (!postingIds.isEmpty()) {
            new JPAQueryFactory(entityManager)
                .selectFrom(entry)
                .distinct()
                .leftJoin(entry.stories, story).fetchJoin()
                .where(entry.id.in(postingIds).and(story.parent.isNull()))
                .fetch();
        }

        var mediaAttachments = entryOperations.prepareMediaAttachments(
            foundStories.stream()
                .filter(s -> s.getStoryType() == StoryType.POSTING_ADDED && isStoryValid(s))
                .filter(this::isStoryVisible)
                .map(Story::getEntry)
                .map(Entry::getCurrentRevision)
                .toList()
        );
        List<StoryInfo> stories = foundStories
            .stream()
            .filter(this::isStoryValid)
            .filter(s -> s.getViewPrincipal().isUnset()
                || requestContext.isPrincipal(s.viewPrincipalFilter(), Scope.VIEW_CONTENT))
            .map(s -> buildStoryInfo(s, mediaAttachments))
            // This should be unnecessary, but let it be for reliability
            .filter(this::isStoryVisible)
            .sorted(Comparator.comparing(StoryInfo::getMoment).reversed())
            .toList();

        postingInfoOperations.fillLinkedPostings(stories.stream()
            .map(StoryInfo::getPosting).filter(Objects::nonNull).toList());

        Map<String, PostingInfo> postingMap = stories.stream()
            .map(StoryInfo::getPosting)
            .filter(Objects::nonNull)
            .collect(Collectors.toMap(PostingInfo::getId, Function.identity(), (p1, p2) -> p1));
        if (!requestContext.isOwner()) {
            String clientName = requestContext.getClientName(Scope.IDENTIFY);
            if (!ObjectUtils.isEmpty(clientName)) {
                fillReactions(
                    feedName,
                    after,
                    before,
                    postingMap,
                    clientName,
                    requestContext.hasClientScope(Scope.VIEW_CONTENT)
                );
                fillBlocked(clientName, postingMap);
            }
        } else {
            fillReactions(
                feedName,
                after,
                before,
                postingMap,
                requestContext.nodeName(),
                requestContext.isAdmin(Scope.VIEW_CONTENT)
            );
            fillOwnInfo(stories, postingMap);
        }

        sheriffUserListOperations.fillSheriffListMarks(feedName, stories);

        return stories;
    }

    private void fillReactions(
        String feedName,
        long after,
        long before,
        Map<String, PostingInfo> postingMap,
        String clientName,
        boolean viewContent
    ) {
        reactionRepository
            .findByStoriesInRangeAndOwner(
                requestContext.nodeId(), feedName, after, before, clientName
            )
            .stream()
            .filter(r -> r.getViewE().isPublic() || viewContent)
            .map(ClientReactionInfoUtil::build)
            .filter(r -> postingMap.containsKey(ClientReactionInfoUtil.getEntryId(r)))
            .forEach(r -> postingMap.get(ClientReactionInfoUtil.getEntryId(r)).setClientReaction(r));
    }

    private Predicate storyFilter(UUID nodeId, String feedName, long afterMoment, long beforeMoment) {
        QStory story = QStory.story;
        BooleanBuilder where = new BooleanBuilder();
        where
            .and(story.nodeId.eq(nodeId))
            .and(story.feedName.eq(feedName))
            .and(story.moment.gt(afterMoment))
            .and(story.moment.loe(beforeMoment));
        if (!requestContext.isAdmin(Scope.VIEW_CONTENT)) {
            QEntry entry = QEntry.entry;
            where.and(
                story.viewPrincipal.eq(Principal.UNSET).and(viewFilter(entry.viewPrincipal, entry.ownerName))
                    .or(story.viewPrincipal.ne(Principal.UNSET).and(viewFilter(story.viewPrincipal, null)))
            );
        }
        return where;
    }

    private Predicate viewFilter(SimpleExpression<Principal> viewPrincipal, StringExpression ownerName) {
        BooleanBuilder visibility = new BooleanBuilder(viewPrincipal.eq(Principal.PUBLIC));
        String clientName = requestContext.getClientName(Scope.VIEW_CONTENT);
        if (!ObjectUtils.isEmpty(clientName)) {
            visibility.or(viewPrincipal.eq(Principal.SIGNED));
            if (ownerName != null) {
                visibility.or(viewPrincipal.eq(Principal.PRIVATE).and(ownerName.eq(clientName)));
            }
        }
        if (requestContext.isSubscribedToClient(Scope.VIEW_CONTENT)) {
            visibility.or(viewPrincipal.eq(Principal.SUBSCRIBED));
        }
        String[] friendGroups = requestContext.getFriendGroups(Scope.VIEW_CONTENT);
        if (friendGroups != null) {
            for (String friendGroupName : friendGroups) {
                visibility.or(viewPrincipal.eq(Principal.ofFriendGroup(friendGroupName)));
            }
        }
        return visibility;
    }

    private boolean isStoryVisible(Story story) {
        return story.getViewPrincipal().isUnset()
            || requestContext.isPrincipal(story.entryViewPrincipalFilter(), Scope.VIEW_CONTENT);
    }

    private void calcSliceTotals(FeedSliceInfo sliceInfo, String feedName) {
        int total = storyRepository.countInFeed(requestContext.nodeId(), feedName);
        if (sliceInfo.getAfter() <= SafeInteger.MIN_VALUE) {
            sliceInfo.setTotalInPast(0);
            sliceInfo.setTotalInFuture(total - sliceInfo.getStories().size());
        } else if (sliceInfo.getBefore() >= SafeInteger.MAX_VALUE) {
            sliceInfo.setTotalInFuture(0);
            sliceInfo.setTotalInPast(total - sliceInfo.getStories().size());
        } else {
            int totalInFuture = storyRepository.countInRange(requestContext.nodeId(), feedName,
                    sliceInfo.getBefore(), SafeInteger.MAX_VALUE);
            sliceInfo.setTotalInFuture(totalInFuture);
            sliceInfo.setTotalInPast(total - totalInFuture - sliceInfo.getStories().size());
        }
    }

    private void fillBlocked(String clientName, Map<String, PostingInfo> postingMap) {
        List<BlockedUser> blockedUsers = blockedUserOperations.search(
            requestContext.nodeId(),
            List.of(BlockedOperation.COMMENT, BlockedOperation.REACTION),
            clientName,
            postingMap.keySet().stream().map(UUID::fromString).collect(Collectors.toList()),
            null,
            null,
            false
        );
        for (BlockedUser blockedUser : blockedUsers) {
            if (blockedUser.isGlobal()) {
                postingMap.values().forEach(p ->
                    PostingInfoUtil.putBlockedOperation(p, blockedUser.getBlockedOperation())
                );
            } else {
                PostingInfo postingInfo = postingMap.get(blockedUser.getEntry().getId().toString());
                if (postingInfo != null) {
                    PostingInfoUtil.putBlockedOperation(postingInfo, blockedUser.getBlockedOperation());
                }
            }
        }
    }

    private void fillOwnInfo(List<StoryInfo> stories, Map<String, PostingInfo> postingMap) {
        List<PostingInfo> postings = stories.stream()
            .map(StoryInfo::getPosting)
            .filter(Objects::nonNull)
            .filter(p -> !PostingInfoUtil.isOriginal(p))
            .collect(Collectors.toList());
        List<RemotePostingOrNode> remotePostingsOrNodes = postingMap.values().stream()
            .filter(p -> !PostingInfoUtil.isOriginal(p))
            .map(p -> RemotePostingOrNodeUtil.build(p.getReceiverName(), p.getReceiverPostingId()))
            .collect(Collectors.toList());
        if (!remotePostingsOrNodes.isEmpty()) {
            // TODO to see public reactions, we need to store the reaction's view principal in OwnReaction
            if (requestContext.isAdmin(Scope.VIEW_CONTENT)) {
                fillOwnReactions(postings, remotePostingsOrNodes);
            }
            fillBlockedBy(postings, remotePostingsOrNodes);
        }
    }

    private void fillOwnReactions(List<PostingInfo> postings, List<RemotePostingOrNode> remotePostingsOrNodes) {
        List<String> remotePostingIds = remotePostingsOrNodes.stream()
            .map(RemotePostingOrNode::getPostingId)
            .collect(Collectors.toList());
        Map<String, OwnReaction> ownReactions = ownReactionRepository
            .findAllByRemotePostingIds(requestContext.nodeId(), remotePostingIds)
            .stream()
            .collect(Collectors.toMap(
                OwnReaction::getRemotePostingId, Function.identity(),
                (p1, p2) -> p1
            ));
        postings.forEach(posting -> {
            OwnReaction ownReaction = ownReactions.get(posting.getReceiverPostingId());
            if (
                ownReaction != null
                && ownReaction.getRemoteNodeName().equals(posting.getReceiverName())
                && ownReaction.getRemotePostingId().equals(posting.getReceiverPostingId())
            ) {
                posting.setClientReaction(ClientReactionInfoUtil.build(ownReaction));
            }
        });
    }

    private void fillBlockedBy(List<PostingInfo> postings, List<RemotePostingOrNode> remotePostingsOrNodes) {
        List<BlockedByUser> blockedByUsers = blockedByUserOperations.search(
            requestContext.nodeId(),
            List.of(BlockedOperation.COMMENT, BlockedOperation.REACTION),
            remotePostingsOrNodes,
            false
        );
        if (blockedByUsers.isEmpty()) {
            return;
        }
        for (BlockedByUser blockedByUser : blockedByUsers) {
            for (PostingInfo posting : postings) {
                if (
                    blockedByUser.getRemoteNodeName().equals(posting.getReceiverName())
                    && (
                        blockedByUser.isGlobal()
                        || blockedByUser.getRemotePostingId().equals(posting.getReceiverPostingId())
                    )
                ) {
                    PostingInfoUtil.putBlockedOperation(posting, blockedByUser.getBlockedOperation());
                }
            }
        }
    }

    private boolean isStoryValid(Story story) {
        if (
            story.getStoryType() == StoryType.POSTING_ADDED
                && (story.getEntry() == null || story.getEntry().getCurrentRevision() == null)
        ) {
            return false;
        }
        return true;
    }

    private StoryInfo buildStoryInfo(Story story, MediaAttachmentsProvider mediaAttachments) {
        return StoryInfoUtil.build(
            story,
            requestContext,
            t -> PostingInfoUtil.build(
                t.getEntry(),
                t.getEntry().getStories(),
                mediaAttachments,
                requestContext,
                requestContext.getOptions(),
                directServeOperations
            ),
            directServeOperations
        );
    }

    private boolean isStoryVisible(StoryInfo storyInfo) {
        PostingInfo postingInfo = storyInfo.getPosting();
        if (postingInfo == null) {
            return true;
        }
        Principal viewPrincipal =
            org.moera.lib.node.types.PostingOperations.getView(postingInfo.getOperations(), Principal.PUBLIC);
        // FIXME other types of stories may be invisible by default and require VIEW_FEEDS
        return requestContext.isPrincipal(viewPrincipal.withOwner(postingInfo.getOwnerName()), Scope.VIEW_CONTENT);
    }

    @DeleteMapping("/{feedName}/stories")
    @Admin(Scope.UPDATE_FEEDS)
    @Transactional
    public Result deleteStories(
        @PathVariable String feedName,
        @RequestParam(required = false) StoryType type,
        @RequestParam(required = false) String receiver,
        @RequestParam(required = false) String receiverid,
        @RequestParam(required = false) String postingid,
        @RequestParam(required = false) Boolean recommended,
        @RequestParam(defaultValue = "false") boolean unrestricted
    ) {
        log.info(
            "DELETE /feeds/{feedName}/stories"
                + " (feedName = {}, type = {}, receiver = {}, receiverid = {}, postingid = {}, recommended = {},"
                + " unrestricted = {})",
            LogUtil.format(feedName),
            LogUtil.format(Objects.toString(type, null)),
            LogUtil.format(receiver),
            LogUtil.format(receiverid),
            LogUtil.format(postingid),
            LogUtil.format(recommended),
            LogUtil.format(unrestricted)
        );

        if (!Feed.isStandard(feedName)) {
            throw new ObjectNotFoundFailure("feed.not-found");
        }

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
            "feed.delete-unrestricted"
        );

        storyOperations.deleteMultiple(feedName, type, receiver, receiverid, postingId, recommended);

        return Result.OK;
    }

}

package org.moera.node.data;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.PostingRepublishAttributes;
import org.moera.lib.node.types.Result;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.SharingType;
import org.moera.lib.node.types.StoryAttributes;
import org.moera.lib.node.types.StoryInfo;
import org.moera.lib.node.types.StoryReadLaterSettings;
import org.moera.lib.node.types.StoryType;
import org.moera.lib.node.types.principal.AccessCheckers;
import org.moera.lib.node.types.principal.Principal;
import org.moera.lib.node.types.notifications.Notification;
import org.moera.lib.node.types.notifications.PostingUnsharedNotification;
import org.moera.node.global.UniversalContext;
import org.moera.node.global.RequestContext;
import org.moera.node.global.RequestContextImpl;
import org.moera.node.global.RequestCounter;
import org.moera.node.auth.AuthenticationException;
import org.moera.node.config.DirectServeSource;
import org.moera.node.domain.Domains;
import org.moera.node.liberin.Liberin;
import org.moera.node.liberin.model.PostingDeletedLiberin;
import org.moera.node.liberin.model.PostingUpdatedLiberin;
import org.moera.node.liberin.model.StoryAddedLiberin;
import org.moera.node.liberin.model.StoryDeletedLiberin;
import org.moera.node.liberin.model.StoryUpdatedLiberin;
import org.moera.node.liberin.receptor.PostingReceptor;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.media.DirectServeOperations.DirectServePath;
import org.moera.node.media.MediaOperations;
import org.moera.node.model.ObjectNotFoundFailure;
import org.moera.node.model.PostingInfoUtil;
import org.moera.node.model.StoryInfoUtil;
import org.moera.node.model.event.StoryAddedEvent;
import org.moera.node.notification.send.Direction;
import org.moera.node.operations.FavorOperations;
import org.moera.node.operations.EntryOperations;
import org.moera.node.operations.BlockedUserOperations;
import org.moera.node.operations.BlockedByUserOperations;
import org.moera.node.operations.LinkedEntryOperations;
import org.moera.node.operations.MediaAttachmentsProvider;
import org.moera.node.operations.PostingOperations;
import org.moera.node.operations.PostingInfoOperations;
import org.moera.node.operations.ReadLaterOperations;
import org.moera.node.operations.RecommendationLanguageOperations;
import org.moera.node.operations.StoryOperations;
import org.moera.node.option.Options;
import org.moera.node.picker.PickerPool;
import org.moera.node.rest.DeletedPostingController;
import org.moera.node.rest.FeedController;
import org.moera.node.rest.PostingController;
import org.moera.node.rest.RemotePostingController;
import org.moera.node.rest.StoryController;
import org.moera.node.task.Jobs;
import org.moera.node.userlist.SheriffUserListOperations;
import org.moera.node.util.ExtendedDuration;
import org.moera.node.util.PostgresTestSupport;
import org.moera.node.util.Transaction;
import org.moera.node.util.Util;
import org.moera.node.util.WithTestDatabase;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@WithTestDatabase
class LinkedEntryIT {

    private static LocalContainerEntityManagerFactoryBean factoryBean;
    private static EntityManagerFactory factory;

    private EntityManager entityManager;
    private TransactionTemplate transaction;
    private LinkedEntryRepository linkedEntryRepository;
    private PostingRepository postingRepository;
    private StoryRepository storyRepository;
    private LinkedEntryOperations operations;
    private PostingInfoOperations postingInfoOperations;
    private EntryOperations entryOperations;
    private RequestContext requestContext;
    private final DirectServeOperations directServeOperations = mock(DirectServeOperations.class);
    private final PickerPool pickerPool = mock(PickerPool.class);
    private UUID nodeId;

    @BeforeAll
    static void openDatabase() {
        var source = PostgresTestSupport.migratedDataSource();
        factoryBean = new LocalContainerEntityManagerFactoryBean();
        factoryBean.setDataSource(source);
        factoryBean.setPackagesToScan("org.moera.node.data", "org.moera.node.model.principal");
        factoryBean.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factoryBean.setJpaPropertyMap(Map.of(
            "hibernate.physical_naming_strategy", "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl",
            "hibernate.generate_statistics", "true"
        ));
        factoryBean.afterPropertiesSet();
        factory = factoryBean.getObject();
    }

    @AfterAll
    static void closeDatabase() {
        if (factoryBean != null) {
            factoryBean.destroy();
        }
    }

    @BeforeEach
    void setUp() {
        entityManager = SharedEntityManagerCreator.createSharedEntityManager(factory);
        transaction = new TransactionTemplate(new JpaTransactionManager(factory));
        JpaRepositoryFactory repositories = new JpaRepositoryFactory(entityManager);
        linkedEntryRepository = repositories.getRepository(LinkedEntryRepository.class);
        postingRepository = repositories.getRepository(PostingRepository.class);
        storyRepository = repositories.getRepository(StoryRepository.class);
        nodeId = UUID.randomUUID();
        UniversalContext context = mock(UniversalContext.class);
        when(context.nodeId()).thenReturn(nodeId);
        when(context.nodeName()).thenReturn("local_0");
        operations = new LinkedEntryOperations();
        ReflectionTestUtils.setField(operations, "universalContext", context);
        ReflectionTestUtils.setField(operations, "linkedEntryRepository", linkedEntryRepository);
        ReflectionTestUtils.setField(operations, "postingRepository", postingRepository);
        ReflectionTestUtils.setField(operations, "entrySharingRepository",
            repositories.getRepository(EntrySharingRepository.class));
        ReflectionTestUtils.setField(operations, "pickerPool", pickerPool);
        doCallRealMethod().when(pickerPool).pickAfterCommit(any(Pick.class));

        requestContext = mock(RequestContext.class);
        when(requestContext.nodeId()).thenReturn(nodeId);
        when(directServeOperations.source()).thenReturn(DirectServeSource.AWSS3);
        when(requestContext.isPrincipal(any(), any())).thenAnswer(invocation ->
            AccessCheckers.PUBLIC.isPrincipal(invocation.getArgument(0), invocation.getArgument(1))
        );
        entryOperations = new EntryOperations();
        ReflectionTestUtils.setField(entryOperations, "entryAttachmentRepository",
            repositories.getRepository(EntryAttachmentRepository.class));
        ReflectionTestUtils.setField(entryOperations, "directServeOperations", directServeOperations);
        ReflectionTestUtils.setField(entryOperations, "objectMapper", new ObjectMapper());
        ReflectionTestUtils.setField(entryOperations, "jobs", mock(Jobs.class));
        postingInfoOperations = new PostingInfoOperations();
        ReflectionTestUtils.setField(postingInfoOperations, "requestContext", requestContext);
        ReflectionTestUtils.setField(postingInfoOperations, "linkedEntryRepository", linkedEntryRepository);
        ReflectionTestUtils.setField(postingInfoOperations, "postingRepository", postingRepository);
        ReflectionTestUtils.setField(postingInfoOperations, "storyRepository", storyRepository);
        ReflectionTestUtils.setField(postingInfoOperations, "entryOperations", entryOperations);
        ReflectionTestUtils.setField(postingInfoOperations, "directServeOperations", directServeOperations);
        ReflectionTestUtils.setField(
            postingInfoOperations, "reactionRepository", repositories.getRepository(ReactionRepository.class)
        );
        ReflectionTestUtils.setField(
            postingInfoOperations, "ownReactionRepository", repositories.getRepository(OwnReactionRepository.class)
        );
        ReflectionTestUtils.setField(postingInfoOperations, "blockedUserOperations", mock(BlockedUserOperations.class));
        ReflectionTestUtils.setField(
            postingInfoOperations, "blockedByUserOperations", mock(BlockedByUserOperations.class)
        );
        ReflectionTestUtils.setField(
            postingInfoOperations, "sheriffUserListOperations", mock(SheriffUserListOperations.class)
        );
    }

    @Test
    void referencedPostingSurvivesCleanupUntilSourceIsRemoved() {
        UUID[] ids = transaction.execute(status -> {
            Posting source = posting(nodeId);
            Posting target = posting(nodeId);
            LinkedEntry link = link(source, target);
            Pick pick = new Pick();
            pick.setId(UUID.randomUUID());
            pick.setNodeId(nodeId);
            pick.setRemoteNodeName("remote_0");
            pick.setRemotePostingId("target");
            pick.setLinkedEntry(link);
            entityManager.persist(pick);
            return new UUID[]{source.getId(), target.getId(), link.getId(), pick.getId()};
        });

        transaction.executeWithoutResult(status -> {
            assertFalse(unlinkedIds().contains(ids[1]));
            assertTrue(linkedEntryRepository.findByNodeIdAndId(UUID.randomUUID(), ids[2]).isEmpty());
            entityManager.createNativeQuery("DELETE FROM entries WHERE id = ?1").setParameter(1, ids[0])
                .executeUpdate();
        });
        transaction.executeWithoutResult(status -> {
            assertTrue(linkedEntryRepository.findById(ids[2]).isEmpty());
            assertNull(entityManager.find(Pick.class, ids[3]));
            assertEquals(ids[1], unlinkedIds().getFirst());
        });
    }

    @ParameterizedTest
    @CsvSource({
        "ID, NONE, true",
        "RECEIVER, NONE, true",
        "ID, NO_STORIES, true",
        "RECEIVER, NO_STORIES, true",
        "ID, STORY, false",
        "RECEIVER, STORY, false",
        "ID, UNPUBLISHED_STORY, false",
        "RECEIVER, UNPUBLISHED_STORY, false",
        "ID, LINK, false",
        "RECEIVER, LINK, false",
        "ID, HISTORICAL_LINK, false",
        "RECEIVER, HISTORICAL_LINK, false",
        "ID, MEDIA, false",
        "RECEIVER, MEDIA, false",
        "ALL, STORY, false",
        "ALL, LINK, false",
        "ALL, MEDIA, false"
    })
    void deletingFeedStoriesRequiresDeleteScopeOnlyForUnlinkedPostings(
        String selector, String reference, boolean unlinked
    ) {
        UUID[] ids = transaction.execute(status -> {
            Posting target = posting(nodeId);
            if (!selector.equals("ALL")) {
                target.setReceiverName("remote_0");
                target.setReceiverEntryId("target");
            }
            if (!reference.equals("NO_STORIES")) {
                story(target, Feed.NEWS, 1);
                story(target, Feed.NEWS, 2);
            }
            if (!reference.equals("NONE") && !reference.equals("NO_STORIES")) {
                addReference(target, reference);
            }
            Posting unrelated = posting(nodeId);
            unrelated.setReceiverName("remote_0");
            unrelated.setReceiverEntryId("unrelated");
            Posting otherNode = posting(UUID.randomUUID());
            otherNode.setReceiverName("remote_0");
            otherNode.setReceiverEntryId("target");
            return new UUID[]{target.getId(), unrelated.getId(), otherNode.getId()};
        });
        UniversalContext context = mock(UniversalContext.class);
        // Updating the feed alone must suffice while the posting is still referenced.
        RequestContextImpl permissions = deletionRequestContext(null, Scope.NONE, unlinked ? Scope.ALL : Scope.NONE);
        FeedController controller = deletionController(context, permissions);

        transaction.executeWithoutResult(status -> controller.deleteStories(
            Feed.NEWS,
            null,
            selector.equals("RECEIVER") ? "remote_0" : null,
            selector.equals("RECEIVER") ? "target" : null,
            selector.equals("ID") ? ids[0].toString() : null,
            null,
            selector.equals("ALL")
        ));

        transaction.executeWithoutResult(status -> {
            Posting target = postingRepository.findById(ids[0]).orElseThrow();
            assertNull(target.getDeletedAt());
            assertNull(target.getCurrentRevision().getDeletedAt());
            assertNull(target.getDeadline());
            assertEquals(unlinked, unlinkedIds().contains(ids[0]));
            var stories = storyRepository.findByEntryId(nodeId, ids[0]);
            assertTrue(stories.stream().noneMatch(story -> Feed.NEWS.equals(story.getFeedName())));
            assertNull(postingRepository.findById(ids[1]).orElseThrow().getDeletedAt());
            assertNull(postingRepository.findById(ids[2]).orElseThrow().getDeletedAt());
        });
        verify(context, times(reference.equals("NO_STORIES") ? 0 : 2)).send(any(StoryDeletedLiberin.class));
        verify(context, never()).send(any(PostingDeletedLiberin.class));
    }

    @ParameterizedTest
    @CsvSource(value = {
        "null, null, false",
        "remote_0, null, false",
        "null, target, false",
        "remote_0, '', false",
        "'', target, false",
        "different_0, target, true",
        "remote_0, different, true"
    }, nullValues = "null")
    void deletingFeedStoriesPreservesPostingsWithoutMatchingExplicitIdentity(
        String receiver, String receiverid, boolean withPostingId
    ) {
        UUID targetId = transaction.execute(status -> {
            Posting target = posting(nodeId);
            target.setReceiverName("remote_0");
            target.setReceiverEntryId("target");
            if (!withPostingId) {
                story(target, Feed.NEWS, 1);
            }
            return target.getId();
        });
        UniversalContext context = mock(UniversalContext.class);
        FeedController controller = deletionController(
            context, deletionRequestContext(null, Scope.NONE, withPostingId ? Scope.NONE : Scope.ALL)
        );

        transaction.executeWithoutResult(status -> controller.deleteStories(
            Feed.NEWS, null, receiver, receiverid, withPostingId ? targetId.toString() : null, null, true
        ));

        transaction.executeWithoutResult(status ->
            assertNull(postingRepository.findById(targetId).orElseThrow().getDeletedAt())
        );
        verify(context, times(withPostingId ? 0 : 1)).send(any(StoryDeletedLiberin.class));
        verify(context, never()).send(any(PostingDeletedLiberin.class));
    }

    @ParameterizedTest
    @CsvSource(value = {
        "ID, true, alice_0, null, NONE, NONE, false",
        "ID, true, bob_0, null, NONE, NONE, false",
        "ID, true, alice_0, null, NONE, DELETE_OWN_CONTENT, true",
        "ID, true, alice_0, null, NONE, DELETE_OTHERS_CONTENT, false",
        "ID, true, bob_0, null, NONE, DELETE_OWN_CONTENT, false",
        "ID, true, bob_0, null, NONE, DELETE_OTHERS_CONTENT, true",
        "ID, true, carol_0, null, NONE, DELETE_OTHERS_CONTENT, true",
        "ID, true, alice_0, bob_0, NONE, DELETE_OWN_CONTENT, true",
        "ID, true, alice_0, bob_0, NONE, DELETE_OTHERS_CONTENT, false",
        "ID, true, bob_0, bob_0, DELETE_OWN_CONTENT, NONE, true",
        "ID, true, bob_0, bob_0, DELETE_OTHERS_CONTENT, NONE, false",
        "ID, false, bob_0, bob_0, DELETE_OWN_CONTENT, NONE, false",
        "RECEIVER, false, alice_0, null, NONE, NONE, false",
        "RECEIVER, false, alice_0, null, NONE, DELETE_OWN_CONTENT, true",
        "RECEIVER, false, alice_0, null, NONE, DELETE_OTHERS_CONTENT, false",
        "RECEIVER, false, bob_0, null, NONE, DELETE_OWN_CONTENT, false",
        "RECEIVER, false, bob_0, null, NONE, DELETE_OTHERS_CONTENT, true",
        "ALL, true, alice_0, null, NONE, NONE, false",
        "ALL, true, bob_0, null, NONE, DELETE_OWN_CONTENT, false",
        "ALL, true, bob_0, null, NONE, DELETE_OTHERS_CONTENT, true",
        "ALL, true, alice_0, bob_0, NONE, DELETE_OWN_CONTENT, true",
        "ALL, false, bob_0, bob_0, DELETE_OWN_CONTENT, NONE, false",
        "ALL, false, bob_0, null, NONE, DELETE_OTHERS_CONTENT, true"
    }, nullValues = "null")
    void deletingLastStoriesRequiresPermissionToDeleteThePosting(
        String selector,
        boolean original,
        String owner,
        String client,
        Scope clientScope,
        Scope adminScope,
        boolean allowed
    ) {
        UUID targetId = transaction.execute(status -> {
            Posting target = posting(nodeId);
            target.setOwnerName(owner);
            if (!original) {
                target.setReceiverName("remote_0");
                target.setReceiverEntryId("target");
            }
            story(target, Feed.NEWS, 1);
            story(target, Feed.NEWS, 2);
            // An unrelated unlinked posting must not affect authorization for this deletion.
            posting(nodeId);
            return target.getId();
        });
        RequestContextImpl context = deletionRequestContext(client, clientScope, adminScope);
        UniversalContext universalContext = mock(UniversalContext.class);
        FeedController controller = deletionController(universalContext, context);
        Executable deletion = () -> transaction.executeWithoutResult(status -> controller.deleteStories(
            Feed.NEWS,
            null,
            selector.equals("RECEIVER") ? "remote_0" : null,
            selector.equals("RECEIVER") ? "target" : null,
            selector.equals("ID") ? targetId.toString() : null,
            null,
            true
        ));

        if (allowed) {
            assertDoesNotThrow(deletion);
        } else {
            assertThrows(AuthenticationException.class, deletion);
        }

        transaction.executeWithoutResult(status -> {
            Posting target = postingRepository.findById(targetId).orElseThrow();
            assertNull(target.getDeletedAt());
            assertNull(target.getCurrentRevision().getDeletedAt());
            assertEquals(allowed ? 0 : 2, storyRepository.findByEntryId(nodeId, targetId).size());
            assertEquals(allowed, unlinkedIds().contains(targetId));
        });
        verify(universalContext, never()).send(any(PostingDeletedLiberin.class));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletingAlreadyUnlinkedPostingStillRequiresDeletionPermission(boolean byReceiver) {
        UUID targetId = transaction.execute(status -> {
            Posting target = posting(nodeId);
            target.setReceiverName("remote_0");
            target.setReceiverEntryId("target");
            return target.getId();
        });
        UniversalContext universalContext = mock(UniversalContext.class);
        FeedController controller = deletionController(
            universalContext, deletionRequestContext(null, Scope.NONE, Scope.NONE)
        );

        assertThrows(AuthenticationException.class, () -> transaction.executeWithoutResult(status ->
            controller.deleteStories(
                Feed.NEWS,
                null,
                byReceiver ? "remote_0" : null,
                byReceiver ? "target" : null,
                byReceiver ? null : targetId.toString(),
                null,
                false
            )
        ));

        transaction.executeWithoutResult(status ->
            assertNull(postingRepository.findById(targetId).orElseThrow().getDeletedAt())
        );
        verify(universalContext, never()).send(any(PostingDeletedLiberin.class));
    }

    @Test
    void forbiddenPostingRollsBackTheWholeFeedDeletion() {
        List<UUID> ids = transaction.execute(status -> {
            Posting allowed = posting(nodeId);
            allowed.setOwnerName("alice_0");
            story(allowed, Feed.NEWS, 1);
            Posting forbidden = posting(nodeId);
            forbidden.setOwnerName("bob_0");
            story(forbidden, Feed.NEWS, 2);
            return List.of(allowed.getId(), forbidden.getId());
        });
        FeedController controller = deletionController(
            mock(UniversalContext.class),
            deletionRequestContext(null, Scope.NONE, Scope.DELETE_OWN_CONTENT)
        );

        assertThrows(AuthenticationException.class, () -> transaction.executeWithoutResult(status ->
            controller.deleteStories(Feed.NEWS, null, null, null, null, null, true)
        ));

        transaction.executeWithoutResult(status -> {
            for (UUID id : ids) {
                assertNull(postingRepository.findById(id).orElseThrow().getDeletedAt());
                assertEquals(1, storyRepository.findByEntryId(nodeId, id).size());
            }
        });
    }

    @Test
    void postingDeletePrincipalAlsoRestrictsFeedDeletion() {
        UUID targetId = transaction.execute(status -> {
            Posting target = posting(nodeId);
            target.setParentDeletePrincipal(Principal.NONE);
            story(target, Feed.NEWS, 1);
            return target.getId();
        });
        FeedController controller = deletionController(
            mock(UniversalContext.class),
            deletionRequestContext(null, Scope.NONE, Scope.ALL)
        );

        assertThrows(AuthenticationException.class, () -> transaction.executeWithoutResult(status ->
            controller.deleteStories(Feed.NEWS, null, null, null, targetId.toString(), null, false)
        ));

        transaction.executeWithoutResult(status -> {
            assertNull(postingRepository.findById(targetId).orElseThrow().getDeletedAt());
            assertEquals(1, storyRepository.findByEntryId(nodeId, targetId).size());
        });
    }

    @ParameterizedTest
    @CsvSource({
        "alice_0, NONE, false",
        "alice_0, DELETE_OWN_CONTENT, true",
        "alice_0, DELETE_OTHERS_CONTENT, false",
        "bob_0, DELETE_OWN_CONTENT, false",
        "bob_0, DELETE_OTHERS_CONTENT, true",
        "carol_0, DELETE_OTHERS_CONTENT, true"
    })
    void deletingStoriesAcrossFeedsChecksPostingPermissionsAndRollsBackTogether(
        String owner, Scope adminScope, boolean allowed
    ) {
        UUID targetId = transaction.execute(status -> {
            Posting target = posting(nodeId);
            target.setOwnerName(owner);
            story(target, Feed.NEWS, 1);
            story(target, Feed.TIMELINE, 2);
            Story parent = story(target, Feed.INSTANT, 3);
            parent.addSubstory(story(target, null, 4));
            return target.getId();
        });
        UniversalContext universalContext = mock(UniversalContext.class);
        StoryController controller = storyDeletionController(
            universalContext, deletionRequestContext(null, Scope.NONE, adminScope)
        );
        Executable deletion = () -> transaction.executeWithoutResult(status ->
            controller.deleteStories(null, null, null, targetId.toString(), null, false)
        );

        if (allowed) {
            assertDoesNotThrow(deletion);
        } else {
            assertThrows(AuthenticationException.class, deletion);
        }

        transaction.executeWithoutResult(status -> {
            Posting target = postingRepository.findById(targetId).orElseThrow();
            assertNull(target.getDeletedAt());
            assertNull(target.getCurrentRevision().getDeletedAt());
            List<Story> stories = entityManager.createQuery(
                "select s from Story s where s.nodeId = :nodeId and s.entry.id = :entryId", Story.class
            ).setParameter("nodeId", nodeId).setParameter("entryId", targetId).getResultList();
            assertEquals(allowed ? 0 : 4, stories.size());
        });
        verify(universalContext, never()).send(any(PostingDeletedLiberin.class));
    }

    @ParameterizedTest
    @CsvSource(value = {
        "POSTING_ADDED, null, null, false, null, 2, 2, 2",
        "null, remote_0, null, false, null, 0, 0, 4",
        "null, null, first, false, null, 0, 4, 0",
        "null, null, null, true, null, 0, 4, 4",
        "null, remote_0, first, false, null, 0, 4, 4",
        "null, null, null, false, true, 0, 4, 0",
        "null, null, null, false, false, 4, 0, 4",
        "POSTING_ADDED, remote_0, first, true, true, 2, 4, 4"
    }, nullValues = "null")
    void deletingStoriesAcrossFeedsHonorsEveryFilterAndNodeBoundary(
        StoryType type,
        String receiver,
        String receiverId,
        boolean withPostingId,
        Boolean recommended,
        int remainingFirst,
        int remainingSecond,
        int remainingThird
    ) {
        UUID foreignNodeId = UUID.randomUUID();
        List<UUID> ids = transaction.execute(status -> {
            List<UUID> result = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                UUID tenant = i == 3 ? foreignNodeId : nodeId;
                Posting target = posting(tenant);
                target.setReceiverName(i == 2 ? "other_0" : "remote_0");
                target.setReceiverEntryId(i == 1 ? "second" : "first");
                target.setRecommended(i != 1);
                story(target, Feed.NEWS, 1).setNodeId(tenant);
                story(target, Feed.TIMELINE, 2).setNodeId(tenant);
                Story instant = story(target, Feed.INSTANT, 3);
                instant.setNodeId(tenant);
                instant.setStoryType(StoryType.REACTION_ADDED_POSITIVE);
                Story unpublished = story(target, null, 4);
                unpublished.setNodeId(tenant);
                unpublished.setStoryType(StoryType.REACTION_ADDED_POSITIVE);
                result.add(target.getId());
            }
            return result;
        });
        StoryController controller = storyDeletionController(
            mock(UniversalContext.class),
            deletionRequestContext(null, Scope.NONE, Scope.ALL)
        );

        transaction.executeWithoutResult(status -> controller.deleteStories(
            type, receiver, receiverId, withPostingId ? ids.getFirst().toString() : null, recommended, true
        ));

        transaction.executeWithoutResult(status -> {
            assertEquals(remainingFirst, storyRepository.findByEntryId(nodeId, ids.get(0)).size());
            assertEquals(remainingSecond, storyRepository.findByEntryId(nodeId, ids.get(1)).size());
            assertEquals(remainingThird, storyRepository.findByEntryId(nodeId, ids.get(2)).size());
            assertEquals(4, storyRepository.findByEntryId(foreignNodeId, ids.get(3)).size());
            assertNull(postingRepository.findById(ids.get(3)).orElseThrow().getDeletedAt());
        });
    }

    @Test
    void deletingStoriesAcrossFeedsProcessesMoreThanOneBatch() {
        UUID targetId = transaction.execute(status -> {
            Posting target = posting(nodeId);
            for (int i = 0; i < 501; i++) {
                story(target, i % 2 == 0 ? Feed.NEWS : Feed.INSTANT, i);
            }
            return target.getId();
        });
        StoryController controller = storyDeletionController(
            mock(UniversalContext.class),
            deletionRequestContext(null, Scope.NONE, Scope.ALL)
        );

        transaction.executeWithoutResult(status ->
            controller.deleteStories(null, null, null, targetId.toString(), null, false)
        );

        transaction.executeWithoutResult(status -> {
            assertTrue(storyRepository.findByEntryId(nodeId, targetId).isEmpty());
            assertNull(postingRepository.findById(targetId).orElseThrow().getDeletedAt());
        });
    }

    @ParameterizedTest
    @CsvSource(value = {
        "alice_0, null, NONE, NONE, false",
        "alice_0, null, NONE, DELETE_OWN_CONTENT, true",
        "alice_0, null, NONE, DELETE_OTHERS_CONTENT, false",
        "bob_0, null, NONE, DELETE_OWN_CONTENT, false",
        "bob_0, null, NONE, DELETE_OTHERS_CONTENT, true",
        "carol_0, null, NONE, DELETE_OTHERS_CONTENT, true",
        "alice_0, bob_0, NONE, DELETE_OWN_CONTENT, true",
        "alice_0, bob_0, NONE, DELETE_OTHERS_CONTENT, false",
        "bob_0, bob_0, DELETE_OWN_CONTENT, NONE, true",
        "bob_0, bob_0, DELETE_OTHERS_CONTENT, NONE, false"
    }, nullValues = "null")
    void deletingSingleStoryChecksPostingPermissionsAndLeavesThePostingForCleanup(
        String owner, String client, Scope clientScope, Scope adminScope, boolean allowed
    ) {
        UUID[] ids = transaction.execute(status -> {
            Posting target = posting(nodeId);
            target.setOwnerName(owner);
            Story story = story(target, Feed.NEWS, 1);
            posting(nodeId);
            return new UUID[]{target.getId(), story.getId()};
        });
        RequestContextImpl context = deletionRequestContext(client, clientScope, adminScope);
        UniversalContext universalContext = mock(UniversalContext.class);
        StoryController controller = storyDeletionController(universalContext, context);

        if (allowed) {
            assertDoesNotThrow(() -> controller.delete(ids[1].toString()));
        } else {
            assertThrows(AuthenticationException.class, () -> controller.delete(ids[1].toString()));
        }

        transaction.executeWithoutResult(status -> {
            Posting target = postingRepository.findById(ids[0]).orElseThrow();
            assertNull(target.getDeletedAt());
            assertNull(target.getCurrentRevision().getDeletedAt());
            assertNull(target.getDeadline());
            assertEquals(!allowed, entityManager.find(Story.class, ids[1]) != null);
            assertEquals(allowed ? 2 : 1, unlinkedIds().size());
        });
        assertEquals(allowed ? 1 : 0, context.getAfterCommitLiberins().stream()
            .filter(StoryDeletedLiberin.class::isInstance).count());
        verify(universalContext, never()).send(any(PostingDeletedLiberin.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"STORY", "UNPUBLISHED_STORY", "LINK", "HISTORICAL_LINK", "MEDIA"})
    void deletingSingleStoryWithoutDeleteScopePreservesAReferencedPosting(String reference) {
        UUID[] ids = transaction.execute(status -> {
            Posting target = posting(nodeId);
            Story story = story(target, Feed.NEWS, 1);
            addReference(target, reference);
            return new UUID[]{target.getId(), story.getId()};
        });
        UniversalContext universalContext = mock(UniversalContext.class);
        StoryController controller = storyDeletionController(
            universalContext, deletionRequestContext(null, Scope.NONE, Scope.NONE)
        );

        assertDoesNotThrow(() -> controller.delete(ids[1].toString()));

        transaction.executeWithoutResult(status -> {
            assertNull(entityManager.find(Story.class, ids[1]));
            assertNull(postingRepository.findById(ids[0]).orElseThrow().getDeletedAt());
        });
        verify(universalContext, never()).send(any(PostingDeletedLiberin.class));
    }

    @Test
    void deletingSingleStoryRespectsTheEffectivePostingDeletePrincipal() {
        UUID[] ids = transaction.execute(status -> {
            Posting target = posting(nodeId);
            target.setParentDeletePrincipal(Principal.NONE);
            return new UUID[]{target.getId(), story(target, Feed.NEWS, 1).getId()};
        });
        StoryController controller = storyDeletionController(
            mock(UniversalContext.class),
            deletionRequestContext(null, Scope.NONE, Scope.ALL)
        );

        assertThrows(AuthenticationException.class, () -> controller.delete(ids[1].toString()));

        transaction.executeWithoutResult(status -> {
            assertNotNull(entityManager.find(Story.class, ids[1]));
            assertNull(postingRepository.findById(ids[0]).orElseThrow().getDeletedAt());
        });
    }

    @Test
    void basicStoryDeletionDoesNotDeleteTheUnlinkedPostingOrRequireDeleteScope() {
        UUID[] ids = transaction.execute(status -> {
            Posting target = posting(nodeId);
            return new UUID[]{target.getId(), story(target, Feed.NEWS, 1).getId()};
        });
        UniversalContext universalContext = mock(UniversalContext.class);
        StoryOperations operations = deletionOperations(
            universalContext, deletionRequestContext(null, Scope.NONE, Scope.NONE)
        );

        transaction.executeWithoutResult(status -> operations.delete(entityManager.find(Story.class, ids[1])));

        transaction.executeWithoutResult(status -> {
            assertNull(entityManager.find(Story.class, ids[1]));
            assertNull(postingRepository.findById(ids[0]).orElseThrow().getDeletedAt());
            assertTrue(unlinkedIds().contains(ids[0]));
        });
        verify(universalContext, never()).isPrincipal(any(), any(), any());
        verify(universalContext, never()).send(any(PostingDeletedLiberin.class));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void periodicCleanupDeletesPostingLeftAfterStoryDeletion(boolean sharedMedia) {
        record Targets(UUID posting, UUID publication, UUID media, UUID child, UUID childPublication) {
        }
        Targets ids = transaction.execute(status -> {
            Posting target = posting(nodeId);
            MediaFileOwner media = mediaOwner();
            media.setUnrestricted(true);
            entityManager.persist(new EntryAttachment(target.getCurrentRevision(), media, 0));
            Posting child = posting(nodeId);
            child.setParentMediaEntry(target);
            child.setParentMedia(media);
            if (sharedMedia) {
                Posting retained = posting(nodeId);
                story(retained, Feed.TIMELINE, 3);
                entityManager.persist(new EntryAttachment(retained.getCurrentRevision(), media, 0));
            }
            return new Targets(
                target.getId(),
                story(target, Feed.NEWS, 1).getId(),
                media.getId(),
                child.getId(),
                story(child, Feed.NEWS, 2).getId()
            );
        });
        UniversalContext deletionContext = mock(UniversalContext.class);
        StoryController controller = storyDeletionController(
            deletionContext, deletionRequestContext(null, Scope.NONE, Scope.ALL)
        );

        controller.delete(ids.publication().toString());

        transaction.executeWithoutResult(status -> {
            assertNull(entityManager.find(Story.class, ids.publication()));
            assertNull(postingRepository.findById(ids.posting()).orElseThrow().getDeletedAt());
        });
        verify(deletionContext, never()).send(any(PostingDeletedLiberin.class));

        UniversalContext cleanupContext = mock(UniversalContext.class);
        cleanupOperations(cleanupContext).purgeUnlinked();

        transaction.executeWithoutResult(status -> {
            for (UUID postingId : List.of(ids.posting(), ids.child())) {
                Posting deleted = postingRepository.findById(postingId).orElseThrow();
                assertNotNull(deleted.getDeletedAt());
                assertNotNull(deleted.getCurrentRevision().getDeletedAt());
                assertNotNull(deleted.getDeadline());
            }
            assertEquals(sharedMedia, entityManager.find(MediaFileOwner.class, ids.media()).isUnrestricted());
            assertNull(entityManager.find(Story.class, ids.childPublication()));
        });
        var captor = ArgumentCaptor.forClass(PostingDeletedLiberin.class);
        verify(cleanupContext, times(2)).send(captor.capture());
        assertEquals(Set.of(ids.posting(), ids.child()), captor.getAllValues().stream()
            .map(PostingDeletedLiberin::getPosting).map(Entry::getId).collect(Collectors.toSet()));
    }

    @Test
    void unlinkedPostingPagesIncludeTheMinimumUuidAndExcludeTheCursor() {
        transaction.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Posting first = new Posting();
            first.setId(new UUID(0, 0));
            first.setNodeId(nodeId);
            entityManager.persist(first);
            Posting next = posting(nodeId);

            assertEquals(List.of(first.getId()), postingRepository.findUnlinkedIdsForUpdate(nodeId, null, 1));
            assertEquals(List.of(next.getId()), postingRepository.findUnlinkedIdsForUpdate(nodeId, first.getId(), 1));
            assertTrue(postingRepository.findUnlinkedIdsForUpdate(nodeId, next.getId(), 1).isEmpty());
        });
    }

    @Test
    void savedFeedsKeepOnlyTheFirstPublicationPerPostingEvenAcrossRequests() {
        var context = mock(UniversalContext.class);
        var publications = publicationOperations(context);
        var favorites = new StoryAttributes();
        favorites.setFeedName("favorites");
        favorites.setRead(true);
        var later = new StoryAttributes();
        later.setFeedName("read-later");
        var timeline = new StoryAttributes();
        timeline.setFeedName(Feed.TIMELINE);
        UUID id = transaction.execute(status -> {
            Posting target = posting(nodeId);
            publications.publish(target, List.of(favorites, favorites, later, later, timeline, timeline));
            return target.getId();
        });

        favorites.setRead(false);
        transaction.executeWithoutResult(status ->
            publications.publish(postingRepository.findById(id).orElseThrow(), List.of(favorites, later), true)
        );
        transaction.executeWithoutResult(status -> {
            assertEquals(1, storyRepository.countInFeed(nodeId, "favorites"));
            assertEquals(1, storyRepository.countInFeed(nodeId, "read-later"));
            assertEquals(0, storyRepository.countNotRead(nodeId, "favorites"));
            assertEquals(2, storyRepository.countInFeed(nodeId, Feed.TIMELINE));
        });
    }

    private StoryOperations publicationOperations(UniversalContext context) {
        when(context.nodeId()).thenReturn(nodeId);
        var publications = new StoryOperations();
        ReflectionTestUtils.setField(publications, "universalContext", context);
        ReflectionTestUtils.setField(publications, "entityManager", entityManager);
        ReflectionTestUtils.setField(publications, "storyRepository", storyRepository);
        ReflectionTestUtils.setField(publications, "sheriffUserListOperations", mock(SheriffUserListOperations.class));
        ReflectionTestUtils.setField(
            publications, "recommendationLanguageOperations", mock(RecommendationLanguageOperations.class)
        );
        return publications;
    }

    @Nested
    class ReadLater {

        private final Options options = mock(Options.class);
        private final UniversalContext context = mock(UniversalContext.class);
        private final ReadLaterOperations reminders = new ReadLaterOperations();
        private final StoryController controller = new StoryController();

        @BeforeEach
        void configureReminders() {
            when(context.getOptions()).thenReturn(options);
            when(options.nodeId()).thenReturn(nodeId);
            when(options.getString("read-later.remind.mode")).thenReturn("increasing");
            when(options.getDuration("read-later.remind.after")).thenReturn(ExtendedDuration.parse("1d"));
            when(options.getDuration("read-later.remind.until")).thenReturn(ExtendedDuration.parse("730d"));
            var domains = mock(Domains.class);
            when(domains.getWarmDomainNames()).thenReturn(List.of("local.example"));
            when(domains.getDomainOptions("local.example")).thenReturn(options);
            ReflectionTestUtils.setField(reminders, "requestCounter", mock(RequestCounter.class));
            ReflectionTestUtils.setField(reminders, "domains", domains);
            ReflectionTestUtils.setField(reminders, "universalContext", context);
            ReflectionTestUtils.setField(reminders, "storyRepository", storyRepository);
            ReflectionTestUtils.setField(reminders, "storyOperations", publicationOperations(context));
            ReflectionTestUtils.setField(reminders, "tx", createTransaction(context));
            ReflectionTestUtils.setField(controller, "requestContext", requestContext);
            ReflectionTestUtils.setField(controller, "storyRepository", storyRepository);
            ReflectionTestUtils.setField(controller, "readLaterOperations", reminders);
        }

        private void changeReminders(String id, boolean enabled) {
            var settings = new StoryReadLaterSettings();
            settings.setEnableReminders(enabled);
            transaction.executeWithoutResult(status ->
                assertEquals(Result.OK, controller.putReadLaterSettings(id, settings))
            );
        }

        private StoryInfo storyInfo(Story story) {
            return StoryInfoUtil.build(story, AccessCheckers.ADMIN, ignored -> null, null);
        }

        @Test
        void remindersTrackTheSaveMomentAndKeepOnlyTheDateWhenThePostingIsRemovedAndSavedAgain() {
            UUID postingId = pickedPosting();
            UUID savedId = transaction.execute(status -> {
                Posting post = postingRepository.findById(postingId).orElseThrow();
                story(post, Feed.NEWS, 1);
                Story saved = story(post, Feed.READ_LATER, 2);
                saved.setCreatedAt(Timestamp.from(Instant.now().minus(Duration.ofDays(3))));
                saved.setPublishedAt(Util.toTimestamp(1_700_000_000L));
                return saved.getId();
            });

            reminders.remind();
            var added = ArgumentCaptor.forClass(StoryAddedLiberin.class);
            verify(context).send(added.capture());
            var event = new StoryAddedEvent(added.getValue().getStory(), true, null);
            assertEquals(2L, event.getReadLater().getMoment());

            UUID reminderId = transaction.execute(status -> {
                Story saved = storyRepository.findById(savedId).orElseThrow();
                var news = storyRepository.findFullByFeedAndTypeAndEntryId(
                    nodeId, Feed.NEWS, StoryType.POSTING_ADDED, postingId
                );
                assertEquals(2, news.size());
                assertNull(storyInfo(saved).getReadLater());
                assertNull(storyInfo(news.getLast()).getReadLater());
                var readLater = storyInfo(news.getFirst()).getReadLater();
                assertNotNull(readLater);
                assertEquals(savedId.toString(), readLater.getStoryId());
                assertEquals(2L, readLater.getMoment());
                assertEquals(1_700_000_000L, readLater.getSavedAt());
                saved.setMoment(1_700_000_000_123L);
                return news.getFirst().getId();
            });

            transaction.executeWithoutResult(status -> {
                Story reminder = storyRepository.findByNodeIdAndId(nodeId, reminderId).orElseThrow();
                assertEquals(1_700_000_000_123L, storyInfo(reminder).getReadLater().getMoment());
                storyRepository.delete(storyRepository.findById(savedId).orElseThrow());
            });
            transaction.executeWithoutResult(status ->
                story(postingRepository.findById(postingId).orElseThrow(), Feed.READ_LATER, 3)
            );
            transaction.executeWithoutResult(status -> {
                var readLater = storyInfo(storyRepository.findById(reminderId).orElseThrow()).getReadLater();
                assertNotNull(readLater);
                assertNull(readLater.getStoryId());
                assertNull(readLater.getMoment());
                assertEquals(1_700_000_000L, readLater.getSavedAt());
            });
        }

        @Test
        void disablingAndReenablingAStoryPreservesItsScheduleProgress() {
            String id = transaction.execute(status -> {
                Story save = story(posting(nodeId), Feed.READ_LATER, 1);
                save.setCreatedAt(Timestamp.from(Instant.now().minus(Duration.ofDays(5))));
                return save.getId().toString();
            });
            reminders.remind();
            changeReminders(id, false);
            changeReminders(id, false);
            var updated = ArgumentCaptor.forClass(StoryUpdatedLiberin.class);
            verify(context).send(updated.capture());
            assertEquals(UUID.fromString(id), updated.getValue().getStoryId());
            transaction.executeWithoutResult(status -> {
                assertFalse(controller.getReadLaterSettings(id).isEnableReminders());
                Story save = storyRepository.findById(UUID.fromString(id)).orElseThrow();
                assertFalse(storyInfo(save).getEnableReminders());
                assertNull(save.getNextReminderAt());
                assertEquals(1, save.getReminderStep());
            });
            when(options.getDuration("read-later.remind.after")).thenReturn(ExtendedDuration.parse("1h"));
            reminders.remind();
            transaction.executeWithoutResult(status ->
                assertNull(storyRepository.findById(UUID.fromString(id)).orElseThrow().getNextReminderAt())
            );

            changeReminders(id, true);
            transaction.executeWithoutResult(status -> {
                assertTrue(controller.getReadLaterSettings(id).isEnableReminders());
                Story save = storyRepository.findById(UUID.fromString(id)).orElseThrow();
                assertTrue(storyInfo(save).getEnableReminders());
                assertEquals(1, save.getReminderStep());
                assertEquals(
                    save.getLastRemindedAt().toInstant().plusMillis(5_824_800),
                    save.getNextReminderAt().toInstant()
                );
            });
        }

        @Test
        void disabledSaveSkipsRegularRemindersButStillGetsTheFinalOne() {
            when(options.getBool("read-later.delete-outdated")).thenReturn(true);
            String id = transaction.execute(status -> {
                Story save = story(posting(nodeId), Feed.READ_LATER, 1);
                save.setCreatedAt(Timestamp.from(Instant.now().minus(Duration.ofDays(3))));
                save.setPublishedAt(Util.toTimestamp(1_700_000_000L));
                return save.getId().toString();
            });
            changeReminders(id, false);
            reminders.remind();
            transaction.executeWithoutResult(status -> {
                assertFalse(controller.getReadLaterSettings(id).isEnableReminders());
                assertEquals(0, storyRepository.countInFeed(nodeId, Feed.NEWS));
            });
            when(options.getDuration("read-later.remind.until")).thenReturn(ExtendedDuration.parse("1d"));
            reminders.remind();
            reminders.remind();
            transaction.executeWithoutResult(status -> {
                assertEquals(0, storyRepository.countInFeed(nodeId, Feed.READ_LATER));
                var news = storyRepository.findByFeed(nodeId, Feed.NEWS, PageRequest.ofSize(2));
                assertEquals(1, news.size());
                var readLater = storyInfo(news.getFirst()).getReadLater();
                assertNotNull(readLater);
                assertNull(readLater.getStoryId());
                assertNull(readLater.getMoment());
                assertEquals(1_700_000_000L, readLater.getSavedAt());
            });
            var added = ArgumentCaptor.forClass(StoryAddedLiberin.class);
            verify(context).send(added.capture());
            var event = new StoryAddedEvent(added.getValue().getStory(), true, null);
            var json = new ObjectMapper().valueToTree(event).path("readLater");
            assertEquals(1_700_000_000L, json.path("savedAt").asLong());
            assertFalse(json.has("storyId"));
            assertFalse(json.has("moment"));
        }

        @Test
        void otherFeedsIgnoreReadLaterSettingsAndOtherNodesCannotAccessThem() {
            String id = transaction.execute(status -> story(posting(nodeId), Feed.FAVORITES, 1).getId().toString());
            changeReminders(id, false);
            transaction.executeWithoutResult(status -> {
                Story favorite = storyRepository.findById(UUID.fromString(id)).orElseThrow();
                assertTrue(favorite.isRemindersEnabled());
                assertNull(favorite.getReminderStep());
                assertFalse(controller.getReadLaterSettings(id).isEnableReminders());
            });
            changeReminders(id, true);
            transaction.executeWithoutResult(status ->
                assertFalse(controller.getReadLaterSettings(id).isEnableReminders())
            );

            when(requestContext.nodeId()).thenReturn(UUID.randomUUID());
            transaction.executeWithoutResult(status ->
                assertThrows(ObjectNotFoundFailure.class, () -> controller.getReadLaterSettings(id))
            );
            assertThrows(ObjectNotFoundFailure.class, () -> changeReminders(id, false));
        }

        @Test
        void missedIntervalsProduceOneFreshPublicationAndChangesRescheduleFromLastReminder() {
            UUID id = pickedPosting();
            UUID savedId = transaction.execute(status -> {
                Posting post = postingRepository.findById(id).orElseThrow();
                story(post, Feed.NEWS, 1);
                Story saved = story(post, Feed.READ_LATER, 2);
                saved.setCreatedAt(Timestamp.from(Instant.now().minus(Duration.ofDays(5))));
                saved.setRead(true);
                saved.setViewed(true);
                return saved.getId();
            });

            reminders.remind();
            reminders.remind();
            transaction.executeWithoutResult(status -> {
                Story saved = storyRepository.findById(savedId).orElseThrow();
                assertTrue(saved.isRead());
                assertTrue(saved.isViewed());
                assertEquals(1, saved.getReminderStep());
                Duration nextInterval = Duration.ofDays(1).multipliedBy(1618).dividedBy(1000);
                assertEquals(
                    saved.getLastRemindedAt().toInstant().plus(nextInterval),
                    saved.getNextReminderAt().toInstant()
                );
                var news = storyRepository.findFullByFeedAndTypeAndEntryId(
                    nodeId, Feed.NEWS, StoryType.POSTING_ADDED, id
                );
                assertEquals(2, news.size());
                Story reminder = news.getFirst();
                assertFalse(reminder.isRead());
                assertFalse(reminder.isViewed());
                assertEquals("remote_0", reminder.getRemoteNodeName());
                assertEquals("original", reminder.getRemotePostingId());
            });

            when(options.getString("read-later.remind.mode")).thenReturn("none");
            reminders.remind();
            transaction.executeWithoutResult(status -> {
                Story saved = storyRepository.findById(savedId).orElseThrow();
                assertEquals(1, saved.getReminderStep());
                assertNull(saved.getNextReminderAt());
            });
            when(options.getString("read-later.remind.mode")).thenReturn("increasing");
            when(options.getDuration("read-later.remind.after")).thenReturn(ExtendedDuration.parse("2h"));
            reminders.remind();
            transaction.executeWithoutResult(status -> {
                Story saved = storyRepository.findById(savedId).orElseThrow();
                assertEquals(1, saved.getReminderStep());
                Duration nextInterval = Duration.ofHours(2).multipliedBy(1618).dividedBy(1000);
                assertEquals(
                    saved.getLastRemindedAt().toInstant().plus(nextInterval),
                    saved.getNextReminderAt().toInstant()
                );
            });
            when(options.getString("read-later.remind.mode")).thenReturn("fixed");
            reminders.remind();
            transaction.executeWithoutResult(status -> {
                Story saved = storyRepository.findById(savedId).orElseThrow();
                assertEquals(0, saved.getReminderStep());
                assertEquals(
                    saved.getLastRemindedAt().toInstant().plus(Duration.ofHours(2)),
                    saved.getNextReminderAt().toInstant()
                );
            });
            verify(context).send(any(StoryAddedLiberin.class));
        }

        @Test
        void expirationOnlyRemovesTheSaveTogetherWithTheFinalReminder() {
            when(options.getString("read-later.remind.mode")).thenReturn("none");
            reminders.remind();
            UUID id = transaction.execute(status -> {
                Posting post = posting(nodeId);
                story(post, Feed.FAVORITES, 1);
                Story saved = story(post, Feed.READ_LATER, 2);
                saved.setCreatedAt(Timestamp.from(Instant.now().minus(Duration.ofDays(3))));
                return post.getId();
            });
            reminders.remind();
            when(options.getDuration("read-later.remind.until")).thenReturn(ExtendedDuration.parse("1d"));
            reminders.remind();
            transaction.executeWithoutResult(status -> {
                assertEquals(1, storyRepository.countInFeed(nodeId, Feed.READ_LATER));
                assertEquals(0, storyRepository.countInFeed(nodeId, Feed.NEWS));
            });

            when(options.getBool("read-later.delete-outdated")).thenReturn(true);
            doThrow(new IllegalStateException("Simulated failure")).doNothing()
                .when(context).send(any(StoryDeletedLiberin.class));
            reminders.remind();
            transaction.executeWithoutResult(status -> {
                assertEquals(1, storyRepository.countInFeed(nodeId, Feed.READ_LATER));
                assertEquals(0, storyRepository.countInFeed(nodeId, Feed.NEWS));
            });
            reminders.remind();
            reminders.remind();
            transaction.executeWithoutResult(status -> {
                assertEquals(0, storyRepository.countInFeed(nodeId, Feed.READ_LATER));
                assertEquals(1, storyRepository.countInFeed(nodeId, Feed.FAVORITES));
                assertEquals(
                    1, storyRepository.countByFeedAndTypeAndEntryId(nodeId, Feed.NEWS, StoryType.POSTING_ADDED, id)
                );
            });
        }

        @Test
        void schedulingUsesAnExclusiveMomentCursorAndBreaksReminderTiesInFeedOrder() {
            transaction.executeWithoutResult(status -> {
                Timestamp now = Util.now();
                for (long moment : List.of(30L, -10L, 0L, 20L)) {
                    story(posting(nodeId), Feed.READ_LATER, moment).setNextReminderAt(now);
                }
                var page = PageRequest.ofSize(2);
                var saves = storyRepository.findReadLaterToSchedule(nodeId, true, 0, page);
                assertEquals(List.of(20L, 30L), saves.stream().map(Story::getMoment).toList());
                var due = storyRepository.findDueReadLaterForUpdate(nodeId, now, page);
                assertEquals(List.of(-10L, 0L), due.stream().map(Story::getMoment).toList());
            });
        }

        @Test
        void newlySavedStoriesAndChangesToTheFirstIntervalAreProcessedAcrossBatches() {
            reminders.remind();
            transaction.executeWithoutResult(status -> {
                for (int i = 0; i < 101; i++) {
                    story(posting(nodeId), Feed.READ_LATER, i);
                }
            });
            reminders.remind();
            assertFirstInterval(Duration.ofDays(1));
            when(options.getDuration("read-later.remind.after")).thenReturn(ExtendedDuration.parse("3h"));
            reminders.remind();
            assertFirstInterval(Duration.ofHours(3));
        }

        private void assertFirstInterval(Duration interval) {
            transaction.executeWithoutResult(status -> {
                var saves = storyRepository.findByFeedAndType(nodeId, Feed.READ_LATER, StoryType.POSTING_ADDED);
                assertEquals(101, saves.size());
                for (Story save : saves) {
                    assertEquals(0, save.getReminderStep());
                    assertEquals(save.getCreatedAt().toInstant().plus(interval), save.getNextReminderAt().toInstant());
                }
            });
        }

    }

    @Test
    void savedFeedAcceptsConcurrentSavesWithoutDuplicatingTheStory() throws Exception {
        var publications = publicationOperations(mock(UniversalContext.class));
        UUID id = transaction.execute(status -> posting(nodeId).getId());
        var saved = new StoryAttributes();
        saved.setFeedName("favorites");
        Runnable save = () -> publications.publish(postingRepository.findById(id).orElseThrow(), List.of(saved), true);
        runOverlappingTransactions(save, save);
        transaction.executeWithoutResult(status -> assertEquals(1, storyRepository.countInFeed(nodeId, "favorites")));
    }

    @Test
    void savedFeedRejectsPostingDeletedWhileWaitingForTheLock() throws Exception {
        var context = mock(UniversalContext.class);
        PostingOperations cleanup = cleanupOperations(context);
        PostingController controller = new PostingController();
        ReflectionTestUtils.setField(controller, "postingRepository", postingRepository);
        ReflectionTestUtils.setField(controller, "entityManager", entityManager);
        ReflectionTestUtils.setField(controller, "requestContext", requestContext);
        ReflectionTestUtils.setField(controller, "storyOperations", publicationOperations(context));
        ReflectionTestUtils.setField(controller, "blockedUserOperations", mock(BlockedUserOperations.class));
        when(requestContext.isAdmin(Scope.UPDATE_FEEDS)).thenReturn(true);
        var saved = new StoryAttributes();
        saved.setFeedName("favorites");
        var attributes = new PostingRepublishAttributes();
        attributes.setPublications(List.of(saved));
        UUID id = pickedPosting();

        runOverlappingTransactions(
            () -> cleanup.deletePickedPosting(postingRepository.findById(id).orElseThrow()),
            () -> assertThrows(ObjectNotFoundFailure.class, () -> controller.republish(id.toString(), attributes))
        );
        transaction.executeWithoutResult(status -> assertEquals(0, storyRepository.countInFeed(nodeId, "favorites")));
    }

    private UUID pickedPosting() {
        return transaction.execute(status -> {
            Posting target = posting(nodeId);
            target.setReceiverName("remote_0");
            target.setReceiverEntryId("original");
            target.setViewPrincipal(Principal.PUBLIC);
            return target.getId();
        });
    }

    @Test
    void cachedPostingLookupReturnsOnlyTheLocalCopyWithItsLinksAndVisibleFeeds() {
        var controller = new RemotePostingController();
        ReflectionTestUtils.setField(controller, "requestContext", requestContext);
        ReflectionTestUtils.setField(controller, "postingRepository", postingRepository);
        ReflectionTestUtils.setField(controller, "postingInfoOperations", postingInfoOperations);
        UUID id = pickedPosting();
        UUID linkedId = transaction.execute(status -> {
            Posting copy = postingRepository.findById(id).orElseThrow();
            story(copy, Feed.FAVORITES, 1);
            Posting target = posting(nodeId);
            link(copy, target);
            return target.getId();
        });

        transaction.executeWithoutResult(status -> {
            assertThrows(ObjectNotFoundFailure.class, () -> controller.getCached("other_0", "original"));
            PostingInfo info = controller.getCached("remote_0", "original");
            assertEquals(id.toString(), info.getId());
            assertEquals("remote_0", info.getReceiverName());
            assertEquals("original", info.getReceiverPostingId());
            assertEquals("posting", info.getBody().getText());
            assertEquals(linkedId.toString(), info.getLinkedPostings().getFirst().getId());
            assertNull(info.getFeedReferences());
        });
        doAnswer(invocation -> AccessCheckers.ADMIN.isPrincipal(invocation.getArgument(0), invocation.getArgument(1)))
            .when(requestContext).isPrincipal(any(), any());
        transaction.executeWithoutResult(status -> {
            PostingInfo info = controller.getCached("remote_0", "original");
            assertEquals(Feed.FAVORITES, info.getFeedReferences().getFirst().getFeedName());
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"favorites", "read-later"})
    void savedPostingSurvivesOriginalDeletionAfterSaveCommits(String feedName) {
        PostingOperations cleanup = cleanupOperations(mock(UniversalContext.class));
        UUID id = pickedPosting();
        transaction.executeWithoutResult(status -> story(postingRepository.findById(id).orElseThrow(), feedName, 1));

        transaction.executeWithoutResult(status ->
            cleanup.deletePickedPosting(postingRepository.findById(id).orElseThrow())
        );

        assertSavedPostingRetained(id, feedName);
    }

    @ParameterizedTest
    @ValueSource(strings = {"favorites", "read-later"})
    void savedPostingSurvivesConcurrentOriginalDeletionAndCleanup(String feedName) throws Exception {
        var context = mock(UniversalContext.class);
        PostingOperations cleanup = cleanupOperations(context);
        var publications = publicationOperations(context);
        UUID id = pickedPosting();
        var saved = new StoryAttributes();
        saved.setFeedName(feedName);

        runOverlappingTransactions(
            () -> publications.publish(postingRepository.findById(id).orElseThrow(), List.of(saved), true),
            () -> cleanup.deletePickedPosting(postingRepository.findById(id).orElseThrow())
        );

        cleanup.purgeUnlinked();
        assertSavedPostingRetained(id, feedName);
    }

    private void assertSavedPostingRetained(UUID id, String feedName) {
        transaction.executeWithoutResult(status -> {
            Posting retained = postingRepository.findByNodeIdAndId(nodeId, id).orElseThrow();
            assertEquals(Principal.ADMIN, retained.getViewPrincipal());
            assertNotNull(retained.getReceiverDeletedAt());
            assertNull(retained.getDeadline());
            assertEquals("{\"text\":\"posting\"}", retained.getCurrentRevision().getBody());
            assertEquals(
                1, storyRepository.countByFeedAndTypeAndEntryId(nodeId, feedName, StoryType.POSTING_ADDED, id)
            );
        });
    }

    private void runOverlappingTransactions(Runnable first, Runnable second) throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            var pending = transaction.execute(status -> {
                first.run();
                var task = executor.submit(() -> transaction.executeWithoutResult(other -> second.run()));
                await().pollInSameThread().atMost(Duration.ofSeconds(10)).until(() ->
                    task.isDone() || anotherTransactionIsWaiting()
                );
                return task;
            });
            pending.get(10, TimeUnit.SECONDS);
        }
    }

    private boolean anotherTransactionIsWaiting() {
        return (boolean) entityManager.createNativeQuery(
            "select exists(select 1 from pg_locks where not granted and pg_backend_pid() = any(pg_blocking_pids(pid)))"
        ).getSingleResult();
    }

    @Test
    void periodicCleanupKeepsPostingWhenAConcurrentStoryInsertionCommits() throws Exception {
        UUID targetId = transaction.execute(status -> posting(nodeId).getId());
        UniversalContext context = mock(UniversalContext.class);
        PostingOperations cleanup = cleanupOperations(context);

        try (var executor = Executors.newSingleThreadExecutor()) {
            var cleaning = transaction.execute(status -> {
                story(entityManager.getReference(Posting.class, targetId), Feed.NEWS, 1);
                entityManager.flush();
                var task = executor.submit(cleanup::purgeUnlinked);
                // Commit the new reference once cleanup has reached this transaction's row lock.
                await().pollInSameThread().atMost(Duration.ofSeconds(10)).until(() ->
                    task.isDone() || anotherTransactionIsWaiting()
                );
                return task;
            });
            cleaning.get(10, TimeUnit.SECONDS);
        }

        transaction.executeWithoutResult(status ->
            assertNull(entityManager.find(Posting.class, targetId).getDeletedAt())
        );
        verify(context, never()).send(any(PostingDeletedLiberin.class));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void periodicCleanupProcessesTheWholeBacklogWithBoundedTransactionsAndFlushes(boolean withMedia) {
        Set<UUID> ids = transaction.execute(status -> {
            Set<UUID> unlinked = new HashSet<>();
            for (int i = 0; i < 125; i++) {
                Posting parent = posting(nodeId);
                unlinked.add(parent.getId());
                if (withMedia) {
                    MediaFileOwner owner = mediaOwner();
                    entityManager.persist(new EntryAttachment(parent.getCurrentRevision(), owner, 0));
                    Posting child = posting(nodeId);
                    child.setParentMediaEntry(parent);
                    child.setParentMedia(owner);
                    story(child, Feed.NEWS, i + 1);
                    unlinked.add(child.getId());
                }
            }
            return unlinked;
        });
        UniversalContext context = mock(UniversalContext.class);
        PostingOperations cleanup = cleanupOperations(context);
        var statistics = factory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        cleanup.purgeUnlinked();

        long transactions = statistics.getSuccessfulTransactionCount();
        assertTrue(transactions > 1 && transactions < ids.size(), "Cleanup transactions: " + transactions);
        assertTrue(statistics.getFlushCount() <= transactions * 4, "Flushes: " + statistics.getFlushCount());
        long queries = statistics.getQueryExecutionCount();
        assertTrue(queries <= transactions * 6, "Queries: " + queries);
        assertEquals(2L * ids.size() + (withMedia ? 125 : 0), statistics.getEntityUpdateCount());
        var captor = ArgumentCaptor.forClass(PostingDeletedLiberin.class);
        verify(context, times(ids.size())).send(captor.capture());
        assertEquals(ids, captor.getAllValues().stream().map(PostingDeletedLiberin::getPosting)
            .map(Entry::getId).collect(Collectors.toSet()));
    }

    @Test
    void purgeCommitsExpiredPostingsInBatchesAndPreservesLinksFromRetainedPostings() {
        UUID linkId = transaction.execute(status -> {
            Posting source = posting(nodeId);
            source.setDeadline(Util.farFuture());
            for (int i = 0; i < 200; i++) {
                expiredPosting();
            }
            return link(source, expiredPosting()).getId();
        });
        var remaining = new ArrayList<Long>();
        UniversalContext context = mock(UniversalContext.class);
        doAnswer(invocation -> {
            remaining.add(entityManager.createQuery("""
                select count(p) from Posting p where p.nodeId = ?1 and p.deadline < ?2
                """, Long.class).setParameter(1, nodeId).setParameter(2, Util.now()).getSingleResult());
            return null;
        }).when(context).commitLiberins();
        var controller = new DeletedPostingController();
        ReflectionTestUtils.setField(controller, "requestCounter", mock(RequestCounter.class));
        ReflectionTestUtils.setField(controller, "postingRepository", postingRepository);
        ReflectionTestUtils.setField(controller, "tx", createTransaction(context));

        controller.purgeExpired();

        assertEquals(List.of(101L, 1L, 0L), remaining);
        assertNull(linkedEntryRepository.findById(linkId).orElseThrow().getLinkedEntry());
    }

    private Posting expiredPosting() {
        Posting posting = posting(nodeId);
        posting.setDeletedAt(Util.farPast());
        posting.setDeadline(Util.farPast());
        return posting;
    }

    private Transaction createTransaction(UniversalContext context) {
        Transaction tx = new Transaction();
        ReflectionTestUtils.setField(tx, "txManager", new JpaTransactionManager(factory));
        ReflectionTestUtils.setField(tx, "universalContext", context);
        return tx;
    }

    private PostingOperations cleanupOperations(UniversalContext cleanupContext) {
        when(cleanupContext.nodeId()).thenReturn(nodeId);
        Options options = mock(Options.class);
        when(options.getDuration("posting.deleted.lifetime")).thenReturn(new ExtendedDuration(Duration.ofDays(7)));
        when(cleanupContext.getOptions()).thenReturn(options);
        Domains domains = mock(Domains.class);
        when(domains.getAllDomainNames()).thenReturn(List.of("cleanup.example"));
        when(domains.getDomainNodeId("cleanup.example")).thenReturn(nodeId);
        Transaction tx = createTransaction(cleanupContext);
        var repositories = new JpaRepositoryFactory(entityManager);
        MediaOperations mediaOperations = new MediaOperations();
        ReflectionTestUtils.setField(mediaOperations, "entryAttachmentRepository",
            repositories.getRepository(EntryAttachmentRepository.class));
        StoryOperations storyOperations = new StoryOperations();
        ReflectionTestUtils.setField(storyOperations, "universalContext", cleanupContext);
        ReflectionTestUtils.setField(storyOperations, "storyRepository", storyRepository);
        PostingOperations postingOperations = new PostingOperations();
        ReflectionTestUtils.setField(postingOperations, "entityManager", entityManager);
        ReflectionTestUtils.setField(postingOperations, "requestCounter", mock(RequestCounter.class));
        ReflectionTestUtils.setField(postingOperations, "universalContext", cleanupContext);
        ReflectionTestUtils.setField(postingOperations, "domains", domains);
        ReflectionTestUtils.setField(postingOperations, "postingRepository", postingRepository);
        ReflectionTestUtils.setField(postingOperations, "mediaOperations", mediaOperations);
        ReflectionTestUtils.setField(postingOperations, "storyOperations", storyOperations);
        ReflectionTestUtils.setField(postingOperations, "tx", tx);
        ReflectionTestUtils.setField(mediaOperations, "postingOperations", postingOperations);
        return postingOperations;
    }

    private RequestContextImpl deletionRequestContext(String client, Scope clientScope, Scope adminScope) {
        Options options = mock(Options.class);
        when(options.nodeId()).thenReturn(nodeId);
        when(options.nodeName()).thenReturn("alice_0");
        RequestContextImpl context = new RequestContextImpl();
        context.setOptions(options);
        context.setClientName(client);
        context.setClientScope(clientScope.getMask());
        context.setAdminScope(Scope.UPDATE_FEEDS.getMask() | adminScope.getMask());
        return context;
    }

    private FeedController deletionController(
        UniversalContext context, RequestContext deletionContext
    ) {
        FeedController controller = new FeedController();
        ReflectionTestUtils.setField(controller, "requestContext", deletionContext);
        ReflectionTestUtils.setField(controller, "storyOperations",
            deletionOperations(context, deletionContext));
        return controller;
    }

    private StoryController storyDeletionController(
        UniversalContext context, RequestContext deletionContext
    ) {
        StoryController controller = new StoryController();
        ReflectionTestUtils.setField(controller, "requestContext", deletionContext);
        ReflectionTestUtils.setField(controller, "storyRepository", storyRepository);
        ReflectionTestUtils.setField(controller, "tx", createTransaction(context));
        ReflectionTestUtils.setField(controller, "storyOperations",
            deletionOperations(context, deletionContext));
        return controller;
    }

    private StoryOperations deletionOperations(
        UniversalContext context, RequestContext deletionContext
    ) {
        when(context.nodeId()).thenReturn(nodeId);
        when(context.nodeName()).thenAnswer(invocation -> deletionContext.nodeName());
        when(context.getClientName(any())).thenAnswer(invocation ->
            deletionContext.getClientName(invocation.getArgument(0))
        );
        when(context.isPrincipal(any(), any(), any())).thenAnswer(invocation -> deletionContext.isPrincipal(
            invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)
        ));
        doAnswer(invocation -> {
            deletionContext.send(invocation.getArgument(0));
            return null;
        }).when(context).send(any(Liberin.class));
        var storyOperations = new StoryOperations();
        ReflectionTestUtils.setField(storyOperations, "universalContext", context);
        ReflectionTestUtils.setField(storyOperations, "entityManager", entityManager);
        ReflectionTestUtils.setField(storyOperations, "storyRepository", storyRepository);
        ReflectionTestUtils.setField(storyOperations, "postingRepository", postingRepository);
        return storyOperations;
    }

    @ParameterizedTest
    @CsvSource({
        "false, false, false, false, false",
        "false, false, true,  false, false",
        "false, true,  false, false, false",
        "false, true,  true,  false, true",
        "true,  false, false, false, true",
        "true,  false, true,  false, true",
        "true,  true,  false, false, true",
        "true,  true,  true,  false, true",
        "false, true,  true,  true,  true",
        "false, false, true,  true,  false"
    })
    void originalDeletionRespectsPickedAndReferencedRetentionOptions(
        boolean hidePicked,
        boolean hideReferenced,
        boolean referenced,
        boolean historical,
        boolean hidden
    ) {
        UniversalContext context = mock(UniversalContext.class);
        when(context.nodeId()).thenReturn(nodeId);
        Options options = mock(Options.class);
        when(context.getOptions()).thenReturn(options);
        when(options.getBool("posting.picked.hide-on-delete")).thenReturn(hidePicked);
        when(options.getBool("posting.referenced.hide-on-delete")).thenReturn(hideReferenced);
        when(options.getDuration("posting.deleted.lifetime")).thenReturn(ExtendedDuration.NEVER);
        var storyOperations = new StoryOperations();
        ReflectionTestUtils.setField(storyOperations, "universalContext", context);
        ReflectionTestUtils.setField(storyOperations, "storyRepository", storyRepository);
        var postingOperations = new PostingOperations();
        ReflectionTestUtils.setField(postingOperations, "entityManager", entityManager);
        ReflectionTestUtils.setField(postingOperations, "universalContext", context);
        ReflectionTestUtils.setField(postingOperations, "postingRepository", postingRepository);
        ReflectionTestUtils.setField(postingOperations, "linkedEntryRepository", linkedEntryRepository);
        ReflectionTestUtils.setField(postingOperations, "storyOperations", storyOperations);
        ReflectionTestUtils.setField(postingOperations, "mediaOperations", mock(MediaOperations.class));

        UUID postingId = transaction.execute(status -> {
            Posting target = posting(nodeId);
            target.setReceiverName("remote_0");
            target.setReceiverEntryId("original");
            target.setViewPrincipal(Principal.PUBLIC);
            story(target, Feed.NEWS, 1);
            addReference(referenced ? target : posting(nodeId), historical ? "HISTORICAL_LINK" : "LINK");
            return target.getId();
        });

        transaction.executeWithoutResult(status ->
            postingOperations.deletePickedPosting(postingRepository.findById(postingId).orElseThrow())
        );

        transaction.executeWithoutResult(status -> {
            Posting target = postingRepository.findById(postingId).orElseThrow();
            assertEquals(hidden, target.getDeletedAt() == null);
            assertEquals(hidden, target.getCurrentRevision().getDeletedAt() == null);
            assertEquals(hidden ? Principal.ADMIN : Principal.PUBLIC, target.getViewPrincipal());
            assertEquals(hidden, target.getReceiverDeletedAt() != null);
            assertEquals(hidden ? 1 : 0, storyRepository.findByEntryId(nodeId, postingId).size());
            if (hidden) {
                assertNotNull(target.getEditedAt());
            }
        });
        if (hidden) {
            verify(context).send(any(PostingUpdatedLiberin.class));
            verify(context, never()).send(any(PostingDeletedLiberin.class));
        } else {
            verify(context).send(any(PostingDeletedLiberin.class));
            verify(context, never()).send(any(PostingUpdatedLiberin.class));
        }
    }

    @Test
    void deletingOriginalTargetClearsResolutionWithoutDeletingTheReference() {
        UUID[] ids = transaction.execute(status -> {
            Posting source = posting(nodeId);
            Posting target = posting(nodeId);
            LinkedEntry link = link(source, target);
            return new UUID[]{target.getId(), link.getId()};
        });

        transaction.executeWithoutResult(status -> entityManager.createNativeQuery("DELETE FROM entries WHERE id = ?1")
            .setParameter(1, ids[0]).executeUpdate());

        transaction.executeWithoutResult(status -> {
            LinkedEntry link = linkedEntryRepository.findById(ids[1]).orElseThrow();
            assertNull(link.getLinkedEntry());
            assertEquals(ids[0].toString(), link.getReceiverEntryId());
        });
    }

    @Test
    void localReferencesCannotResolvePostingsFromAnotherTenant() {
        transaction.executeWithoutResult(status -> {
            Posting source = posting(nodeId);
            Posting target = posting(UUID.randomUUID());
            source.getCurrentRevision().setBody(
                "{\"text\":\"<a href='https://moera.page/@local/~/post/" + target.getId() + "'>post</a>\"}"
            );

            operations.create(source.getCurrentRevision());
            entityManager.flush();

            assertEquals(1, source.getCurrentRevision().getLinkedEntries().size());
            assertNull(source.getCurrentRevision().getLinkedEntries().iterator().next().getLinkedEntry());
        });
    }

    @Test
    void pickedTargetIsPersistedAndReturnedByTheApi() {
        var pickTransaction = new TransactionTemplate(transaction.getTransactionManager());
        pickTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        doAnswer(invocation -> {
            Pick pick = invocation.getArgument(0);
            pickTransaction.executeWithoutResult(status -> {
                assertTrue(linkedEntryRepository.findById(pick.getLinkedEntry().getId()).isPresent());
                pick.setId(UUID.randomUUID());
                entityManager.persist(pick);
            });
            return null;
        }).when(pickerPool).pick(any(Pick.class));

        UUID sourceId = transaction.execute(status -> {
            Posting source = posting(nodeId);
            source.getCurrentRevision().setBody(
                "{\"text\":\"<a href='https://moera.page/@remote/~/post/target'>post</a>\"}"
            );
            operations.create(source.getCurrentRevision());
            verify(pickerPool, never()).pick(any(Pick.class));
            return source.getId();
        });

        ArgumentCaptor<Pick> pickCaptor = ArgumentCaptor.forClass(Pick.class);
        verify(pickerPool).pickAfterCommit(pickCaptor.capture());
        Pick pick = pickCaptor.getValue();
        verify(pickerPool).pick(pick);
        assertEquals(nodeId, pick.getNodeId());
        assertEquals("remote_0", pick.getRemoteNodeName());
        assertEquals("target", pick.getRemotePostingId());
        assertNull(pick.getFeedName());

        UUID targetId = transaction.execute(status -> {
            assertEquals(
                pick.getLinkedEntry().getId(), entityManager.find(Pick.class, pick.getId()).getLinkedEntry().getId()
            );
            Posting target = posting(nodeId);
            target.setReceiverName("remote_0");
            target.setReceiverEntryId("target");
            operations.picked(pick, target);
            return target.getId();
        });

        transaction.executeWithoutResult(status -> {
            Posting source = postingRepository.findById(sourceId).orElseThrow();
            var info = PostingInfoUtil.build(
                source, MediaAttachmentsProvider.NONE, AccessCheckers.PUBLIC, null, mock(DirectServeOperations.class)
            );
            postingInfoOperations.withLinkedPostings(info);
            assertEquals(targetId.toString(), info.getLinkedPostings().getFirst().getId());
            assertFalse(unlinkedIds().contains(targetId));
        });
        verifyNoMoreInteractions(pickerPool);
    }

    @Test
    void rolledBackRevisionDoesNotSubmitLinkedPicks() {
        UUID revisionId = transaction.execute(status -> {
            Posting source = posting(nodeId);
            source.getCurrentRevision().setBody(
                "{\"text\":\"<a href='https://moera.page/@remote/~/post/target'>post</a>\"}"
            );
            operations.create(source.getCurrentRevision());
            entityManager.flush();
            verify(pickerPool, never()).pick(any(Pick.class));
            status.setRollbackOnly();
            return source.getCurrentRevision().getId();
        });

        verify(pickerPool).pickAfterCommit(any(Pick.class));
        verify(pickerPool, never()).pick(any(Pick.class));
        transaction.executeWithoutResult(status ->
            assertTrue(linkedEntryRepository.findByRevisionId(nodeId, revisionId).isEmpty())
        );
    }

    @Test
    void localRevisionCreationAndRestorationStoreFinalBodyReferences() {
        transaction.executeWithoutResult(status -> {
            Posting source = posting(nodeId);
            source.getCurrentRevision().setSignature(new byte[]{1});
            Posting target = posting(nodeId);
            var postingOperations = new PostingOperations();
            ReflectionTestUtils.setField(
                postingOperations, "universalContext", ReflectionTestUtils.getField(operations, "universalContext")
            );
            ReflectionTestUtils.setField(postingOperations, "postingRepository", postingRepository);
            ReflectionTestUtils.setField(postingOperations, "entryRevisionRepository",
                new JpaRepositoryFactory(entityManager).getRepository(EntryRevisionRepository.class));
            ReflectionTestUtils.setField(postingOperations, "mediaOperations", mock(MediaOperations.class));
            ReflectionTestUtils.setField(postingOperations, "storyOperations", mock(StoryOperations.class));
            ReflectionTestUtils.setField(postingOperations, "linkedEntryOperations", operations);
            String body = "{\"text\":\"<a href='https://moera.page/@local/~/post/" + target.getId() + "'>post</a>\"}";

            postingOperations.createOrUpdatePosting(
                source, source.getCurrentRevision(), List.of(), List.of(), null,
                revision -> revision.setBody(body), null
            );
            EntryRevision saved = source.getCurrentRevision();
            saved.setSignature(new byte[]{1});
            assertEquals(target.getId(), saved.getLinkedEntries().iterator().next().getLinkedEntry().getId());

            source.setDeletedAt(Util.now());
            saved.setDeletedAt(source.getDeletedAt());
            postingOperations.createOrUpdatePosting(source, saved, List.of(), List.of(), null, null, null);
            entityManager.flush();

            EntryRevision restored = source.getCurrentRevision();
            assertFalse(saved.getId().equals(restored.getId()));
            assertEquals(1, restored.getLinkedEntries().size());
            assertEquals(target.getId(), restored.getLinkedEntries().iterator().next().getLinkedEntry().getId());
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void referenceNotificationsReadRevisionsAfterTheProducingTransactionHasClosed(boolean pendingEdit) {
        UUID sourceId = transaction.execute(status -> {
            Posting source = posting(nodeId);
            source.getCurrentRevision().setSignature(new byte[]{1});
            link(source, posting(nodeId));
            if (pendingEdit) {
                var unsigned = new EntryRevision();
                unsigned.setId(UUID.randomUUID());
                source.addRevision(unsigned);
                entityManager.persist(unsigned);
                source.setCurrentRevision(unsigned);
            }
            return source.getId();
        });
        var deletion = transaction.execute(status -> {
            Posting posting = postingRepository.findById(sourceId).orElseThrow();
            return new PostingDeletedLiberin(posting, posting.getCurrentRevision());
        });
        var notifications = new ArrayList<Notification>();
        PostingReceptor receptor = new PostingReceptor() {
            @Override
            protected void send(Direction direction, Notification notification) {
                notifications.add(notification);
            }
        };
        ReflectionTestUtils.setField(
            receptor, "universalContext", ReflectionTestUtils.getField(operations, "universalContext")
        );
        ReflectionTestUtils.setField(receptor, "favorOperations", mock(FavorOperations.class));
        ReflectionTestUtils.setField(receptor, "linkedEntryRepository", linkedEntryRepository);

        transaction.executeWithoutResult(status -> ReflectionTestUtils.invokeMethod(
            receptor, "notifyReferences", deletion.getPosting(), null, Principal.PUBLIC,
            deletion.getLatestRevision(), Principal.PUBLIC
        ));

        assertEquals(1, notifications.size());
        var unshared = assertInstanceOf(PostingUnsharedNotification.class, notifications.getFirst());
        assertEquals(SharingType.REFER, unshared.getSharingType());
        assertEquals(sourceId.toString(), unshared.getRemotePostingId());
    }

    @ParameterizedTest
    @EnumSource(LinkedTargetKind.class)
    void feedSliceLoadsDistinctLinkedTargetsWithAConstantNumberOfQueries(LinkedTargetKind kind) {
        if (kind == LinkedTargetKind.OWN_REACTION) {
            when(requestContext.isOwner()).thenReturn(true);
            when(requestContext.nodeName()).thenReturn("local_0");
            when(requestContext.isAdmin(any())).thenReturn(true);
            doReturn(true).when(requestContext).isPrincipal(any(), any());
        }
        if (kind == LinkedTargetKind.COMPRESSED_ATTACHMENT) {
            when(directServeOperations.directPath(any(), any(), any())).thenReturn(DirectServePath.NONE);
            when(directServeOperations.directDownloadPath(any(), any(), any())).thenReturn(DirectServePath.NONE);
        }
        transaction.executeWithoutResult(status -> {
            for (int i = 1; i <= 20; i++) {
                Posting source = posting(nodeId);
                story(source, Feed.TIMELINE, i);
                Posting target = posting(nodeId);
                target.setOwnerAvatarMediaFile(avatar());
                target.setReceiverAvatarMediaFile(avatar());
                EntrySource entrySource = new EntrySource();
                entrySource.setId(UUID.randomUUID());
                entrySource.setEntry(target);
                entrySource.setRemoteAvatarMediaFile(avatar());
                entityManager.persist(entrySource);
                if (kind == LinkedTargetKind.MEDIA) {
                    Posting parent = posting(nodeId);
                    parent.setOwnerAvatarMediaFile(avatar());
                    parent.setReceiverAvatarMediaFile(avatar());
                    target.setParentMediaEntry(parent);
                    RemoteMediaFile media = new RemoteMediaFile();
                    media.setId(UUID.randomUUID());
                    media.setNodeId(nodeId);
                    media.setNodeName("remote_0");
                    media.setMediaId("media-" + i);
                    entityManager.persist(media);
                    target.setParentRemoteMedia(media);
                } else if (kind == LinkedTargetKind.COMPRESSED_ATTACHMENT) {
                    MediaFileOwner compressed = mediaOwner();
                    MediaFileOwner original = mediaOwner();
                    original.setCompressedOwner(compressed);
                    EntryAttachment attachment = new EntryAttachment();
                    attachment.setId(UUID.randomUUID());
                    attachment.setEntryRevision(target.getCurrentRevision());
                    attachment.setMediaFileOwner(original);
                    entityManager.persist(attachment);
                } else if (kind == LinkedTargetKind.OWN_REACTION) {
                    target.setReceiverName("remote_0");
                    target.setReceiverEntryId("remote-" + i);
                    OwnReaction reaction = new OwnReaction();
                    reaction.setId(UUID.randomUUID());
                    reaction.setNodeId(nodeId);
                    reaction.setRemoteNodeName("remote_0");
                    reaction.setRemotePostingId(target.getReceiverEntryId());
                    reaction.setRemoteAvatarMediaFile(avatar());
                    reaction.setEmoji(123);
                    entityManager.persist(reaction);
                }
                story(target, Feed.NEWS, i);
                link(source, target);
                if (kind == LinkedTargetKind.RECURSIVE || kind == LinkedTargetKind.CYCLIC) {
                    Posting previous = target;
                    for (int depth = 2; depth <= 3; depth++) {
                        Posting nested = posting(nodeId);
                        nested.getCurrentRevision().setHeading("level-" + depth);
                        nested.setOwnerAvatarMediaFile(avatar());
                        nested.setReceiverAvatarMediaFile(avatar());
                        story(nested, Feed.NEWS, i);
                        link(previous, nested);
                        previous = nested;
                    }
                    if (kind == LinkedTargetKind.CYCLIC) {
                        link(previous, target);
                    }
                }
            }
        });

        long singleQueries = feedSliceQueries(1, kind);
        long manyQueries = feedSliceQueries(20, kind);

        org.slf4j.LoggerFactory.getLogger(LinkedEntryIT.class).info(
            "Feed SQL queries ({}): one posting = {}, twenty postings = {}", kind, singleQueries, manyQueries
        );
        assertEquals(singleQueries, manyQueries, "Query count must not grow with the number of linked postings");
        int maxQueries = kind == LinkedTargetKind.RECURSIVE || kind == LinkedTargetKind.CYCLIC ? 12 : 10;
        assertTrue(manyQueries <= maxQueries, "Unexpected query count: " + manyQueries);
    }

    @Test
    void responseLoadingDoesNotIncludeDeletedOrForeignTenantTargets() {
        List<PostingInfo> infos = transaction.execute(status -> {
            Posting source = posting(nodeId);
            Posting deleted = posting(nodeId);
            deleted.setDeletedAt(org.moera.node.util.Util.now());
            link(source, deleted);
            Posting foreign = posting(UUID.randomUUID());
            link(source, foreign);
            Posting visible = posting(nodeId);
            link(source, visible);
            link(visible, deleted);
            link(visible, foreign);
            var info = new PostingInfo();
            info.setId(source.getId().toString());
            info.setRevisionId(source.getCurrentRevision().getId().toString());
            return List.of(info);
        });

        transaction.executeWithoutResult(status -> postingInfoOperations.fillLinkedPostings(infos));

        assertEquals(1, infos.getFirst().getLinkedPostings().size());
        assertTrue(infos.getFirst().getLinkedPostings().getFirst().getLinkedPostings().isEmpty());
    }

    private long feedSliceQueries(int count, LinkedTargetKind kind) {
        return transaction.execute(status -> {
            FeedController controller = new FeedController();
            ReflectionTestUtils.setField(controller, "requestContext", requestContext);
            ReflectionTestUtils.setField(controller, "entityManager", entityManager);
            ReflectionTestUtils.setField(controller, "entryOperations", entryOperations);
            ReflectionTestUtils.setField(controller, "postingInfoOperations", postingInfoOperations);
            ReflectionTestUtils.setField(controller, "directServeOperations", directServeOperations);
            var repositories = new JpaRepositoryFactory(entityManager);
            ReflectionTestUtils.setField(controller, "reactionRepository",
                repositories.getRepository(ReactionRepository.class));
            ReflectionTestUtils.setField(controller, "ownReactionRepository",
                repositories.getRepository(OwnReactionRepository.class));
            ReflectionTestUtils.setField(
                controller, "sheriffUserListOperations", mock(SheriffUserListOperations.class)
            );
            var statistics = factory.unwrap(SessionFactory.class).getStatistics();
            statistics.clear();

            List<StoryInfo> stories = ReflectionTestUtils.invokeMethod(
                controller, "getSliceStories", Feed.TIMELINE, 0L, (long) count
            );

            assertEquals(count, stories.size());
            stories.forEach(story -> {
                assertEquals(1, story.getPosting().getLinkedPostings().size());
                var target = story.getPosting().getLinkedPostings().getFirst();
                assertEquals(1, target.getSources().size());
                if (kind == LinkedTargetKind.MEDIA) {
                    assertNotNull(target.getParentMedia());
                    assertEquals("remote_0", target.getParentMedia().getNodeName());
                    assertNull(target.getLinkedPostings());
                } else if (kind == LinkedTargetKind.COMPRESSED_ATTACHMENT) {
                    assertEquals(1, target.getMedia().size());
                    assertNotNull(target.getMedia().getFirst().getMedia().getCompressedMediaId());
                } else if (kind == LinkedTargetKind.OWN_REACTION) {
                    assertEquals(123, target.getClientReaction().getEmoji());
                }
                if (kind == LinkedTargetKind.RECURSIVE || kind == LinkedTargetKind.CYCLIC) {
                    for (int depth = 2; depth <= 3; depth++) {
                        assertEquals(1, target.getLinkedPostings().size());
                        target = target.getLinkedPostings().getFirst();
                        assertEquals("level-" + depth, target.getHeading());
                    }
                }
                if (kind != LinkedTargetKind.MEDIA) {
                    assertTrue(target.getLinkedPostings().isEmpty());
                }
            });
            return statistics.getPrepareStatementCount();
        });
    }

    private void addReference(Posting target, String reference) {
        switch (reference) {
            case "STORY" -> story(target, Feed.TIMELINE, 3);
            case "UNPUBLISHED_STORY" -> story(target, null, 3);
            case "LINK", "HISTORICAL_LINK" -> {
                Posting source = posting(nodeId);
                link(source, target);
                if (reference.equals("HISTORICAL_LINK")) {
                    EntryRevision revision = new EntryRevision();
                    revision.setId(UUID.randomUUID());
                    revision.setEntry(source);
                    entityManager.persist(revision);
                    source.setCurrentRevision(revision);
                }
            }
            case "MEDIA" -> {
                target.setParentMediaEntry(posting(nodeId));
                target.setParentMedia(mediaOwner());
            }
            default -> throw new IllegalArgumentException(reference);
        }
    }

    private Story story(Posting posting, String feedName, long moment) {
        Story story = new Story();
        story.setId(UUID.randomUUID());
        story.setNodeId(nodeId);
        story.setEntry(posting);
        story.setFeedName(feedName);
        story.setMoment(moment);
        story.setStoryType(StoryType.POSTING_ADDED);
        entityManager.persist(story);
        return story;
    }

    private MediaFile avatar() {
        MediaFile media = new MediaFile();
        media.setId(UUID.randomUUID().toString());
        media.setMimeType("image/png");
        entityManager.persist(media);
        return media;
    }

    private MediaFileOwner mediaOwner() {
        MediaFileOwner owner = new MediaFileOwner();
        owner.setId(UUID.randomUUID());
        owner.setNodeId(nodeId);
        owner.setMediaFile(avatar());
        entityManager.persist(owner);
        return owner;
    }

    private enum LinkedTargetKind {
        NORMAL,
        RECURSIVE,
        CYCLIC,
        MEDIA,
        COMPRESSED_ATTACHMENT,
        OWN_REACTION
    }

    private Posting posting(UUID tenantId) {
        Posting posting = new Posting();
        posting.setId(UUID.randomUUID());
        posting.setNodeId(tenantId);
        posting.setOwnerName("owner_0");
        entityManager.persist(posting);
        EntryRevision revision = new EntryRevision();
        revision.setId(UUID.randomUUID());
        revision.setEntry(posting);
        revision.setBody("{\"text\":\"posting\"}");
        revision.setBodyPreview("{\"text\":\"posting\"}");
        entityManager.persist(revision);
        posting.setCurrentRevision(revision);
        return posting;
    }

    private List<UUID> unlinkedIds() {
        return postingRepository.findUnlinkedIdsForUpdate(nodeId, null, Integer.MAX_VALUE);
    }

    private LinkedEntry link(Posting source, Posting target) {
        LinkedEntry link = new LinkedEntry();
        link.setId(UUID.randomUUID());
        link.setReceiverNodeName("local_0");
        link.setReceiverEntryId(target.getId().toString());
        link.setLinkedEntry(target);
        source.getCurrentRevision().addLinkedEntry(link);
        return linkedEntryRepository.save(link);
    }

}

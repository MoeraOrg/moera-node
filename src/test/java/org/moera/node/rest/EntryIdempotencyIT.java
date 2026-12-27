package org.moera.node.rest;

import java.security.Security;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Predicate;
import java.util.function.Supplier;
import jakarta.persistence.EntityManager;

import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.moera.lib.Rules;
import org.moera.lib.crypto.CryptoUtil;
import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.CommentSourceText;
import org.moera.lib.node.types.CommentText;
import org.moera.lib.node.types.MediaToAttach;
import org.moera.lib.node.types.PostingSourceText;
import org.moera.lib.node.types.PostingText;
import org.moera.lib.node.types.Result;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.SourceFormat;
import org.moera.lib.node.types.SubscriptionReason;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.principal.Principal;
import org.moera.lib.node.types.validate.ValidationFailure;
import org.moera.node.api.naming.NamingCache;
import org.moera.node.api.naming.RegisteredNameDetails;
import org.moera.node.auth.IncorrectSignatureException;
import org.moera.node.data.CommentRepository;
import org.moera.node.data.EntryAttachmentRepository;
import org.moera.node.data.EntryRepository;
import org.moera.node.data.EntryRevisionRepository;
import org.moera.node.data.PendingJobRepository;
import org.moera.node.data.PostingRepository;
import org.moera.node.data.StoryRepository;
import org.moera.node.fingerprint.CommentFingerprintBuilder;
import org.moera.node.fingerprint.PostingFingerprintBuilder;
import org.moera.node.global.RequestContext;
import org.moera.node.global.UniversalContext;
import org.moera.node.liberin.model.CommentAddedLiberin;
import org.moera.node.liberin.model.PostingAddedLiberin;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.media.MediaManager;
import org.moera.node.media.MediaOperations;
import org.moera.node.model.ObjectNotFoundFailure;
import org.moera.node.operations.BlockedUserOperations;
import org.moera.node.operations.CommentOperations;
import org.moera.node.operations.EntryOperations;
import org.moera.node.operations.FavorOperations;
import org.moera.node.operations.FeedOperations;
import org.moera.node.operations.LinkedEntryOperations;
import org.moera.node.operations.PostingInfoOperations;
import org.moera.node.operations.PostingOperations;
import org.moera.node.operations.StoryOperations;
import org.moera.node.operations.SubscriptionOperations;
import org.moera.node.option.Options;
import org.moera.node.rest.task.RemoteCommentPostJob;
import org.moera.node.rest.task.RemotePostingPostJob;
import org.moera.node.task.Jobs;
import org.moera.node.task.TaskAutowire;
import org.moera.node.text.TextConverter;
import org.moera.node.userlist.SheriffUserListOperations;
import org.moera.node.util.PostgresTestSupport;
import org.moera.node.util.Transaction;
import org.moera.node.util.WithTestDatabase;
import org.springframework.core.task.TaskExecutor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.util.ReflectionTestUtils.invokeMethod;
import static org.springframework.test.util.ReflectionTestUtils.setField;

@WithTestDatabase
class EntryIdempotencyIT {

    private static final String LOCAL = "local_0";
    private static final String PEER = "peer_0";
    private static LocalContainerEntityManagerFactoryBean factory;
    private static JdbcTemplate jdbc;

    private final UUID nodeId = UUID.randomUUID();
    private final HttpHeaders headers = new HttpHeaders();
    private final UniversalContext context = mock(UniversalContext.class);
    private final RequestContext request = mock(RequestContext.class);
    private final MediaOperations media = mock(MediaOperations.class);
    private final SubscriptionOperations subscriptions = mock(SubscriptionOperations.class);
    private final PostingController postings = new PostingController();
    private final CommentController comments = new CommentController();
    private final RemotePostingController remotePostings = new RemotePostingController();
    private final RemoteCommentController remoteComments = new RemoteCommentController();
    private final Jobs jobs = new Jobs();
    private final List<Runnable> started = new CopyOnWriteArrayList<>();
    private final ObjectMapper mapper = new ObjectMapper();
    private TransactionTemplate transaction;
    private EntityManager entityManager;

    @BeforeAll
    static void openDatabase() {
        Security.addProvider(new BouncyCastleProvider());
        var source = PostgresTestSupport.migratedDataSource();
        jdbc = new JdbcTemplate(source);
        factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(source);
        factory.setPackagesToScan("org.moera.node.data", "org.moera.node.model.principal");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of(
            "hibernate.physical_naming_strategy", "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl"
        ));
        factory.afterPropertiesSet();
    }

    @AfterAll
    static void closeDatabase() {
        if (factory != null) {
            factory.destroy();
        }
    }

    @BeforeEach
    void setUp() {
        headers.add("Idempotency-Key", "Key1");
        entityManager = SharedEntityManagerCreator.createSharedEntityManager(factory.getObject());
        transaction = new TransactionTemplate(new JpaTransactionManager(factory.getObject()));
        var repositories = new JpaRepositoryFactory(entityManager);
        var options = mock(Options.class);
        when(options.getInt(anyString())).thenReturn(1024);
        when(options.getBool("posting.non-admin.allowed")).thenReturn(true);
        when(options.getPrivateKey("profile.signing-key")).thenReturn(CryptoUtil.generateKey().getPrivateKey());
        when(options.mediaGrantSalt()).thenReturn(new byte[32]);
        when(request.nodeId()).thenReturn(nodeId);
        when(request.nodeName()).thenReturn(LOCAL);
        when(request.getOptions()).thenReturn(options);
        when(request.getClientName(any())).thenReturn(LOCAL);
        when(request.isPrincipal(any(), any())).thenReturn(true);
        when(context.nodeId()).thenReturn(nodeId);
        when(context.nodeName()).thenReturn(LOCAL);
        when(context.getOptions()).thenReturn(options);

        var postingRepository = repositories.getRepository(PostingRepository.class);
        var commentRepository = repositories.getRepository(CommentRepository.class);
        var revisions = repositories.getRepository(EntryRevisionRepository.class);
        var entries = new EntryOperations();
        setField(entries, "universalContext", context);
        setField(entries, "entryRepository", repositories.getRepository(EntryRepository.class));
        var postingOperations = new PostingOperations();
        setField(postingOperations, "postingRepository", postingRepository);
        setField(postingOperations, "entryRevisionRepository", revisions);
        setField(postingOperations, "universalContext", context);
        setField(postingOperations, "mediaOperations", media);
        setField(postingOperations, "storyOperations", mock(StoryOperations.class));
        setField(postingOperations, "linkedEntryOperations", mock(LinkedEntryOperations.class));
        var commentOperations = new CommentOperations();
        setField(commentOperations, "requestContext", request);
        setField(commentOperations, "commentRepository", commentRepository);
        setField(commentOperations, "entryRevisionRepository", revisions);
        setField(commentOperations, "mediaOperations", media);
        setField(commentOperations, "sheriffUserListOperations", mock(SheriffUserListOperations.class));
        setField(commentOperations, "jobs", mock(Jobs.class));

        var direct = mock(DirectServeOperations.class);
        var converter = new TextConverter();
        setField(converter, "universalContext", context);
        setField(converter, "directServeOperations", direct);
        var attachments = repositories.getRepository(EntryAttachmentRepository.class);
        for (Object controller : List.of(postings, comments)) {
            setField(controller, "postingRepository", postingRepository);
            setField(controller, "entryAttachmentRepository", attachments);
            setField(controller, "storyRepository", repositories.getRepository(StoryRepository.class));
            setField(controller, "entityManager", entityManager);
            setField(controller, "requestContext", request);
            setField(controller, "textConverter", converter);
            setField(controller, "directServeOperations", direct);
            setField(controller, "mediaOperations", media);
            setField(controller, "entryOperations", entries);
            setField(controller, "blockedUserOperations", mock(BlockedUserOperations.class));
        }
        var info = mock(PostingInfoOperations.class);
        setField(info, "requestContext", request);
        setField(info, "storyRepository", repositories.getRepository(StoryRepository.class));
        setField(info, "feedOperations", mock(FeedOperations.class));
        when(info.visiblePostingStories(any())).thenCallRealMethod();
        when(info.withLinkedPostings(any())).thenAnswer(returnsFirstArg());
        setField(postings, "postingInfoOperations", info);
        setField(postings, "postingOperations", postingOperations);
        setField(comments, "feedOperations", mock(FeedOperations.class));
        setField(comments, "commentOperations", commentOperations);
        setField(comments, "commentRepository", commentRepository);
        setField(comments, "favorOperations", mock(FavorOperations.class));

        var tx = new Transaction();
        setField(tx, "txManager", transaction.getTransactionManager());
        setField(tx, "universalContext", context);
        setField(jobs, "tx", tx);
        setField(jobs, "initialized", true);
        setField(jobs, "pendingJobRepository", repositories.getRepository(PendingJobRepository.class));
        setField(jobs, "objectMapper", mapper);
        setField(jobs, "taskExecutor", (TaskExecutor) started::add);
        setField(jobs, "taskAutowire", mock(TaskAutowire.class));
        for (Object controller : List.of(remotePostings, remoteComments)) {
            setField(controller, "requestContext", request);
            setField(controller, "mediaOperations", media);
            setField(controller, "jobs", jobs);
        }
        setField(remoteComments, "subscriptionOperations", subscriptions);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentPosting(boolean rollback) throws Exception {
        var result = race(rollback, () -> postings.post(posting("first"), headers));
        assertEquals(rollback ? 201 : 200, result.getStatusCode().value());
        var repeated = transaction.execute(status -> postings.post(posting("changed"), headers));
        assertEquals(200, repeated.getStatusCode().value());
        assertEquals(result.getHeaders().getLocation(), repeated.getHeaders().getLocation());
        assertEquals(result.getBody().getId(), repeated.getBody().getId());
        assertEquals(result.getBody().getBody().getText(), repeated.getBody().getBody().getText());
        assertEntryCount(1);
        if (!rollback) {
            verify(request).send(any(PostingAddedLiberin.class));
            verify(media).validateAttachments(any(), any(), anyBoolean());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentComment(boolean rollback) throws Exception {
        String id = createPosting(headers);
        var result = race(rollback, () -> comments.post(id, comment(), headers));
        assertEquals(rollback ? 201 : 200, result.getStatusCode().value());
        assertEquals(1, result.getBody().getTotal());
        assertEquals("/postings/" + id + "/comments/" + result.getBody().getComment().getId(),
            result.getHeaders().getLocation().toString());
        var changed = comment();
        changed.setBodySrc(body("changed"));
        var repeated = transaction.execute(status -> comments.post(id, changed, headers));
        assertEquals(200, repeated.getStatusCode().value());
        assertEquals(result.getHeaders().getLocation(), repeated.getHeaders().getLocation());
        assertEquals(
            result.getBody().getComment().getBody().getText(),
            repeated.getBody().getComment().getBody().getText()
        );
        assertEquals(1, repeated.getBody().getTotal());
        assertEntryCount(2);
        if (!rollback) {
            verify(request).send(any(CommentAddedLiberin.class));
            verify(request).visitPosting(UUID.fromString(id));
        }
    }

    @Test
    void independentAuthorsParentsAndMissingOrDifferentKeys() {
        String id = createPosting(headers);
        String other = createPosting(HttpHeaders.EMPTY);
        assertNotEquals(other, createPosting(HttpHeaders.EMPTY));
        var changed = new HttpHeaders();
        changed.set("Idempotency-Key", "key1");
        assertNotEquals(id, createPosting(changed));
        transaction.executeWithoutResult(status -> comments.post(id, comment(), headers));
        transaction.executeWithoutResult(status -> comments.post(other, comment(), headers));
        when(request.getClientName(any())).thenReturn(PEER);
        assertNotEquals(id, createPosting(headers));
        assertEntryCount(7);
        UUID another = UUID.randomUUID();
        when(context.nodeId()).thenReturn(another);
        when(request.nodeId()).thenReturn(another);
        when(request.getClientName(any())).thenReturn(LOCAL);
        assertNotEquals(id, createPosting(headers));
        assertEntryCount(7);
    }

    @Test
    void repeatUsesCurrentRevisionAndPermissionsWithoutRevalidatingMedia() {
        var original = posting("initial");
        var attachment = new MediaToAttach();
        attachment.setLocalMediaId(UUID.randomUUID().toString());
        attachment.setLocalMediaLeaseId(UUID.randomUUID().toString());
        original.setMedia(List.of(attachment));
        String id = transaction.execute(status -> postings.post(original, headers).getBody().getId());
        var edited = transaction.execute(status -> postings.put(id, posting("edited")));
        when(media.validateAttachments(eq(original.getMedia()), any(), anyBoolean()))
            .thenThrow(new ObjectNotFoundFailure("media-lease.not-found"));
        var repeated = transaction.execute(status -> postings.post(original, headers).getBody());
        assertEquals(edited.getRevisionId(), repeated.getRevisionId());
        assertEquals(edited.getBody().getText(), repeated.getBody().getText());
        assertEquals(2, repeated.getTotalRevisions());
        when(request.isPrincipal(any(), eq(Scope.VIEW_CONTENT))).thenReturn(false);
        assertThrows(ObjectNotFoundFailure.class, () -> createPosting(headers));
    }

    @Test
    void signedRequestsVerifyTheAuthorAndFreshnessEvenWhenTheKeyMatches() {
        var keys = CryptoUtil.generateKey();
        var naming = mock(NamingCache.class);
        when(naming.get(PEER)).thenReturn(
            new RegisteredNameDetails(PEER, null, CryptoUtil.rawPublicKey(keys.getPublicKey()))
        );
        var manager = mock(MediaManager.class);
        for (Object controller : List.of(postings, comments)) {
            setField(controller, "namingCache", naming);
            setField(controller, "mediaManager", manager);
        }
        var text = posting("signed");
        text.setOwnerName(PEER);
        text.setBody(text.getBodySrc());
        text.setBodyFormat(BodyFormat.MESSAGE);
        text.setBodyPreview(body("preview"));
        text.setCreatedAt(Instant.now().getEpochSecond());
        text.setSignatureVersion(PostingFingerprintBuilder.LATEST_VERSION);
        text.setSignature(CryptoUtil.sign(
            PostingFingerprintBuilder.build(text, null, manager::getTrustedPrivateMediaDigest), keys.getPrivateKey()
        ));
        var created = transaction.execute(status -> postings.post(text, headers).getBody());
        var repeated = transaction.execute(status -> postings.post(text, headers));
        assertEquals(200, repeated.getStatusCode().value());
        assertEquals(created.getId(), repeated.getBody().getId());

        var reply = comment();
        reply.setOwnerName(PEER);
        reply.setBody(reply.getBodySrc());
        reply.setBodyFormat(BodyFormat.MESSAGE);
        reply.setBodyPreview(body("preview"));
        reply.setCreatedAt(text.getCreatedAt());
        reply.setSignatureVersion(CommentFingerprintBuilder.LATEST_VERSION);
        var fingerprint = CommentFingerprintBuilder.build(
            reply, manager::getTrustedPrivateMediaDigest, created.getDigest(), null
        );
        reply.setSignature(CryptoUtil.sign(fingerprint, keys.getPrivateKey()));
        transaction.executeWithoutResult(status -> comments.post(created.getId(), reply, headers));
        var retry = transaction.execute(status -> comments.post(created.getId(), reply, headers));
        assertEquals(200, retry.getStatusCode().value());
        reply.setBody(body("changed"));
        assertThrows(IncorrectSignatureException.class,
            () -> transaction.execute(status -> comments.post(created.getId(), reply, headers)));

        text.setCreatedAt(Instant.now().minusSeconds(3600).getEpochSecond());
        text.setSignature(CryptoUtil.sign(
            PostingFingerprintBuilder.build(text, null, manager::getTrustedPrivateMediaDigest), keys.getPrivateKey()
        ));
        var expired = assertThrows(ValidationFailure.class,
            () -> transaction.execute(status -> postings.post(text, headers)));
        assertEquals("posting.created-at.out-of-range", expired.getErrorCode());
        assertEntryCount(2);
    }

    @Test
    void indexProtectsNullParentAndRetainsKeyUntilPurge() {
        UUID id = UUID.fromString(createPosting(headers));
        String insert = """
            insert into entries (
                id, node_id, entry_type, owner_name, idempotency_key, created_at, edited_at, total_revisions
            )
            select ?, node_id, entry_type, owner_name, idempotency_key, created_at, edited_at, total_revisions
            from entries where id = ?
            """;
        jdbc.update("update entries set deleted_at = now() where id = ?", id);
        assertThrows(DuplicateKeyException.class, () -> jdbc.update(insert, UUID.randomUUID(), id));
        assertThrows(ObjectNotFoundFailure.class, () -> createPosting(headers));
        jdbc.update("update entries set deleted_at = null where id = ?", id);
        assertEquals(id.toString(), createPosting(headers));
        jdbc.update("delete from entries where id = ?", id);
        assertNotEquals(id.toString(), createPosting(headers));
    }

    @Test
    void anonymousPrivateCommentRequiresOriginalSession() {
        String id = createPosting(headers);
        jdbc.update("update entries set trust_comment_principal = 'none' where id = ?", UUID.fromString(id));
        when(request.getClientName(any())).thenReturn(null);
        when(request.getSessionId()).thenReturn("session");
        when(request.isPrincipal(any(), eq(Scope.ADD_COMMENT))).thenAnswer(call ->
            !Principal.NONE.equals(call.getArgument(0)));
        var text = comment();
        text.setOwnerName(Rules.ANONYMOUS_NODE_NAME);
        var created = transaction.execute(status -> comments.post(id, text, headers));
        assertTrue(created.getBody().getComment().getPremoderating());
        when(request.isPrincipal(any(), eq(Scope.VIEW_CONTENT))).thenAnswer(call ->
            Principal.PUBLIC.equals(call.getArgument(0)));
        var repeated = transaction.execute(status -> comments.post(id, text, headers));
        assertEquals(200, repeated.getStatusCode().value());
        when(request.getSessionId()).thenReturn("another");
        assertThrows(ObjectNotFoundFailure.class,
            () -> transaction.execute(status -> comments.post(id, text, headers)));
        assertEntryCount(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void pendingJobLookupFiltersByTypeAndOptionalNode(boolean hasNode) {
        String idempotencyKey = UUID.randomUUID().toString();
        var parameters = new RemotePostingPostJob.Parameters(PEER, null, new PostingSourceText(), idempotencyKey);
        Predicate<RemotePostingPostJob.Parameters> matches = p -> idempotencyKey.equals(p.idempotencyKey());
        transaction.executeWithoutResult(status -> {
            jobs.runAfterCommit(RemotePostingPostJob.class, parameters, hasNode ? nodeId : null);
            assertEquals(hasNode, jobs.isRunningLocked(
                RemotePostingPostJob.class,
                nodeId,
                PEER + ":" + idempotencyKey,
                matches
            ));
        });

        assertEquals(hasNode, jobs.isRunning(RemotePostingPostJob.class, nodeId, matches));
        assertFalse(jobs.isRunning(RemotePostingPostJob.class, UUID.randomUUID(), matches));
        assertTrue(jobs.isRunning(RemotePostingPostJob.class, null, matches));
        assertTrue(jobs.isRunning(RemotePostingPostJob.class, matches));
        assertFalse(jobs.isRunning(RemoteCommentPostJob.class, null, p -> idempotencyKey.equals(p.idempotencyKey())));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentRemotePosting(boolean rollback) throws Exception {
        var text = new PostingSourceText();
        text.setBodySrc(body("first"));
        race(rollback, () -> remotePostings.post(PEER, text, headers));
        text.setBodySrc(body("changed"));
        transaction.executeWithoutResult(status -> remotePostings.post(PEER, text, headers));
        assertEquals(1, started.size());
        assertInstanceOf(RemotePostingPostJob.class, started.getFirst());
        var params = mapper.readValue(pendingParameters(), RemotePostingPostJob.Parameters.class);
        assertEquals("Key1", params.idempotencyKey());
        assertEquals("first", params.sourceText().getBodySrc().getText());
        invokeMethod(jobs, "done", started.getFirst());
        transaction.executeWithoutResult(status -> remotePostings.post(PEER, text, headers));
        assertEquals(2, started.size());
        var next = mapper.readValue(pendingParameters(), RemotePostingPostJob.Parameters.class);
        assertEquals(params.idempotencyKey(), next.idempotencyKey());
        assertEquals("changed", next.sourceText().getBodySrc().getText());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentRemoteComment(boolean rollback) throws Exception {
        var text = new CommentSourceText();
        text.setBodySrc(body("comment"));
        var result = race(rollback, () -> remoteComments.post(PEER, "one", text, headers));
        assertEquals(Result.OK, result);
        text.setBodySrc(body("changed"));
        transaction.executeWithoutResult(status -> remoteComments.post(PEER, "one", text, headers));
        assertEquals(1, started.size());
        assertInstanceOf(RemoteCommentPostJob.class, started.getFirst());
        var params = mapper.readValue(pendingParameters(), RemoteCommentPostJob.Parameters.class);
        assertEquals("Key1", params.idempotencyKey());
        assertEquals("comment", params.sourceText().getBodySrc().getText());
        if (!rollback) {
            verify(subscriptions).subscribeToPostingComments(PEER, "one", SubscriptionReason.COMMENT);
        }
        transaction.executeWithoutResult(status -> remoteComments.post(PEER, "two", text, headers));
        transaction.executeWithoutResult(status -> remoteComments.post(LOCAL, "one", text, headers));
        assertEquals(3, started.size());
        verify(subscriptions, never()).subscribeToPostingComments(LOCAL, "one", SubscriptionReason.COMMENT);
    }

    @Test
    void unkeyedRemoteCreatesAndUpdatesScheduleUnkeyedJobs() {
        var posting = new PostingSourceText();
        posting.setBodySrc(body("unkeyed"));
        var comment = new CommentSourceText();
        comment.setBodySrc(body("unkeyed"));
        transaction.executeWithoutResult(status -> {
            remotePostings.post(PEER, posting, HttpHeaders.EMPTY);
            remotePostings.post(PEER, posting, HttpHeaders.EMPTY);
            remotePostings.put(PEER, "id", posting);
            remoteComments.post(PEER, "id", comment, HttpHeaders.EMPTY);
            remoteComments.post(PEER, "id", comment, HttpHeaders.EMPTY);
            remoteComments.put(PEER, "id", "comment", comment);
        });
        assertEquals(6, started.size());
        assertEquals(6, jdbc.queryForObject("""
            select count(*) from pending_jobs where node_id = ? and parameters::json ->> 'idempotencyKey' is null
            """, Integer.class, nodeId));
    }

    private String pendingParameters() {
        return jdbc.queryForObject("select parameters from pending_jobs where node_id = ?", String.class, nodeId);
    }

    private void assertEntryCount(int count) {
        assertEquals(count, jdbc.queryForObject("select count(*) from entries where node_id = ?", Integer.class, nodeId));
        assertEquals(count, jdbc.queryForObject("""
            select count(*) from entry_revisions r join entries e on e.id = r.entry_id where e.node_id = ?
            """, Integer.class, nodeId));
    }

    private String createPosting(HttpHeaders keys) {
        return transaction.execute(status -> postings.post(posting("posting"), keys).getBody().getId());
    }

    private static PostingText posting(String text) {
        var result = new PostingText();
        result.setBodySrc(body(text));
        result.setBodySrcFormat(SourceFormat.PLAIN_TEXT);
        return result;
    }

    private static CommentText comment() {
        var result = new CommentText();
        result.setBodySrc(body("comment"));
        result.setBodySrcFormat(SourceFormat.PLAIN_TEXT);
        return result;
    }

    private static Body body(String text) {
        var body = new Body();
        body.setText(text);
        return body;
    }

    // Keep the first transaction open until PostgreSQL confirms that the other request is waiting on its lock.
    private <T> T race(boolean rollback, Supplier<T> post) throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            var second = transaction.execute(status -> {
                post.get();
                int pid = (int) entityManager.createNativeQuery("select pg_backend_pid()").getSingleResult();
                var waiter = new CompletableFuture<Integer>();
                var future = CompletableFuture.supplyAsync(() -> transaction.execute(s -> {
                    waiter.complete((int) entityManager.createNativeQuery("select pg_backend_pid()").getSingleResult());
                    return post.get();
                }), executor);
                int waitingPid = waiter.orTimeout(10, TimeUnit.SECONDS).join();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while (!jdbc.queryForObject("select ? = any(pg_blocking_pids(?))", Boolean.class, pid, waitingPid)) {
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                    if (future.isDone()) {
                        throw new AssertionError("Second request completed before commit: " + future.join());
                    }
                    assertTrue(System.nanoTime() < deadline, "Second request never waited on the first");
                }
                assertTrue(started.isEmpty());
                if (rollback) {
                    status.setRollbackOnly();
                }
                return future;
            });
            return second.get(30, TimeUnit.SECONDS);
        }
    }

}

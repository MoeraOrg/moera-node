package org.moera.node.rest;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.moera.lib.node.types.BlockedOperation;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.RemotePostingRepublishAttributes;
import org.moera.lib.node.types.PostingSourceText;
import org.moera.lib.node.types.Result;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.StoryAttributes;
import org.moera.lib.node.types.StoryOperations;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.principal.Principal;
import org.moera.lib.node.types.validate.ValidationFailure;
import org.moera.node.auth.AuthenticationException;
import org.moera.node.auth.UserBlockedException;
import org.moera.node.data.EntryRevision;
import org.moera.node.data.Pick;
import org.moera.node.data.Posting;
import org.moera.node.data.PostingRepository;
import org.moera.node.global.RequestContext;
import org.moera.node.media.MediaOperations;
import org.moera.node.model.ObjectNotFoundFailure;
import org.moera.node.operations.BlockedUserOperations;
import org.moera.node.operations.PostingInfoOperations;
import org.moera.node.option.Options;
import org.moera.node.picker.PickerPool;
import org.moera.node.task.Jobs;
import org.moera.node.util.Transaction;
import org.moera.node.util.Util;
import org.springframework.http.HttpHeaders;

import static org.moera.node.util.MediaTransactionTestSupport.transaction;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RemotePostingControllerTest {

    @Mock
    private RequestContext requestContext;

    @Mock
    private Options options;

    @Mock
    private BlockedUserOperations blockedUserOperations;

    @Mock
    private PickerPool pickerPool;

    @Mock
    private PostingRepository postingRepository;

    @Mock
    private PostingInfoOperations postingInfoOperations;

    @Mock
    private MediaOperations mediaOperations;

    @Mock
    private Jobs jobs;

    @InjectMocks
    private RemotePostingController remotePostingController;

    @Test
    void cachedPostingLookupKeepsTheLocalCopyAfterTheOriginalWasDeleted() {
        UUID nodeId = UUID.randomUUID();
        when(requestContext.nodeId()).thenReturn(nodeId);
        var posting = new Posting();
        posting.setCurrentRevision(new EntryRevision());
        posting.setReceiverDeletedAt(Util.now());
        when(postingRepository.findByReceiverId(nodeId, "remote_0", "original")).thenReturn(Optional.of(posting));
        var info = new PostingInfo();
        when(postingInfoOperations.buildForClient(posting, false)).thenReturn(info);

        Assertions.assertSame(info, remotePostingController.getCached("remote_0", "original"));
        verifyNoInteractions(pickerPool);
    }

    @Test
    void cachedPostingLookupIgnoresMissingAndLocallyDeletedCopies() {
        UUID nodeId = UUID.randomUUID();
        when(requestContext.nodeId()).thenReturn(nodeId);
        var deleted = new Posting();
        deleted.setCurrentRevision(new EntryRevision());
        deleted.setDeletedAt(Util.now());
        when(postingRepository.findByReceiverId(nodeId, "remote_0", "missing")).thenReturn(Optional.empty());
        when(postingRepository.findByReceiverId(nodeId, "remote_0", "deleted")).thenReturn(Optional.of(deleted));

        for (String id : List.of("missing", "deleted")) {
            var failure = Assertions.assertThrows(
                ObjectNotFoundFailure.class,
                () -> remotePostingController.getCached("remote_0", id)
            );
            Assertions.assertEquals("posting.not-found", failure.getErrorCode());
        }
        verifyNoInteractions(postingInfoOperations, pickerPool);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void republishDownloadsPostingForEveryPublicationOnlyAfterCommit(boolean commit) throws Exception {
        when(requestContext.isAdmin(Scope.ADD_POST)).thenReturn(true);
        when(requestContext.isAdmin(Scope.UPDATE_FEEDS)).thenReturn(true);
        StoryAttributes timeline = publication("timeline", 1000L, true, true, false, true);
        StoryAttributes news = publication("news", 2000L, false, false, true, false);
        timeline.setExternalSourceUri(List.of("https://one.example/story", "https://two.example/story"));
        news.setExternalSourceUri(List.of("https://news.example/story"));
        StoryOperations storyOperations = new StoryOperations();
        storyOperations.setView(Principal.SIGNED);
        timeline.setOperations(storyOperations);
        RemotePostingRepublishAttributes attributes = attributes(List.of(timeline, news));

        doCallRealMethod().when(pickerPool).pickAfterCommit(any(Pick.class));
        Transaction tx = transaction();
        Runnable republish = () -> {
            remotePostingController.republish("remote", "posting", attributes);
            verify(pickerPool, never()).pick(any(Pick.class));
            if (!commit) {
                throw new IllegalStateException("rollback");
            }
        };
        if (commit) {
            tx.executeWrite(republish);
        } else {
            Assertions.assertThrows(IllegalStateException.class, () -> tx.executeWrite(republish));
            verify(pickerPool, never()).pick(any(Pick.class));
            return;
        }

        ArgumentCaptor<Pick> captor = ArgumentCaptor.forClass(Pick.class);
        verify(pickerPool, times(2)).pick(captor.capture());
        assertPick(captor.getAllValues().get(0), "timeline", 1000L, true, true, false, true);
        assertPick(captor.getAllValues().get(1), "news", 2000L, false, false, true, false);
        Assertions.assertEquals(
            Principal.SIGNED,
            captor.getAllValues().get(0).getStoryViewPrincipal()
        );
        Assertions.assertEquals(Principal.UNSET, captor.getAllValues().get(1).getStoryViewPrincipal());
        Assertions.assertArrayEquals(
            new String[]{"https://one.example/story", "https://two.example/story"},
            captor.getAllValues().get(0).getExternalSourceUri()
        );
        Assertions.assertArrayEquals(
            new String[]{"https://news.example/story"},
            captor.getAllValues().get(1).getExternalSourceUri()
        );
    }

    @Test
    void savingRemotePostingLeavesExistingRecommendationStatusIntact() {
        when(requestContext.isAdmin(Scope.ADD_POST)).thenReturn(true);
        when(requestContext.isAdmin(Scope.UPDATE_FEEDS)).thenReturn(true);
        StoryAttributes saved = publication("favorites", 1000L, false, true, true, false);

        remotePostingController.republish("remote_0", "posting", attributes(List.of(saved)));

        var captor = ArgumentCaptor.forClass(Pick.class);
        verify(pickerPool).pickAfterCommit(captor.capture());
        Assertions.assertNull(captor.getValue().getRecommended());
        Assertions.assertFalse(captor.getValue().isAllowMultiple());
    }

    @Test
    void republishRequiresPermissionToCreatePosting() {
        when(requestContext.getClientName(Scope.ADD_POST)).thenReturn("client");
        when(requestContext.getOptions()).thenReturn(options);
        when(options.getBool("posting.non-admin.allowed")).thenReturn(false);
        RemotePostingRepublishAttributes attributes = attributes(List.of());

        Assertions.assertThrows(
            AuthenticationException.class,
            () -> remotePostingController.republish("remote", "posting", attributes)
        );

        verifyNoInteractions(pickerPool);
    }

    @Test
    void republishRequiresClientPermissionToCreatePosting() {
        RemotePostingRepublishAttributes attributes = attributes(List.of());

        Assertions.assertThrows(
            AuthenticationException.class,
            () -> remotePostingController.republish("remote", "posting", attributes)
        );

        verifyNoInteractions(pickerPool);
    }

    @Test
    void republishAllowsClientWithPermissionWhenNonAdminPostingIsEnabled() {
        when(requestContext.getClientName(Scope.ADD_POST)).thenReturn("client");
        when(requestContext.getOptions()).thenReturn(options);
        when(options.getBool("posting.non-admin.allowed")).thenReturn(true);
        RemotePostingRepublishAttributes attributes = attributes(List.of());

        Result result = remotePostingController.republish("remote", "posting", attributes);

        Assertions.assertSame(Result.OK, result);
        verifyNoInteractions(pickerPool);
    }

    @Test
    void republishRequiresPermissionToUpdateFeeds() {
        when(requestContext.isAdmin(Scope.ADD_POST)).thenReturn(true);
        RemotePostingRepublishAttributes attributes = attributes(List.of(new StoryAttributes()));

        Assertions.assertThrows(
            AuthenticationException.class,
            () -> remotePostingController.republish("remote", "posting", attributes)
        );

        verifyNoInteractions(pickerPool);
    }

    @Test
    void republishIsRejectedWhenPostingIsBlocked() {
        when(requestContext.isAdmin(Scope.ADD_POST)).thenReturn(true);
        when(requestContext.isAdmin(Scope.UPDATE_FEEDS)).thenReturn(true);
        when(blockedUserOperations.isBlocked(BlockedOperation.POSTING)).thenReturn(true);
        RemotePostingRepublishAttributes attributes = attributes(List.of(new StoryAttributes()));

        Assertions.assertThrows(
            UserBlockedException.class,
            () -> remotePostingController.republish("remote", "posting", attributes)
        );

        verifyNoInteractions(pickerPool);
    }

    @Test
    void republishRequiresPublications() {
        assertRepublishRejected(attributes(null), "posting.publications.missing");
    }

    @Test
    void republishRequiresRemoteFeedName() {
        RemotePostingRepublishAttributes attributes = attributes(List.of());
        attributes.setRemoteFeedName("");

        assertRepublishRejected(attributes, "posting.remote-feed-name.blank");
    }

    @Test
    void republishRejectsNullPublication() {
        assertRepublishRejected(attributes(Arrays.asList((StoryAttributes) null)), "posting.publications.missing");
    }

    @Test
    void republishRejectsNullExternalSourceBeforeQueueingPicks() {
        StoryAttributes publication = new StoryAttributes();
        publication.setExternalSourceUri(Arrays.asList("https://valid.example/story", null));
        assertRepublishRejected(attributes(List.of(publication)), "story.external-source-uri.missing");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void remotePostingSubmissionRejectsNullExternalSourceBeforeSchedulingJobs(boolean updating) {
        StoryAttributes publication = new StoryAttributes();
        publication.setExternalSourceUri(Arrays.asList("https://valid.example/story", null));
        PostingSourceText text = new PostingSourceText();
        text.setBodySrc(new Body(Body.EMPTY));
        text.setPublications(List.of(publication));

        ValidationFailure failure = Assertions.assertThrows(ValidationFailure.class, () -> {
            if (updating) {
                remotePostingController.put("remote", "posting", text);
            } else {
                remotePostingController.post("remote", text, HttpHeaders.EMPTY);
            }
        });

        Assertions.assertEquals("story.external-source-uri.missing", failure.getErrorCode());
        verifyNoInteractions(jobs);
    }

    private void assertRepublishRejected(RemotePostingRepublishAttributes attributes, String errorCode) {
        ValidationFailure failure = Assertions.assertThrows(
            ValidationFailure.class,
            () -> remotePostingController.republish("remote", "posting", attributes)
        );

        Assertions.assertEquals(errorCode, failure.getErrorCode());
        verifyNoInteractions(pickerPool);
    }

    private static RemotePostingRepublishAttributes attributes(List<StoryAttributes> publications) {
        RemotePostingRepublishAttributes attributes = new RemotePostingRepublishAttributes();
        attributes.setRemoteFeedName("remote-feed");
        attributes.setPublications(publications);
        return attributes;
    }

    private static StoryAttributes publication(
        String feedName,
        long publishAt,
        boolean pinned,
        boolean viewed,
        boolean read,
        boolean satisfied
    ) {
        StoryAttributes publication = new StoryAttributes();
        publication.setFeedName(feedName);
        publication.setPublishAt(publishAt);
        publication.setPinned(pinned);
        publication.setViewed(viewed);
        publication.setRead(read);
        publication.setSatisfied(satisfied);
        return publication;
    }

    private static void assertPick(
        Pick pick,
        String feedName,
        long publishAt,
        boolean pinned,
        boolean viewed,
        boolean read,
        boolean satisfied
    ) {
        Assertions.assertEquals("remote", pick.getRemoteNodeName());
        Assertions.assertEquals("posting", pick.getRemotePostingId());
        Assertions.assertEquals("remote-feed", pick.getRemoteFeedName());
        Assertions.assertEquals(feedName, pick.getFeedName());
        Assertions.assertEquals(publishAt, pick.getPublishAt().toInstant().getEpochSecond());
        Assertions.assertEquals(pinned, pick.isPinned());
        Assertions.assertEquals(viewed, pick.isViewed());
        Assertions.assertEquals(read, pick.isRead());
        Assertions.assertEquals(satisfied, pick.isSatisfied());
        Assertions.assertTrue(pick.isAllowMultiple());
    }

}

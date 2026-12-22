package org.moera.node.rest.task;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.moera.lib.http.Header;
import org.moera.lib.http.OkHttpTransport;
import org.moera.lib.http.Response;
import org.moera.lib.node.exception.MoeraNodeConnectionException;
import org.moera.lib.node.types.CommentSourceText;
import org.moera.lib.node.types.MediaAttachment;
import org.moera.lib.node.types.MediaCaptionText;
import org.moera.lib.node.types.PostingSourceText;
import org.moera.lib.node.types.PrivateMediaFileInfo;
import org.moera.node.api.naming.NamingCache;
import org.moera.node.api.naming.RegisteredNameDetails;
import org.moera.node.api.node.NodeApi;
import org.moera.node.config.Config;
import org.moera.node.global.UniversalContext;
import org.moera.node.media.MediaOperations;
import org.moera.node.operations.RecommendationLanguageOperations;
import org.moera.node.task.Jobs;
import org.moera.node.util.Transaction;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.util.ReflectionTestUtils.getField;
import static org.springframework.test.util.ReflectionTestUtils.setField;

class RemoteEntryIdempotencyTest {

    private static final String PEER = "peer_0";
    private static final String KEY = "Submission-42";
    private static final String STATE = """
        {
            "sourceText": {}, "uncompressedMediaChecked": true, "target": {}, "targetAvatarMediaFileLoaded": true,
            "ownerAvatarUploaded": true, "uploadedRemoteMediaCached": true, "postingText": {}
        }
        """;

    private final ObjectMapper mapper = new ObjectMapper();
    private final NodeApi nodeApi = new NodeApi();

    @BeforeEach
    void setUp() {
        var naming = mock(NamingCache.class);
        when(naming.get(PEER)).thenReturn(new RegisteredNameDetails(PEER, "https://peer.example", null));
        setField(nodeApi, "namingCache", naming);
        setField(nodeApi, "config", new Config());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void retryAfterLostResponseUsesPersistedKey(boolean comment) throws Exception {
        var requests = new ArrayList<List<Header>>();
        var response = mock(Response.class);
        when(response.code()).thenReturn(200);
        when(response.body()).thenReturn(comment ? "{\"comment\":{\"id\":\"saved\"}}" : "{\"id\":\"saved\"}");
        try (var transports = mockConstruction(OkHttpTransport.class, (transport, context) ->
            when(transport.call(any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
                Collection<Header> headers = call.getArgument(2);
                requests.add(headers.stream().filter(h -> h.name().equals("Idempotency-Key")).toList());
                if (requests.size() == 1) {
                    throw new IOException("Lost response");
                }
                return response;
            })
        )) {
            String parameters = mapper.writeValueAsString(comment
                ? new RemoteCommentPostJob.Parameters(PEER, "parent", null, new CommentSourceText(), KEY)
                : new RemotePostingPostJob.Parameters(PEER, null, new PostingSourceText(), KEY));
            assertThrows(MoeraNodeConnectionException.class, () -> execute(comment, parameters));
            assertEquals("saved", execute(comment, parameters));
            String legacy = comment
                ? "{\"targetNodeName\":\"peer_0\",\"postingId\":\"parent\",\"sourceText\":{}}"
                : "{\"targetNodeName\":\"peer_0\",\"sourceText\":{}}";
            assertEquals("saved", execute(comment, legacy));
            assertEquals(3, transports.constructed().size());
            var header = List.of(Header.of("Idempotency-Key", KEY));
            assertEquals(List.of(header, header, List.of()), requests);
        }
    }

    @Test
    void captionUpdateDoesNotInheritCreateKey() {
        var job = new RemotePostingPostJob();
        var jobs = mock(Jobs.class);
        var nodeId = UUID.randomUUID();
        var context = mock(UniversalContext.class);
        when(context.nodeId()).thenReturn(nodeId);
        setField(job, "jobs", jobs);
        setField(job, "universalContext", context);
        job.setParameters(mapper.writeValueAsString(
            new RemotePostingPostJob.Parameters(PEER, null, new PostingSourceText(), KEY)
        ), mapper);

        var media = new PrivateMediaFileInfo();
        media.setId("media");
        var attachment = new MediaAttachment();
        attachment.setMedia(media);
        attachment.setPostingId("caption");
        var caption = new MediaCaptionText();
        caption.setMediaId(media.getId());
        var text = new PostingSourceText();
        job.updateCaptions(PEER, List.of(attachment), List.of(caption), ignored -> text);
        verify(jobs).run(
            RemotePostingPostJob.class,
            new RemotePostingPostJob.Parameters(PEER, "caption", text, null),
            nodeId
        );
    }

    private String execute(boolean comment, String parameters) throws Exception {
        if (comment) {
            var job = new RemoteCommentPostJob();
            prepare(job);
            job.setParameters(parameters, mapper);
            job.setState(STATE.replace("\"postingText\": {}", """
                "postingInfo": {}, "repliedToLoaded": true, "commentText": {}
                """), mapper);
            job.execute();
            return ((RemoteCommentPostJob.State) getField(job, "state")).getCommentInfo().getId();
        }
        var job = new RemotePostingPostJob();
        prepare(job);
        job.setParameters(parameters, mapper);
        job.setState(STATE, mapper);
        job.execute();
        return ((RemotePostingPostJob.State) getField(job, "state")).getPostingInfo().getId();
    }

    private void prepare(RemoteEntryPostJob<?, ?> job) {
        setField(job, "jobs", mock(Jobs.class));
        setField(job, "tx", mock(Transaction.class));
        setField(job, "nodeApi", nodeApi);
        setField(job, "universalContext", mock(UniversalContext.class));
        setField(job, "mediaOperations", mock(MediaOperations.class));
        setField(job, "recommendationLanguageOperations", mock(RecommendationLanguageOperations.class));
    }

}

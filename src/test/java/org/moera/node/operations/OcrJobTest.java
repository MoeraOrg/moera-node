package org.moera.node.operations;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.moera.node.config.Config;
import org.moera.node.data.MediaFile;
import org.moera.node.data.MediaFileOwnerRepository;
import org.moera.node.data.MediaFileRepository;
import org.moera.node.data.PendingJob;
import org.moera.node.data.PendingJobRepository;
import org.moera.node.data.RecognitionStatus;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.media.MediaFileContent;
import org.moera.node.media.MediaOperations;
import org.moera.node.ocrspace.OcrSpace;
import org.moera.node.task.Jobs;
import org.moera.node.task.StopJob;
import org.moera.node.task.StopJobException;
import org.moera.node.util.Transaction;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OcrJobTest {

    private final OcrSpace ocrSpace = new OcrSpace();
    private final ObjectMapper mapper = new ObjectMapper();
    private final Jobs jobs = new Jobs();
    private final Transaction tx = new Transaction();
    private final List<String> engines = new ArrayList<>();
    private DirectServeOperations direct;
    private MediaFileRepository files;
    private MediaFileOwnerRepository owners;
    private PendingJob pending;

    @BeforeEach
    void setUp() {
        engines.clear();
        MediaFile file = new MediaFile();
        file.setId("hash");
        file.setMimeType("image/jpeg");
        files = mock(MediaFileRepository.class);
        when(files.findById("hash")).thenReturn(Optional.of(file));
        owners = mock(MediaFileOwnerRepository.class);

        Config config = new Config();
        config.getMedia().setOcrService("ocrspace");
        config.getMedia().setOcrServiceKey("test");
        direct = mock(DirectServeOperations.class);
        when(direct.directUrl(file)).thenReturn("https://example.org/image.jpg");
        ReflectionTestUtils.setField(ocrSpace, "config", config);
        ReflectionTestUtils.setField(ocrSpace, "objectMapper", mapper);
        ReflectionTestUtils.setField(ocrSpace, "directServeOperations", direct);

        pending = new PendingJob();
        pending.setId(UUID.randomUUID());
        PendingJobRepository repository = mock(PendingJobRepository.class);
        when(repository.findById(pending.getId())).thenReturn(Optional.of(pending));
        ReflectionTestUtils.setField(jobs, "pendingJobRepository", repository);
        ReflectionTestUtils.setField(jobs, "tx", tx);
        ReflectionTestUtils.setField(jobs, "objectMapper", mapper);
    }

    private OcrJob job() {
        OcrJob job = new OcrJob();
        job.setParameters(mapper.writeValueAsString(new OcrJob.Parameters("hash")), mapper);
        if (pending.getState() != null) {
            job.setState(pending.getState(), mapper);
        }
        ReflectionTestUtils.setField(job, "id", pending.getId());
        ReflectionTestUtils.setField(job, "jobs", jobs);
        ReflectionTestUtils.setField(job, "tx", tx);
        ReflectionTestUtils.setField(job, "mediaFileRepository", files);
        ReflectionTestUtils.setField(job, "mediaFileOwnerRepository", owners);
        ReflectionTestUtils.setField(job, "ocrSpace", ocrSpace);
        return job;
    }

    private void respond(String... texts) {
        var responses = Arrays.asList(texts).iterator();
        var client = new OkHttpClient.Builder().addInterceptor(chain -> {
            var body = (MultipartBody) chain.request().body();
            var engine = body.parts().stream()
                .filter(part -> part.headers().get("Content-Disposition").contains("name=\"OCREngine\""))
                .findFirst().orElseThrow();
            var buffer = new Buffer();
            engine.body().writeTo(buffer);
            String version = buffer.readUtf8();
            engines.add(version);
            if ("3".equals(version)) {
                var state = mapper.readValue(pending.getState(), OcrJob.State.class);
                assertTrue(state.isEngine2Completed());
                assertTrue(state.isUseEngine3());
            }
            if (!responses.hasNext()) {
                throw new IOException("Connection lost");
            }
            String json = """
                {"OCRExitCode":1,"ParsedResults":[{"FileParseExitCode":1,"ParsedText":%s}]}
                """.formatted(mapper.writeValueAsString(responses.next()));
            return new Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(ResponseBody.create(json, MediaType.get("application/json")))
                .build();
        }).build();
        ReflectionTestUtils.setField(ocrSpace, "client", client);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " \r\n ")
    void emptyResultFinishesWithoutEngine3(String text) {
        respond(text);
        OcrJob job = job();
        var state = assertInstanceOf(OcrJob.State.class, ReflectionTestUtils.getField(job, "state"));
        job.execute();

        assertTrue(state.isEngine2Completed());
        assertEquals(List.of("2"), engines);
        verify(files).recordEngine2Result("hash", RecognitionStatus.EMPTY, text, null);
        verify(files, never()).recordEngine3Result(any(), any());
        verify(files).recognized(eq("hash"), isNull(), any());
        verifyNoInteractions(owners);
    }

    @Test
    void acceptedTextIsNormalizedWithoutEngine3() {
        String rawText = "  This is a simple\n  English sentence. ";
        respond(rawText);
        job().execute();

        assertEquals(List.of("2"), engines);
        verify(files).recordEngine2Result("hash", RecognitionStatus.GOOD, rawText, 0.0);
        verify(files, never()).recordEngine3Result(any(), any());
        verify(files).recognized(eq("hash"), eq("This is a simple English sentence."), any());
    }

    @Test
    void unrecognizedLanguageSkipsSpellingCheckAndUsesEngine3() {
        respond("12345", "12345");
        job().execute();

        assertEquals(List.of("2", "3"), engines);
        verify(files).recordEngine2Result("hash", RecognitionStatus.UNRECOGNIZED_LANGUAGE, "12345", null);
        verify(files).recordEngine3Result("hash", RecognitionStatus.GOOD);
        verify(files).recognized(eq("hash"), eq("12345"), any());
    }

    @Test
    void gibberishKeepsRawTextAndErrorRatioOfNormalizedText() {
        String misspelling = "xzqzxqzxqzxqzxqz";
        String rawText = "  This is a very long word:\n  " + misspelling;
        double ratio = (double) misspelling.length() / ("This is a very long word: " + misspelling).length();
        respond(rawText, "corrected");
        job().execute();

        assertEquals(List.of("2", "3"), engines);
        verify(files).recordEngine2Result("hash", RecognitionStatus.GIBBERISH, rawText, ratio);
        verify(files).recordEngine3Result("hash", RecognitionStatus.GOOD);
        verify(files).recognized(eq("hash"), eq("corrected"), any());
    }

    @Test
    void rejectedFileUploadUsesEngine3EvenWhenItsResultIsEmpty(@TempDir Path directory) throws IOException {
        when(direct.directUrl(any(MediaFile.class))).thenReturn(null);
        MediaOperations media = mock(MediaOperations.class);
        Path path = Files.createFile(directory.resolve("image.jpg"));
        when(media.openContent(any())).thenReturn(new MediaFileContent(path, false));
        ReflectionTestUtils.setField(ocrSpace, "mediaOperations", media);
        respond("日本語", "");
        job().execute();

        assertEquals(List.of("2", "3"), engines);
        verify(files).recordEngine2Result("hash", RecognitionStatus.BAD_SCRIPT, "日本語", null);
        verify(files).recordEngine3Result("hash", RecognitionStatus.EMPTY);
        verify(files).recognized(eq("hash"), eq(""), any());
        verifyNoInteractions(owners);
    }

    @Test
    void rejectedTextResumesWithEngine3AndPreservesItsOutput() {
        respond("日本語");
        assertEquals(StopJob.RETRY, assertThrows(StopJobException.class, job()::execute).getType());
        assertEquals(List.of("2", "3"), engines);
        verify(files).recordEngine2Result("hash", RecognitionStatus.BAD_SCRIPT, "日本語", null);
        verify(files, never()).recordEngine3Result(any(), any());
        verify(files, never()).recognized(any(), any(), any());

        String text = "  שלום  עולם\r\n日本語\n";
        respond(text);
        job().execute();

        assertEquals(List.of("2", "3", "3"), engines);
        verify(files).recordEngine2Result("hash", RecognitionStatus.BAD_SCRIPT, "日本語", null);
        verify(files).recordEngine3Result("hash", RecognitionStatus.GOOD);
        verify(files).recognized(eq("hash"), eq(text), any());
    }

}

package org.moera.node.operations;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import jakarta.inject.Inject;

import org.moera.lib.util.LogUtil;
import org.moera.node.data.MediaFile;
import org.moera.node.data.MediaFileOwnerRepository;
import org.moera.node.data.MediaFileRepository;
import org.moera.node.liberin.model.MediaRecognizedTextUpdatedLiberin;
import org.moera.node.media.MediaFileNotAvailableException;
import org.moera.node.ocrspace.OcrSpace;
import org.moera.node.ocrspace.OcrSpaceConnectionException;
import org.moera.node.ocrspace.OcrSpaceInvalidResponseException;
import org.moera.node.task.Job;
import org.moera.node.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.ObjectUtils;
import org.springframework.util.StringUtils;
import tools.jackson.databind.ObjectMapper;

public class OcrJob extends Job<OcrJob.Parameters, OcrJob.State> {

    public record Parameters(
        String mediaFileId
    ) {
    }

    public static class State {

        private boolean engine2Completed;
        private boolean useEngine3;
        private String text;

        public State() {
        }

        public boolean isEngine2Completed() {
            return engine2Completed;
        }

        public void setEngine2Completed(boolean engine2Completed) {
            this.engine2Completed = engine2Completed;
        }

        public boolean isUseEngine3() {
            return useEngine3;
        }

        public void setUseEngine3(boolean useEngine3) {
            this.useEngine3 = useEngine3;
        }

        public String getText() {
            return text;
        }

        public void setText(String text) {
            this.text = text;
        }

    }

    private static final Logger log = LoggerFactory.getLogger(OcrJob.class);

    @Inject
    private MediaFileRepository mediaFileRepository;

    @Inject
    private MediaFileOwnerRepository mediaFileOwnerRepository;

    @Inject
    private OcrOperations ocrOperations;

    @Inject
    private OcrSpace ocrSpace;

    public OcrJob() {
        state = new State();
        exponentialRetry("PT1H", "P7D");
    }

    @Override
    protected void setParameters(String parameters, ObjectMapper objectMapper) {
        this.parameters = objectMapper.readValue(parameters, OcrJob.Parameters.class);
    }

    @Override
    protected void setState(String state, ObjectMapper objectMapper) {
        this.state = objectMapper.readValue(state, State.class);
    }

    @Override
    protected void started() {
        super.started();
        log.info("Starting OCR of media file {}", LogUtil.format(parameters.mediaFileId));
    }

    @Override
    protected void execute() {
        MediaFile mediaFile = tx.executeRead(() ->
            mediaFileRepository.findById(parameters.mediaFileId).orElse(null)
        );
        if (mediaFile == null) {
            log.warn("Media file {} not found", LogUtil.format(parameters.mediaFileId));
            success();
        }

        try {
            String text = recognize(mediaFile);
            tx.executeWrite(() -> mediaFileRepository.recognized(parameters.mediaFileId, text, Util.now()));
            if (!ObjectUtils.isEmpty(text)) {
                tx.executeWrite(() -> updateText(mediaFile, text));
            }
        } catch (MediaFileNotAvailableException e) {
            log.warn("Media file {} has no local copy", LogUtil.format(parameters.mediaFileId));
            success();
        } catch (OcrSpaceConnectionException | OcrSpaceInvalidResponseException e) {
            log.error("Error during OCR of media file {}: {}", LogUtil.format(parameters.mediaFileId), e.getMessage());
            retry();
        }
    }

    private String recognize(MediaFile mediaFile) throws MediaFileNotAvailableException {
        if (!state.engine2Completed) {
            String text = ocrSpace.recognize(mediaFile, OcrSpace.Engine.V2);
            if (StringUtils.hasText(text)) {
                state.text = ocrSpace.filterGibberish(text);
                state.useEngine3 = state.text == null;
            }
            state.engine2Completed = true;
            checkpoint();
        }
        return state.useEngine3 ? ocrSpace.recognize(mediaFile, OcrSpace.Engine.V3) : state.text;
    }

    private void updateText(MediaFile mediaFile, String text) {
        var owners = mediaFileOwnerRepository.findAllByFile(mediaFile.getId());
        for (var owner : owners) {
            universalContext.associate(owner.getNodeId());
            ocrOperations.update(owner, text);
            send(new MediaRecognizedTextUpdatedLiberin(owner.getId(), text));
        }
    }

    @Override
    protected void succeeded() {
        super.succeeded();
        log.info("Succeeded OCR of media file {}", LogUtil.format(parameters.mediaFileId));
    }

    @Override
    protected void failed() {
        super.failed();
        log.info("Failed OCR of media file {}", LogUtil.format(parameters.mediaFileId));
        tx.executeWriteQuietly(() ->
            mediaFileRepository.assignRecognizeAt(
                parameters.mediaFileId, Timestamp.from(Instant.now().plus(31, ChronoUnit.DAYS))
            )
        );
    }

}

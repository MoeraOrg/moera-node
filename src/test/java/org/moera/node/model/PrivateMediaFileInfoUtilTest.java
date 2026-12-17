package org.moera.node.model;

import java.util.UUID;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.moera.node.data.MediaFile;
import org.moera.node.data.MediaFileOwner;
import org.moera.node.media.MediaOperations;

public class PrivateMediaFileInfoUtilTest {

    @Test
    void svgIsReturnedAsAttachment() {
        MediaFileOwner owner = owner(false, false);
        owner.getMediaFile().setMimeType("image/svg+xml");

        var info = PrivateMediaFileInfoUtil.build(owner, null, null);

        Assertions.assertEquals(true, info.getAttachment());
        Assertions.assertEquals("image/svg+xml", info.getMimeType());
        Assertions.assertTrue(info.getPreviews().isEmpty());
    }

    @Test
    void compressedMediaIdIsExposedWhenCompressionIsComplete() {
        MediaFileOwner owner = owner(true, true);
        MediaFileOwner compressedOwner = owner(false, true);
        owner.setCompressedOwner(compressedOwner);

        Assertions.assertEquals(
            compressedOwner.getId().toString(),
            PrivateMediaFileInfoUtil.build(owner, null, null).getCompressedMediaId()
        );
    }

    @ParameterizedTest
    @CsvSource({"false, false, false", "false, true, false", "true, false, false", "true, true, true"})
    void pendingCompressionRequiresBothFlags(boolean uncompressed, boolean downsize, boolean pending) {
        MediaFileOwner owner = owner(uncompressed, downsize);
        var info = PrivateMediaFileInfoUtil.build(owner, null, null);

        Assertions.assertEquals(pending, MediaOperations.awaitingVideoCompression(owner));
        Assertions.assertEquals(pending ? Boolean.TRUE : null, info.getUncompressed());
        Assertions.assertNull(info.getCompressedMediaId());
    }

    private static MediaFileOwner owner(boolean uncompressed, boolean downsize) {
        MediaFile file = new MediaFile();
        file.setId("hash");
        file.setMimeType("video/mp4");
        file.setUncompressed(uncompressed);

        MediaFileOwner owner = new MediaFileOwner();
        owner.setId(UUID.randomUUID());
        owner.setMediaFile(file);
        owner.setDownsize(downsize);
        owner.setMalwareMarks("test");
        return owner;
    }

}

package org.moera.node.text;

import java.util.List;
import jakarta.inject.Inject;

import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.SourceFormat;
import org.moera.lib.node.types.body.Body;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.data.EntryRevision;
import org.moera.node.global.ServeContext;
import org.moera.node.global.UniversalContext;
import org.moera.node.media.LocalRemoteMedia;
import org.moera.node.model.BodyUtil;
import org.moera.node.text.sanitizer.HtmlSanitizer;
import org.moera.node.text.shorten.Shortener;
import org.springframework.stereotype.Component;
import org.springframework.util.ObjectUtils;

@Component
public class TextConverter {

    @Inject
    private DirectServeOperations directServeOperations;

    @Inject
    private UniversalContext universalContext;

    @Inject
    private MarkdownConverter markdownConverter;

    public String toHtml(SourceFormat format, String source) {
        return switch (format) {
            case PLAIN_TEXT -> PlainTextConverter.toHtml(source);
            case HTML, HTML__VISUAL -> source;
            case MARKDOWN -> markdownConverter.toHtml(source);
            default -> throw new IllegalArgumentException("Unknown source format: " + format.name());
        };
    }

    public Body toHtml(SourceFormat format, Body source) {
        if (format == SourceFormat.HTML || format == SourceFormat.HTML__VISUAL) {
            return source;
        }

        Body converted = BodyUtil.cloneWithoutText(source);
        converted.setSubject(source.getSubject());
        converted.setText(toHtml(format, source.getText()));
        return converted;
    }

    public void toRevision(
        Body bodySrc,
        Body sourceBody,
        BodyFormat bodyFormat,
        Body sourceBodyPreview,
        boolean isSigned,
        List<LocalRemoteMedia> media,
        boolean collapseQuotations,
        boolean noFollowOnLinks,
        EntryRevision revision
    ) {
        ServeContext serveContext = new ServeContext(directServeOperations, universalContext.getOptions());
        Body body = new Body();
        if (!isSigned && sourceBody == null) {
            if (bodySrc != null) {
                if (revision.getBodySrcFormat() != SourceFormat.APPLICATION) {
                    revision.setBodySrc(bodySrc.getEncoded());
                    body = toHtml(revision.getBodySrcFormat(), bodySrc);
                    revision.setBody(body.getEncoded());
                    revision.setSaneBody(
                        HtmlSanitizer.sanitizeIfNeeded(body, false, media, noFollowOnLinks, serveContext)
                    );
                    revision.setBodyFormat(BodyFormat.MESSAGE.getValue());
                    Body bodyPreview = Shortener.shorten(body, hasAttachedGallery(body, media));
                    if (bodyPreview != null) {
                        revision.setBodyPreview(bodyPreview.getEncoded());
                        revision.setSaneBodyPreview(
                            HtmlSanitizer.sanitizeIfNeeded(bodyPreview, true, media, noFollowOnLinks, serveContext)
                        );
                    } else {
                        revision.setBodyPreview(Body.EMPTY);
                        revision.setSaneBodyPreview(
                            HtmlSanitizer.sanitizeIfNeeded(body, true, media, noFollowOnLinks, serveContext)
                        );
                    }
                } else {
                    revision.setBodySrc(Body.EMPTY);
                    revision.setBody(bodySrc.getEncoded());
                    revision.setSaneBody(null);
                    revision.setBodyFormat(BodyFormat.APPLICATION.getValue());
                }
            }
        } else {
            revision.setBodySrc(bodySrc.getEncoded());
            revision.setBodyFormat(bodyFormat.getValue());
            if (BodyFormat.MESSAGE.equals(bodyFormat)) {
                body = sourceBody;
                revision.setBody(sourceBody.getEncoded());
                revision.setSaneBody(
                    HtmlSanitizer.sanitizeIfNeeded(body, false, media, noFollowOnLinks, serveContext)
                );

                revision.setBodyPreview(sourceBodyPreview.getEncoded());
                revision.setSaneBodyPreview(HtmlSanitizer.sanitizeIfNeeded(
                    !ObjectUtils.isEmpty(sourceBodyPreview.getText()) ? sourceBodyPreview : body,
                    true,
                    media,
                    noFollowOnLinks,
                    serveContext
                ));
            } else {
                revision.setBody(sourceBody.getEncoded());
                revision.setSaneBody(null);
            }
        }
        headingToRevision(body, media, collapseQuotations, revision);
    }

    public static void headingToRevision(
        Body body, List<LocalRemoteMedia> media, boolean collapseQuotations, EntryRevision revision
    ) {
        if (!revision.getBodyFormat().equals(BodyFormat.APPLICATION.getValue())) {
            String heading = HeadingExtractor.extractHeading(body, media, collapseQuotations);
            revision.setHeading(heading);
            revision.setDescription(HeadingExtractor.extractDescription(body, media, collapseQuotations, heading));
        }
    }

    private static boolean hasAttachedGallery(Body body, List<LocalRemoteMedia> media) {
        if (ObjectUtils.isEmpty(media)) {
            return false;
        }
        int embeddedCount = MediaExtractor.extractMediaFileIds(body).size();
        return media.size() > embeddedCount;
    }

}

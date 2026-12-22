package org.moera.node.model;

import org.moera.lib.node.types.body.Body;

// The response can share one read-only Body when the encoded source and rendered text are identical.
// This object is immutable and used for caching Body objects during the processing of posting/comment/draft text.
public record EntryBodies(Body source, Body body) {

    static EntryBodies decode(String source, String body) {
        Body decoded = new Body(body);
        if (source == null) {
            return new EntryBodies(null, decoded);
        }
        return new EntryBodies(source.equals(body) ? decoded : new Body(source), decoded);
    }

}

package org.moera.node.data;

import java.util.UUID;

import org.moera.lib.node.types.principal.Principal;

public record PostingViewAccessData(UUID parentMediaEntryId, Principal view) {

    public PostingViewAccessData(Posting posting) {
        this(
            posting.getParentMediaEntry() != null ? posting.getParentMediaEntry().getId() : null,
            posting.getViewCompound()
        );
    }

    public PostingViewAccessData(UUID parentMediaEntryId, Principal parentView, Principal view) {
        this(parentMediaEntryId, parentView.withSubordinate(view));
    }

    public boolean isPublic() {
        return parentMediaEntryId == null && view.isPublic();
    }

}

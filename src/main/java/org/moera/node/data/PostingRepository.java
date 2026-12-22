package org.moera.node.data;

import java.sql.Timestamp;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface PostingRepository extends JpaRepository<Posting, UUID> {

    String CONDITION_UNLINKED = """
        p.deletedAt is null and p.parentMediaEntry is null
        and not exists(select s.id from Story s where s.entry.id = p.id)
        and not exists(select le.id from LinkedEntry le where le.linkedEntry.id = p.id)
        """;

    @Query("""
        select new org.moera.node.data.MediaPostingId(p.id, p.parentMedia.id, p.parentRemoteMedia.id)
        from Posting p
        where (p.parentMediaEntry.id = ?1 or ?1 is null and p.parentMediaEntry is null) and (p.parentMedia.id in ?2
            or p.parentRemoteMedia.id in ?3)
        """)
    List<MediaPostingId> findMediaPostingIds(
        UUID parentEntryId, Collection<UUID> mediaFileOwnerIds, Collection<UUID> remoteMediaFileIds
    );

    @Query("select p from Posting p where p.nodeId = ?1 and p.id = ?2 and p.deletedAt is null")
    Optional<Posting> findByNodeIdAndId(UUID nodeId, UUID id);

    @Query("""
        select new org.moera.node.data.PostingViewAccessData(
            p.parentMediaEntry.id, p.parentViewPrincipal, p.viewPrincipal
        )
        from Posting p
        where p.nodeId = ?1 and p.id = ?2 and p.deletedAt is null and p.currentRevision is not null
        """)
    Optional<PostingViewAccessData> findViewAccessData(UUID nodeId, UUID id);

    @Query("select p from Posting p where p.nodeId = ?1 and p.id = ?2")
    Optional<Posting> findByNodeIdAndIdIncludingDeleted(UUID nodeId, UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Posting p where p.nodeId = ?1 and p.id = ?2 and p.deletedAt is null")
    Optional<Posting> findByNodeIdAndIdForUpdate(UUID nodeId, UUID id);

    @Query("select p from Posting p where p.nodeId = ?1 and p.id in (?2) and p.deletedAt is null")
    List<Posting> findByNodeIdAndIds(UUID nodeId, Collection<UUID> ids);

    // Fetch the eager current revision separately so its bodies are not repeated for every collection row.
    @Query("""
        select p
        from Posting p
        left join fetch p.reactionTotals
        left join fetch p.sources
        left join fetch p.ownerAvatarMediaFile
        left join fetch p.blockedInstants
        where p.nodeId = ?1 and p.id = ?2 and p.deletedAt is null
        """)
    Optional<Posting> findFullByNodeIdAndId(UUID nodeId, UUID id);

    @Query("""
        select distinct p
        from Posting p
        left join fetch p.currentRevision
        left join fetch p.reactionTotals
        left join fetch p.sources s
        left join fetch s.remoteAvatarMediaFile
        left join fetch p.ownerAvatarMediaFile
        left join fetch p.receiverAvatarMediaFile
        left join fetch p.parentMediaEntry me
        left join fetch me.currentRevision
        left join fetch me.ownerAvatarMediaFile
        left join fetch me.receiverAvatarMediaFile
        left join fetch p.parentRemoteMedia
        left join fetch p.blockedInstants
        where p.nodeId = ?1 and p.id in ?2 and p.deletedAt is null
        """)
    List<Posting> findFullByNodeIdAndIds(UUID nodeId, Collection<UUID> ids);

    @Query("select p from Posting p join fetch p.currentRevision cr where p.nodeId = ?1 and p.deletedAt is not null")
    List<Posting> findDeleted(UUID nodeId, Pageable pageable);

    @Query("""
        select p
        from Posting p
        join fetch p.currentRevision cr
        join fetch p.reactionTotals
        where p.nodeId = ?1 and p.id = ?2 and p.deletedAt is not null
        """)
    Optional<Posting> findDeletedById(UUID nodeId, UUID id);

    @Query("""
        select p
        from Posting p
        join fetch p.currentRevision cr
        left join fetch cr.attachments cra
        left join fetch cra.mediaFileOwner mfo
        left join fetch mfo.mediaFile mf
        left join fetch mf.previews
        left join fetch cra.remoteMediaFile
        join fetch p.reactionTotals
        where p.nodeId = ?1 and p.id = ?2 and p.deletedAt is not null
        """)
    Optional<Posting> findDeletedWithAttachmentsById(UUID nodeId, UUID id);

    @Query("""
        delete from Posting p
        where p.deadline < ?1 and p.id in (
            select expired.id from Posting expired
            where expired.deadline < ?1
            order by expired.deadline, expired.id
            limit ?2
        )
        """)
    @Modifying
    int deleteExpired(Timestamp deadlineBefore, int limit);

    @Query("select p from Posting p where p.nodeId = ?1 and p.receiverName = ?2 and p.receiverEntryId = ?3")
    Optional<Posting> findByReceiverId(UUID nodeId, String receiverName, String receiverEntryId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Posting p where p.nodeId = ?1 and p.receiverName = ?2 and p.receiverEntryId = ?3")
    Optional<Posting> findByReceiverIdForUpdate(UUID nodeId, String receiverName, String receiverEntryId);

    @Query("""
        select mfo
        from Posting p
        left join p.currentRevision cr
        left join cr.attachments cra
        left join cra.mediaFileOwner mfo
        left join fetch mfo.mediaFile
        where p.nodeId = ?1 and p.id = ?2 and p.deletedAt is null and cra.remoteMediaFile.nodeName = ?3
            and cra.remoteMediaFile.mediaId = ?4
        """)
    Optional<MediaFileOwner> findAttachedMediaByRemoteId(
        UUID nodeId, UUID id, String mediaNodeName, String mediaId
    );

    @Query("""
        select distinct p
        from Posting p
        left join p.stories s
        where p.nodeId = ?1 and p.ownerName = ?2 and p.deletedAt is null and s.feedName = ?3
        """)
    List<Posting> findByOwnerNameAndFeed(UUID nodeId, String ownerName, String feedName);

    @Query("""
        select count(*)
        from Posting p
        left join p.stories s
        where p.nodeId = ?1 and p.ownerName = ?2 and p.deletedAt is null and s.feedName = ?3
        """)
    int countByOwnerNameAndFeed(UUID nodeId, String ownerName, String feedName);

    // FOR UPDATE conflicts with foreign-key checks that add a story or a resolved link to a posting.
    @Query(
        value = """
            select p.id
            from entries p
            where p.node_id = ?1 and p.entry_type = 0 and p.deleted_at is null and p.parent_media_entry_id is null
                and p.id >= coalesce(?2, cast('00000000-0000-0000-0000-000000000000' as uuid))
                and p.id is distinct from ?2 and not exists(select 1 from stories s where s.entry_id = p.id)
                and not exists(select 1 from linked_entries le where le.linked_entry_id = p.id)
            order by p.id
            limit ?3
            for update
            """,
        nativeQuery = true
    )
    List<UUID> findUnlinkedIdsForUpdate(UUID nodeId, UUID afterId, int limit);

    @Query("""
        select p
        from Posting p
        left join fetch p.currentRevision
        where p.nodeId = ?1 and p.id in ?2 and
        """ + CONDITION_UNLINKED)
    List<Posting> findUnlinkedWithRevision(UUID nodeId, Collection<UUID> postingIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Posting p where p.nodeId = ?1 and p.id in ?2 and " + CONDITION_UNLINKED)
    List<Posting> findUnlinked(UUID nodeId, Collection<UUID> postingIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        select p
        from Posting p
        where p.nodeId = ?1 and
        """ + CONDITION_UNLINKED + """
        and (?2 is null or p.receiverName = ?2) and (?3 is null or p.receiverEntryId = ?3) and (?4 is null or p.id = ?4)
        """)
    List<Posting> findUnlinked(UUID nodeId, String receiverName, String receiverEntryId, UUID postingId);

    @Query("""
        select p
        from Posting p
        left join fetch p.currentRevision
        where p.deletedAt is null and p.currentRevision.deadline < ?1
        """)
    List<Posting> findExpiredUnsigned(Timestamp deadline);

    @Query("""
        select p
        from Posting p
        left join fetch p.currentRevision cr
        left join fetch p.reactionTotals
        left join fetch p.sources
        left join fetch p.ownerAvatarMediaFile
        left join fetch p.blockedInstants
        where p.nodeId = ?1 and array_contains(p.externalSourceUri, ?2) and p.deletedAt is null
        """)
    List<Posting> findByExternalSourceUri(UUID nodeId, String externalSourceUri);

}

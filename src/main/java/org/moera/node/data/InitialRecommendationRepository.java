package org.moera.node.data;

import java.sql.Timestamp;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface InitialRecommendationRepository extends JpaRepository<InitialRecommendation, UUID> {

    @Query("""
        select ir from InitialRecommendation ir
        where ir.language in ?1 or (?2 = true and ir.language is null)
        order by ir.createdAt desc, ir.id desc
        """)
    List<InitialRecommendation> findAllBackwards(Collection<String> languages, boolean includeUnknown);

    @Query("select ir from InitialRecommendation ir where ir.nodeName = ?1 and ir.postingId = ?2")
    Optional<InitialRecommendation> findByNodeNameAndPostingId(String nodeName, String postingId);

    @Query("""
        select distinct ir.language from InitialRecommendation ir
        where ir.language is not null and ir.createdAt > ?1
        """)
    Set<String> findFreshLanguages(Timestamp since);

    @Query("""
        select ir.language from InitialRecommendation ir
        where ir.language is not null
        group by ir.language having count(ir) >= ?1
        """)
    Set<String> findFullLanguages(int limit);

    @Query("""
        delete from InitialRecommendation ir where ir.id in (
            select r.id from InitialRecommendation r
            where r.language is not distinct from ?1
            order by r.createdAt desc, r.id desc offset ?2
        )
        """)
    @Modifying
    void deleteExcess(String language, int limit);

}

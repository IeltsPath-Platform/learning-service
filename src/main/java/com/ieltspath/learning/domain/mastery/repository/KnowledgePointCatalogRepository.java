package com.ieltspath.learning.domain.mastery.repository;

import com.ieltspath.learning.domain.mastery.vo.KnowledgePointCatalogEntry;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** The catalog of knowledge points shared by all learners, refreshed from Content. */
public interface KnowledgePointCatalogRepository {
    void upsert(List<KnowledgePointCatalogEntry> entries);

    /** Every point last seen in Content, with the skill and course band it carried then. */
    List<KnowledgePointCatalogEntry> findAll();

    /** The catalog rows of the given points; a point that is not in the catalog has no row. One query, whatever the size. */
    List<KnowledgePointCatalogEntry> findByIds(Collection<UUID> knowledgePointIds);
}

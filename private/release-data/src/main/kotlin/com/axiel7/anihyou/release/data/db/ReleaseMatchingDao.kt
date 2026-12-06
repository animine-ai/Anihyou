package com.axiel7.anihyou.release.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** One row of the management list, whatever storage generation it comes from. */
data class ManagedMappingRow(
    val kind: String,
    val sourceId: String,
    val extensionId: String,
    val publisherId: String,
    val providerId: String,
    val entryKey: String,
    val subjectKey: String,
    val seriesKey: String,
    val subjectType: String,
    val navigationSeason: Int?,
    val filmNumber: Int?,
    val externalId: String,
    val mappingSource: String?,
    val revisionKey: String,
    val labelTitle: String?,
    val sortTitle: String,
    val aliases: String,
)

/** Identity and revision of one accepted entry; what a confirmed bulk scope freezes. */
data class MappingRefRow(
    val kind: String, val sourceId: String, val extensionId: String, val publisherId: String,
    val providerId: String, val entryKey: String, val revisionKey: String,
)

data class SourceFacetRow(
    val sourceId: String, val extensionId: String, val publisherId: String, val providerId: String, val total: Int,
)

/** Persistent matching management: source titles, source-bound bindings, the writer fence and action tokens. */
/** One bound season of one series slug, see [ReleaseMatchingDao.boundNavigationSeasons]. */
data class BoundNavigationSeason(val siteSlug: String, val navigationSeason: Int)

@Dao
interface ReleaseMatchingDao {
    /**
     * The navigation seasons release sources of [providerId] bound, per series slug. A calendar row names the series and
     * its source season, never the season of the episode page; a binding of that very season says which page it is.
     */
    @Query("SELECT DISTINCT siteSlug, navigationSeason FROM v3_source_mapping WHERE providerId=:providerId " +
        "AND subjectType='SEASON' AND externalProvider='anilist' AND mappingStatus='ACTIVE' AND staleAt IS NULL " +
        "AND validatedAt IS NOT NULL AND navigationSeason IS NOT NULL")
    suspend fun boundNavigationSeasons(providerId: String): List<BoundNavigationSeason>

    // --- source series labels ---------------------------------------------------------------------------------
    @Query("SELECT * FROM v3_source_series_label WHERE sourceId=:sourceId AND extensionId=:extensionId " +
        "AND publisherId=:publisherId AND providerId=:providerId AND providerSeriesKey=:seriesKey")
    suspend fun label(sourceId: String, extensionId: String, publisherId: String, providerId: String,
                      seriesKey: String): SourceSeriesLabelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLabel(row: SourceSeriesLabelEntity)

    /** The series that carry this folded title, at most two: one is a match, two are ambiguous. */
    @Query("SELECT * FROM v3_source_series_label WHERE sourceId=:sourceId AND extensionId=:extensionId " +
        "AND publisherId=:publisherId AND providerId=:providerId AND titleNormalized=:normalized LIMIT 2")
    suspend fun labelsByTitle(sourceId: String, extensionId: String, publisherId: String, providerId: String,
                              normalized: String): List<SourceSeriesLabelEntity>

    /**
     * The series whose title begins with this folded title, or that this folded title begins with, on a whole word. A
     * list of the source gives a short name ("Re:Zero") where the series page has the long one. Folded titles hold only
     * letters, digits and single spaces, so no LIKE wildcard can occur in them.
     */
    @Query("SELECT * FROM v3_source_series_label WHERE sourceId=:sourceId AND extensionId=:extensionId " +
        "AND publisherId=:publisherId AND providerId=:providerId AND titleNormalized != '' AND " +
        "(titleNormalized LIKE :normalized || ' %' OR :normalized LIKE titleNormalized || ' %') LIMIT 40")
    suspend fun labelsSharingTitleStart(sourceId: String, extensionId: String, publisherId: String, providerId: String,
                                        normalized: String): List<SourceSeriesLabelEntity>

    @Query("SELECT * FROM v3_source_series_label WHERE sourceId=:sourceId AND extensionId=:extensionId " +
        "AND publisherId=:publisherId AND providerId=:providerId ORDER BY titleNormalized, providerSeriesKey " +
        "LIMIT :limit OFFSET :offset")
    suspend fun labelsOf(sourceId: String, extensionId: String, publisherId: String, providerId: String,
                         limit: Int, offset: Int): List<SourceSeriesLabelEntity>

    /** Local AniList metadata that is already cached for these media ids; nothing is fetched. */
    @Query("SELECT * FROM identity_candidate WHERE mediaId IN (:mediaIds) ORDER BY fetchedAt DESC")
    suspend fun cachedCandidates(mediaIds: List<Int>): List<IdentityCandidateEntity>

    // --- source-bound mappings --------------------------------------------------------------------------------
    @Query("SELECT * FROM v3_source_mapping WHERE sourceId=:sourceId AND extensionId=:extensionId " +
        "AND publisherId=:publisherId AND providerId=:providerId AND mappingSubjectKey=:subjectKey " +
        "AND externalProvider=:externalProvider")
    suspend fun sourceMapping(sourceId: String, extensionId: String, publisherId: String, providerId: String,
                              subjectKey: String, externalProvider: String): SourceMappingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSourceMapping(row: SourceMappingEntity)

    @Query("DELETE FROM v3_source_mapping WHERE sourceId=:sourceId AND extensionId=:extensionId " +
        "AND publisherId=:publisherId AND providerId=:providerId AND mappingSubjectKey=:subjectKey " +
        "AND externalProvider=:externalProvider")
    suspend fun deleteSourceMapping(sourceId: String, extensionId: String, publisherId: String, providerId: String,
                                    subjectKey: String, externalProvider: String): Int

    @Query("SELECT COUNT(*) || ':' || COALESCE(MAX(updatedAt), '') FROM v3_source_mapping")
    fun observeSourceMappingTrigger(): Flow<String>

    @Query("SELECT COUNT(*) || ':' || COALESCE(MAX(lastSeenAt), '') FROM v3_source_series_label")
    fun observeLabelTrigger(): Flow<String>

    /**
     * The AniList bindings that are in force for one exact source: its own accepted rows, plus the old
     * provider-wide rows of unknown origin for subjects the source has neither bound nor reset itself.
     */
    @Query("""
        SELECT mappingSubjectKey, seriesStableKey, siteSlug, subjectType, navigationSeason, filmNumber, externalProvider,
               externalId, mappingSource, mappingStatus, confidence, createdAt, validatedAt, staleAt, provenance, parserVersion
        FROM v3_source_mapping
        WHERE sourceId=:sourceId AND extensionId=:extensionId AND publisherId=:publisherId AND providerId=:providerId
          AND externalProvider='anilist' AND mappingStatus='ACTIVE' AND staleAt IS NULL AND validatedAt IS NOT NULL
          AND externalId IS NOT NULL AND confidence IN ('EXACT', 'HIGH')
        UNION ALL
        SELECT e.mappingSubjectKey, e.seriesStableKey, e.siteSlug, e.subjectType, e.navigationSeason, e.filmNumber,
               e.externalProvider, e.externalId, e.mappingSource, e.mappingStatus, e.confidence, e.createdAt, e.validatedAt,
               e.staleAt, e.provenance, e.parserVersion
        FROM v3_external_mapping e
        WHERE e.externalProvider='anilist' AND e.mappingStatus='ACTIVE' AND e.staleAt IS NULL AND e.validatedAt IS NOT NULL
          AND e.externalId IS NOT NULL AND e.confidence IN ('EXACT', 'HIGH')
          AND NOT EXISTS (SELECT 1 FROM v3_source_mapping s WHERE s.sourceId=:sourceId AND s.extensionId=:extensionId
              AND s.publisherId=:publisherId AND s.providerId=:providerId AND s.mappingSubjectKey=e.mappingSubjectKey
              AND s.externalProvider=e.externalProvider)
          AND NOT EXISTS (SELECT 1 FROM v3_mapping_fence f WHERE f.entryKind='V3S'
              AND f.entryKey = :sourceKey || '|' || e.mappingSubjectKey || '|' || e.externalProvider)
        ORDER BY seriesStableKey, mappingSubjectKey
    """)
    fun observeEffectiveAniListMappings(sourceId: String, extensionId: String, publisherId: String, providerId: String,
                                        sourceKey: String): Flow<List<ExternalMappingEntity>>

    /**
     * The bindings the release data (calendar, Behind, details) uses: only what this source bound itself. The older
     * provider-wide rows come from the MALSync lane and stay reserved for opening the streaming page; they said "season 1"
     * for a series whose later seasons the calendar names, and they know nothing of the calendar entries.
     */
    @Query("""
        SELECT mappingSubjectKey, seriesStableKey, siteSlug, subjectType, navigationSeason, filmNumber, externalProvider,
               externalId, mappingSource, mappingStatus, confidence, createdAt, validatedAt, staleAt, provenance, parserVersion
        FROM v3_source_mapping
        WHERE sourceId=:sourceId AND extensionId=:extensionId AND publisherId=:publisherId AND providerId=:providerId
          AND externalProvider='anilist' AND mappingStatus='ACTIVE' AND staleAt IS NULL AND validatedAt IS NOT NULL
          AND externalId IS NOT NULL AND confidence IN ('EXACT', 'HIGH')
        ORDER BY seriesStableKey, mappingSubjectKey
    """)
    fun observeSourceBoundAniListMappings(sourceId: String, extensionId: String, publisherId: String,
                                          providerId: String): Flow<List<ExternalMappingEntity>>

    @Query("SELECT COUNT(*) FROM v3_source_mapping WHERE sourceId=:sourceId AND extensionId=:extensionId " +
        "AND publisherId=:publisherId AND providerId=:providerId AND externalProvider='anilist' AND externalId=:mediaId " +
        "AND mappingStatus='ACTIVE' AND staleAt IS NULL")
    suspend fun sourceBoundCount(sourceId: String, extensionId: String, publisherId: String, providerId: String,
                                 mediaId: String): Int

    /** Automatic bindings of an earlier matcher version; they are decided again. Manual ones are never touched. */
    @Query("DELETE FROM v3_source_mapping WHERE sourceId=:sourceId AND extensionId=:extensionId " +
        "AND publisherId=:publisherId AND providerId=:providerId AND mappingSource='PERSISTED' " +
        "AND provenance LIKE 'targeted:%' AND provenance NOT LIKE '%:' || :version")
    suspend fun deleteAutoMappingsOtherThan(sourceId: String, extensionId: String, publisherId: String,
                                            providerId: String, version: String): Int

    /** The same view for the navigation overview of one media id. */
    @Query("""
        SELECT mappingSubjectKey, seriesStableKey, siteSlug, subjectType, navigationSeason, filmNumber, externalProvider,
               externalId, mappingSource, mappingStatus, confidence, createdAt, validatedAt, staleAt, provenance, parserVersion
        FROM v3_source_mapping
        WHERE sourceId=:sourceId AND extensionId=:extensionId AND publisherId=:publisherId AND providerId=:providerId
          AND externalProvider='anilist' AND mappingStatus='ACTIVE' AND confidence IN ('EXACT', 'HIGH') AND externalId=:mediaId
          AND subjectType='SEASON' AND validatedAt IS NOT NULL AND staleAt IS NULL
        UNION ALL
        SELECT e.mappingSubjectKey, e.seriesStableKey, e.siteSlug, e.subjectType, e.navigationSeason, e.filmNumber,
               e.externalProvider, e.externalId, e.mappingSource, e.mappingStatus, e.confidence, e.createdAt, e.validatedAt,
               e.staleAt, e.provenance, e.parserVersion
        FROM v3_external_mapping e
        WHERE e.externalProvider='anilist' AND e.mappingStatus='ACTIVE' AND e.confidence='EXACT' AND e.externalId=:mediaId
          AND e.subjectType='SEASON' AND e.validatedAt IS NOT NULL AND e.staleAt IS NULL
          AND NOT EXISTS (SELECT 1 FROM v3_source_mapping s WHERE s.sourceId=:sourceId AND s.extensionId=:extensionId
              AND s.publisherId=:publisherId AND s.providerId=:providerId AND s.mappingSubjectKey=e.mappingSubjectKey
              AND s.externalProvider=e.externalProvider)
          AND NOT EXISTS (SELECT 1 FROM v3_mapping_fence f WHERE f.entryKind='V3S'
              AND f.entryKey = :sourceKey || '|' || e.mappingSubjectKey || '|' || e.externalProvider)
        LIMIT 2
    """)
    suspend fun effectiveOverviewMappings(sourceId: String, extensionId: String, publisherId: String, providerId: String,
                                          sourceKey: String, mediaId: String): List<ExternalMappingEntity>

    // --- the management list ----------------------------------------------------------------------------------
    @Query("""
        WITH RECURSIVE search_words(word, rest) AS (
            SELECT '', :text || ' '
            UNION ALL
            SELECT substr(rest, 1, instr(rest, ' ') - 1), substr(rest, instr(rest, ' ') + 1)
            FROM search_words WHERE rest != ''
        )
        SELECT * FROM (
            SELECT 'V3S' AS kind, m.sourceId AS sourceId, m.extensionId AS extensionId, m.publisherId AS publisherId,
                   m.providerId AS providerId, m.mappingSubjectKey || '|' || m.externalProvider AS entryKey,
                   m.mappingSubjectKey AS subjectKey, m.siteSlug AS seriesKey, m.subjectType AS subjectType,
                   m.navigationSeason AS navigationSeason, m.filmNumber AS filmNumber, m.externalId AS externalId,
                   m.mappingSource AS mappingSource, CAST(m.revision AS TEXT) AS revisionKey, l.title AS labelTitle,
                   COALESCE(l.titleNormalized, replace(lower(m.siteSlug), '-', ' ')) AS sortTitle,
                   COALESCE(l.aliasesPayload, '') AS aliases
            FROM v3_source_mapping m
            LEFT JOIN v3_source_series_label l ON l.sourceId=m.sourceId AND l.extensionId=m.extensionId
                AND l.publisherId=m.publisherId AND l.providerId=m.providerId AND l.providerSeriesKey=m.siteSlug
            WHERE m.externalProvider='anilist' AND m.mappingStatus IN ('ACTIVE', 'STALE') AND m.externalId IS NOT NULL
              AND m.confidence IN ('EXACT', 'HIGH')
              AND (:filterSource = 0 OR (m.sourceId=:sourceId AND m.extensionId=:extensionId
                   AND m.publisherId=:publisherId AND m.providerId=:providerId))
            UNION ALL
            SELECT 'V3L', '', '', '', '', e.mappingSubjectKey || '|' || e.externalProvider, e.mappingSubjectKey, e.siteSlug,
                   e.subjectType, e.navigationSeason, e.filmNumber, e.externalId, e.mappingSource,
                   COALESCE(e.validatedAt, '') || '|' || e.externalId || '|' || e.mappingSource || '|' || e.confidence || '|' || e.createdAt,
                   NULL, replace(lower(e.siteSlug), '-', ' '), ''
            FROM v3_external_mapping e
            WHERE :filterSource = 0 AND e.externalProvider='anilist' AND e.mappingStatus IN ('ACTIVE', 'STALE') AND e.externalId IS NOT NULL
              AND e.confidence IN ('EXACT', 'HIGH')
            UNION ALL
            SELECT 'R2', '', '', '', '', r.streamKey, r.streamKey, r.streamKey, 'R2', NULL, NULL, CAST(r.mediaId AS TEXT),
                   r.origin, COALESCE(r.updatedAt, '') || '|' || r.mediaId || '|' || COALESCE(r.origin, '') || '|' || COALESCE(r.confidence, ''),
                   NULL, replace(replace(lower(r.streamKey), '-', ' '), '/', ' '), ''
            FROM release_mapping r
            WHERE :filterSource = 0 AND r.mediaId IS NOT NULL AND r.confidence IN ('EXACT', 'HIGH')
        )
        WHERE (externalId = :rawText OR NOT EXISTS (
            SELECT 1 FROM search_words WHERE word != ''
              AND instr(sortTitle || ' ' || aliases || ' ' || replace(lower(seriesKey), '-', ' '), word) = 0
        ))
        ORDER BY sortTitle, sourceId, extensionId, publisherId, providerId, kind, entryKey
        LIMIT :limit OFFSET :offset
    """)
    suspend fun managedPage(text: String, rawText: String, filterSource: Int, sourceId: String, extensionId: String,
                            publisherId: String, providerId: String, limit: Int, offset: Int): List<ManagedMappingRow>

    @Query("""
        WITH RECURSIVE search_words(word, rest) AS (
            SELECT '', :text || ' '
            UNION ALL
            SELECT substr(rest, 1, instr(rest, ' ') - 1), substr(rest, instr(rest, ' ') + 1)
            FROM search_words WHERE rest != ''
        )
        SELECT COUNT(*) FROM (
            SELECT m.siteSlug AS seriesKey, COALESCE(l.titleNormalized, replace(lower(m.siteSlug), '-', ' ')) AS sortTitle,
                   COALESCE(l.aliasesPayload, '') AS aliases, m.externalId AS externalId
            FROM v3_source_mapping m
            LEFT JOIN v3_source_series_label l ON l.sourceId=m.sourceId AND l.extensionId=m.extensionId
                AND l.publisherId=m.publisherId AND l.providerId=m.providerId AND l.providerSeriesKey=m.siteSlug
            WHERE m.externalProvider='anilist' AND m.mappingStatus IN ('ACTIVE', 'STALE') AND m.externalId IS NOT NULL
              AND m.confidence IN ('EXACT', 'HIGH')
              AND (:filterSource = 0 OR (m.sourceId=:sourceId AND m.extensionId=:extensionId
                   AND m.publisherId=:publisherId AND m.providerId=:providerId))
            UNION ALL
            SELECT e.siteSlug, replace(lower(e.siteSlug), '-', ' '), '', e.externalId
            FROM v3_external_mapping e
            WHERE :filterSource = 0 AND e.externalProvider='anilist' AND e.mappingStatus IN ('ACTIVE', 'STALE') AND e.externalId IS NOT NULL
              AND e.confidence IN ('EXACT', 'HIGH')
            UNION ALL
            SELECT r.streamKey, replace(replace(lower(r.streamKey), '-', ' '), '/', ' '), '', CAST(r.mediaId AS TEXT)
            FROM release_mapping r
            WHERE :filterSource = 0 AND r.mediaId IS NOT NULL AND r.confidence IN ('EXACT', 'HIGH')
        )
        WHERE (externalId = :rawText OR NOT EXISTS (
            SELECT 1 FROM search_words WHERE word != ''
              AND instr(sortTitle || ' ' || aliases || ' ' || replace(lower(seriesKey), '-', ' '), word) = 0
        ))
    """)
    suspend fun managedCount(text: String, rawText: String, filterSource: Int, sourceId: String, extensionId: String,
                             publisherId: String, providerId: String): Int

    /** Per exact source, regardless of any search text. */
    @Query("SELECT sourceId, extensionId, publisherId, providerId, COUNT(*) AS total FROM v3_source_mapping " +
        "WHERE externalProvider='anilist' AND mappingStatus IN ('ACTIVE', 'STALE') AND externalId IS NOT NULL " +
        "AND confidence IN ('EXACT', 'HIGH') GROUP BY sourceId, extensionId, publisherId, providerId " +
        "ORDER BY sourceId, extensionId, publisherId, providerId")
    suspend fun sourceFacets(): List<SourceFacetRow>

    @Query("SELECT COUNT(*) FROM v3_external_mapping WHERE externalProvider='anilist' AND mappingStatus IN ('ACTIVE', 'STALE') " +
        "AND externalId IS NOT NULL AND confidence IN ('EXACT', 'HIGH')")
    suspend fun legacyV3Count(): Int

    @Query("SELECT COUNT(*) FROM release_mapping WHERE mediaId IS NOT NULL AND confidence IN ('EXACT', 'HIGH')")
    suspend fun r2Count(): Int

    // --- the whole accepted set of one scope, ids and revisions only ---------------------------------------------
    @Query("SELECT CAST(revision AS TEXT) FROM v3_source_mapping WHERE sourceId=:sourceId AND extensionId=:extensionId " +
        "AND publisherId=:publisherId AND providerId=:providerId AND mappingSubjectKey=:subjectKey " +
        "AND externalProvider=:externalProvider AND mappingStatus IN ('ACTIVE', 'STALE')")
    suspend fun sourceMappingRevision(sourceId: String, extensionId: String, publisherId: String, providerId: String,
                                      subjectKey: String, externalProvider: String): String?

    @Query("SELECT mappingSubjectKey || '|' || externalProvider AS entryKey FROM v3_source_mapping " +
        "WHERE sourceId=:sourceId AND extensionId=:extensionId AND publisherId=:publisherId AND providerId=:providerId " +
        "AND externalProvider='anilist' AND mappingStatus IN ('ACTIVE', 'STALE') AND externalId IS NOT NULL ORDER BY entryKey")
    suspend fun sourceMappingKeys(sourceId: String, extensionId: String, publisherId: String, providerId: String): List<String>

    @Query("SELECT mappingSubjectKey || '|' || externalProvider AS entryKey FROM v3_external_mapping " +
        "WHERE externalProvider='anilist' AND mappingStatus IN ('ACTIVE', 'STALE') AND externalId IS NOT NULL ORDER BY entryKey")
    suspend fun legacyV3Keys(): List<String>

    @Query("SELECT streamKey FROM release_mapping WHERE mediaId IS NOT NULL ORDER BY streamKey")
    suspend fun r2Keys(): List<String>

    @Query("""
        SELECT * FROM (
            SELECT 'V3S' AS kind, m.sourceId AS sourceId, m.extensionId AS extensionId, m.publisherId AS publisherId,
                   m.providerId AS providerId, m.mappingSubjectKey || '|' || m.externalProvider AS entryKey,
                   CAST(m.revision AS TEXT) AS revisionKey
            FROM v3_source_mapping m
            WHERE m.externalProvider='anilist' AND m.mappingStatus IN ('ACTIVE', 'STALE') AND m.externalId IS NOT NULL
              AND m.confidence IN ('EXACT', 'HIGH')
              AND (:filterSource = 0 OR (m.sourceId=:sourceId AND m.extensionId=:extensionId
                   AND m.publisherId=:publisherId AND m.providerId=:providerId))
            UNION ALL
            SELECT 'V3L', '', '', '', '', e.mappingSubjectKey || '|' || e.externalProvider,
                   COALESCE(e.validatedAt, '') || '|' || e.externalId || '|' || e.mappingSource || '|' || e.confidence || '|' || e.createdAt
            FROM v3_external_mapping e
            WHERE :filterSource = 0 AND e.externalProvider='anilist' AND e.mappingStatus IN ('ACTIVE', 'STALE') AND e.externalId IS NOT NULL
              AND e.confidence IN ('EXACT', 'HIGH')
            UNION ALL
            SELECT 'R2', '', '', '', '', r.streamKey,
                   COALESCE(r.updatedAt, '') || '|' || r.mediaId || '|' || COALESCE(r.origin, '') || '|' || COALESCE(r.confidence, '')
            FROM release_mapping r
            WHERE :filterSource = 0 AND r.mediaId IS NOT NULL AND r.confidence IN ('EXACT', 'HIGH')
        )
        ORDER BY kind, sourceId, extensionId, publisherId, providerId, entryKey
    """)
    suspend fun managedRefs(filterSource: Int, sourceId: String, extensionId: String, publisherId: String,
                            providerId: String): List<MappingRefRow>

    @Query("SELECT COUNT(*) || ':' || COALESCE(MAX(validatedAt), '') || ':' || COALESCE(MAX(createdAt), '') FROM v3_external_mapping")
    fun observeLegacyV3Trigger(): Flow<String>

    @Query("SELECT COUNT(*) || ':' || COALESCE(MAX(updatedAt), '') FROM release_mapping")
    fun observeR2Trigger(): Flow<String>

    // --- the writer fence -----------------------------------------------------------------------------------
    @Query("SELECT * FROM v3_mapping_fence WHERE entryKind=:kind AND entryKey=:key")
    suspend fun fence(kind: String, key: String): MappingFenceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFence(row: MappingFenceEntity)

    // --- action tokens --------------------------------------------------------------------------------------
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAction(row: MappingActionEntity)

    @Query("SELECT * FROM v3_mapping_action WHERE token=:token")
    suspend fun action(token: String): MappingActionEntity?

    @Query("UPDATE v3_mapping_action SET consumedAt=:at WHERE token=:token AND consumedAt IS NULL")
    suspend fun consumeAction(token: String, at: String): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertActionEntries(rows: List<MappingActionEntryEntity>)

    @Query("SELECT * FROM v3_mapping_action_entry WHERE token=:token AND ordinal >= :from ORDER BY ordinal LIMIT :limit")
    suspend fun actionEntries(token: String, from: Int, limit: Int): List<MappingActionEntryEntity>

    @Query("DELETE FROM v3_mapping_action_entry WHERE token IN (SELECT token FROM v3_mapping_action WHERE createdAt < :before)")
    suspend fun pruneActionEntries(before: String): Int

    @Query("DELETE FROM v3_mapping_action WHERE createdAt < :before")
    suspend fun pruneActions(before: String): Int
}

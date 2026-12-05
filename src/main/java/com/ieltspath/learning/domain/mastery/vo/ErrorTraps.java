package com.ieltspath.learning.domain.mastery.vo;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The local mapping from error codes to the trap knowledge points that sit under a parent knowledge point:
 * {@code trapKpByCode} (error code to trap point), {@code parentByTrapKp} and {@code trapKpsByParent}.
 */
public record ErrorTraps(Map<String, UUID> trapKpByCode, Map<UUID, UUID> parentByTrapKp,
                         Map<UUID, List<UUID>> trapKpsByParent) {}

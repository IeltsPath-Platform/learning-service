package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.application.staff.port.WorkItemSearch;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkItem;
import com.ieltspath.search.*;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
public class JdbcWorkItemSearch implements WorkItemSearch {
    private final NamedParameterJdbcTemplate jdbc;
    private final CursorCodec cursors;
    public JdbcWorkItemSearch(NamedParameterJdbcTemplate jdbc, CursorCodec cursors) { this.jdbc = jdbc; this.cursors = cursors; }

    @Override public CursorPage<WorkItem> search(UUID examiner, SearchRequest request, String status, String kind) {
        String scope = SearchScope.of("work-items", examiner.toString(), request,
                Map.of("permission", "EXAMINER", "queue", "EXAMINER", "status", status, "kind", kind));
        var keys = cursors.decode(request.cursor(), scope);
        var args = new MapSqlParameterSource("q", SearchText.fold(request.q())).addValue("limit", request.size() + 1);
        String where = " FROM work_items WHERE queue='EXAMINER' AND strpos(lower(concat_ws(' ',id::text,subject_ref::text)),:q)>0";
        if (status.equals("ACTIVE")) where += " AND status<>'DONE'";
        else if (!status.isEmpty()) { where += " AND status=:status"; args.addValue("status", status); }
        if (!kind.isEmpty()) { where += " AND kind=:kind"; args.addValue("kind", kind); }
        Long total = request.includeTotal() ? jdbc.queryForObject("SELECT count(*)" + where, args, Long.class) : null;
        boolean descending = request.sort().equals("CREATED_DESC");
        if (!keys.isEmpty()) {
            if (keys.size() != 2) throw new InvalidSearchException("INVALID_CURSOR", "Mốc tải thêm không hợp lệ.");
            args.addValue("lastAt", Timestamp.from(Instant.parse(keys.get(0)))).addValue("lastId", UUID.fromString(keys.get(1)));
            where += " AND (created_at,id) " + (descending ? "<" : ">") + " (:lastAt,:lastId)";
        }
        var rows = jdbc.query("SELECT " + JdbcStaffInsightRepository.ITEM_COLUMNS + where
                + " ORDER BY created_at " + (descending ? "DESC" : "ASC") + ",id " + (descending ? "DESC" : "ASC") + " LIMIT :limit",
                args, JdbcStaffInsightRepository.ITEM);
        return CursorPage.from(rows, request.size(), total, row -> cursors.encode(scope, List.of(row.createdAt().toString(), row.id().toString())));
    }
}

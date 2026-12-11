package com.ieltspath.learning.infrastructure.persistence;
import com.ieltspath.search.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
@Testcontainers(disabledWithoutDocker=true)
class WorkItemCursorSearchIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:15-alpine");
    static JdbcTemplate jdbc;static JdbcWorkItemSearch search;
    @BeforeAll static void setup() {
        var ds=new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
        Flyway.configure().dataSource(ds).load().migrate();jdbc=new JdbcTemplate(ds);
        search=new JdbcWorkItemSearch(new NamedParameterJdbcTemplate(ds),CursorCodec.fromSecret(UUID.randomUUID().toString(),"learning"));
    }
    @BeforeEach void clearWorkItems() { jdbc.update("DELETE FROM work_items"); }

    @Test void bothTimeOrdersTraverseAllFilteredRowsWithDuplicateTimestamps() {
        UUID examiner = UUID.randomUUID();
        List<UUID> expected = new ArrayList<>();
        for (int i = 0; i < 87; i++) {
            UUID id = new UUID(0, i + 1);
            String status = i % 3 == 0 ? "DONE" : i % 3 == 1 ? "OPEN" : "IN_PROGRESS";
            jdbc.update("INSERT INTO work_items(id,queue,kind,subject_ref,status,created_at) VALUES (?,'EXAMINER','LEARNER_FLAG',?,?,?)",
                    id, new UUID(0, 5000 + i), status,
                    Timestamp.from(Instant.parse("2026-01-01T00:00:00Z").plusSeconds(i / 29)));
            if (!status.equals("DONE")) expected.add(id);
        }
        for (String sort : List.of("CREATED_ASC", "CREATED_DESC")) {
            List<UUID> ordered = new ArrayList<>(expected);
            if (sort.equals("CREATED_DESC")) Collections.reverse(ordered);
            List<UUID> actual = new ArrayList<>();
            String cursor = null;
            int batches = 0;
            do {
                var page = search.search(examiner, new SearchRequest("", 7, cursor, cursor == null, sort), "ACTIVE", "LEARNER_FLAG");
                if (cursor == null) assertEquals(58L, page.totalElements());
                else assertNull(page.totalElements());
                assertTrue(page.content().size() <= 7);
                assertEquals(page.hasMore(), page.nextCursor() != null);
                actual.addAll(page.content().stream().map(row -> row.id()).toList());
                cursor = page.nextCursor();
                assertTrue(++batches <= 9, "Continuation must finish within the expected number of batches");
            } while (cursor != null);
            assertEquals(ordered, actual);
        }
        UUID lastReference = new UUID(0, 5086);
        var match = search.search(examiner, new SearchRequest(lastReference.toString(), 7, null, true, "CREATED_ASC"), "ACTIVE", "LEARNER_FLAG");
        assertEquals(1L, match.totalElements());
        assertEquals(new UUID(0, 87), match.content().getFirst().id());
        assertFalse(match.hasMore());
    }
    @Test void filtersAndLiteralSearchRunBeforeCountAndKeyset() {
        UUID examiner=UUID.randomUUID();UUID reference=UUID.randomUUID();
        for(String status:List.of("OPEN","IN_PROGRESS","DONE")) jdbc.update("INSERT INTO work_items(id,queue,kind,subject_ref,status) VALUES(?,'EXAMINER','LEARNER_FLAG',?,?)",UUID.randomUUID(),UUID.randomUUID(),status);
        jdbc.update("INSERT INTO work_items(id,queue,kind,subject_ref,status) VALUES(?,'EXAMINER','AI_RESULT_REPORT',?,'OPEN')",UUID.randomUUID(),reference);
        var first=search.search(examiner,new SearchRequest("",1,null,true,"CREATED_ASC"),"ACTIVE","LEARNER_FLAG");
        assertEquals(2,first.totalElements());assertTrue(first.hasMore());
        var next=search.search(examiner,new SearchRequest("",1,first.nextCursor(),false,"CREATED_ASC"),"ACTIVE","LEARNER_FLAG");
        assertFalse(next.hasMore());assertNotEquals(first.content().getFirst().id(),next.content().getFirst().id());
        var found=search.search(examiner,new SearchRequest(reference.toString(),1,null,true,"CREATED_ASC"),"ACTIVE","AI_RESULT_REPORT");
        assertEquals(1,found.totalElements());assertEquals(reference,found.content().getFirst().subjectRef());
        assertEquals(0,search.search(examiner,new SearchRequest("%_",1,null,true,"CREATED_ASC"),"","").totalElements());
        assertThrows(InvalidSearchException.class,()->search.search(UUID.randomUUID(),new SearchRequest("",1,first.nextCursor(),false,"CREATED_ASC"),"ACTIVE","LEARNER_FLAG"));
        assertThrows(InvalidSearchException.class,()->search.search(examiner,new SearchRequest("",1,first.nextCursor(),false,"CREATED_ASC"),"DONE","LEARNER_FLAG"));
    }
}

# Learning Service

Spring Boot service on port 8086, registered in Eureka as `learning-service`.
Gateway forwards `/api/learning/**` and supplies the internal JWT validated by
`common-security`. The verified JWT subject scopes all learner progress and mastery.
The module implements placement-based course recommendations, independent topic paths per course skill, course final-test
assignments and the `COURSE_GATE` result path, lessons (exercise and essay blocks, audio),
exercise submissions, Writing essay grading (Task 1 and Task 2, LLM), mastery reads,
review sets, final-test assignment and the `AssessmentCompleted.v2` consumer.

## Local runtime

Runtime configuration is in
[`learning-service.yaml`](../../infra/config-server/config-repo/learning-service.yaml).
The root Compose stack runs PostgreSQL at host port `5440`; Learning owns the separate `learning_db` database.
For container execution, run `docker compose up -d --build`. To run Learning from the host, start the dependencies with
`docker compose up -d postgres rabbitmq`, set `LEARNING_DB_URL=jdbc:postgresql://localhost:5440/learning_db`,
`LEARNING_DB_PASSWORD` to the same local value as `POSTGRES_PASSWORD`, and provide `GATEWAY_INTERNAL_JWT_SECRET` plus
RabbitMQ credentials.
Content defaults to `http://localhost:8082`; override it with `CONTENT_SERVICE_URL`.
Access (points) defaults to `http://localhost:8084`; override it with `ACCESS_SERVICE_URL`.
Practice essays and Speaking are graded by grading-service, which must run too; it has its own model and speech settings.
Set `LEARNING_GRADING_SERVICE_WRITING_ENABLED=false` and `LEARNING_GRADING_SERVICE_SPEAKING_ENABLED=false` to grade them
here instead, for example when only Learning runs.
Essay grading needs an OpenAI-compatible endpoint: `LEARNING_LLM_BASE_URL`, `LEARNING_LLM_API_KEY`
(secret, `.env` only), `LEARNING_LLM_MODEL`, optional `LEARNING_LLM_REASONING_EFFORT`. Without them essays fail
with `LLM_UNAVAILABLE` and can be sent to an examiner; everything else works. `LEARNING_WRITING_POINT_COST` (3) and
`LEARNING_WRITING_DAILY_GRADING_LIMIT` (10) tune the price and the daily limit.
When running from the host, start Config Server, Eureka, Gateway, User and Content (and Access for essays) before using
the learner APIs. The full Compose stack includes these services.

From the repository root:

```powershell
mvn -q -pl services/learning-service -am test
mvn -pl services/learning-service spring-boot:run
```

The context test uses Testcontainers PostgreSQL and is skipped when Docker is unavailable.
Tests supply their own configuration and do not import local environment files.

## Implemented learner routes

Call through Gateway with the learner bearer token. All paths below have prefix
`/api/learning`; request and response JSON use camelCase. Start with `GET /courses` to
show available bands and the optional placement recommendation, then group topics from
`GET /topics` by each topic's `course.courseId`. See the
[approved learner contract](../../docs/contracts/lesson-learning-v1.md) for payloads.

| Method | Path | Behavior |
| --- | --- | --- |
| GET | `/placement-test` | **Deprecated**, kept for clients that predate the pools (the mobile app). CUSTOMER only; a learner without a placement gets `{packageId, packageVersionId}` of an exam of the `BAND_5_9` pool, a learner with one gets `409 PLACEMENT_ALREADY_DONE`, no published exam is `404 NO_PLACEMENT_TEST`. Records no assignment. |
| GET | `/placement-test/options` | CUSTOMER only; returns available exam counts by pool, the rolling-24-hour limit and remaining assignments, latest placement status/band, and the open assignment if any. |
| POST | `/placement-test/assignments` | CUSTOMER only; `{ "pool": "BAND_0_3" | "BAND_3_5" | "BAND_5_9" }` returns a pool-matched assignment. Reuses a recent open assignment for 15 minutes; the Learning assignment quota is three per rolling 24 hours. |
| POST | `/placement-test/assignments/{id}/release` | CUSTOMER only; releases an owned incomplete assignment when it cannot be used (`204`). Released assignments do not count toward the Learning quota. |
| GET | `/mock-exams` | CUSTOMER only; the published mock exams with `premium`, `pointCost` (`learning.mock-exam.free-point-cost`, 12 for Free, 0 for Premium) and each exam's `premiumOnly`. |
| POST | `/mock-exams/starts` | CUSTOMER only; header `Idempotency-Key`, body `{packageVersionId}`. Asks Assessment what it would refuse, takes the fee, then has Assessment open the exam; returns `{attemptId, alreadyOpen, pointsCharged}`. A start refused after the fee is refunded. When a mock result arrives as partial, the fee is refunded too (reference type `MOCK_EXAM`). Errors in `docs/contracts/mock-exam-v1.md`. |
| GET | `/courses` | CUSTOMER only; returns courses by band with placement-based `recommended`, topic counts, course-test `testStatus`, skill/combo prices, available and unlocked skills, combo payable price, and current `premium` status. Reconciles pending unlock debits first; Access outages leave pending purchases for retry and report `premium: false`. The placement test is optional. |
| POST | `/courses/{id}/unlocks` | CUSTOMER only; `{ "target": "READING" | "LISTENING" | "WRITING" | "SPEAKING" | "COMBO" }` plus UUID `Idempotency-Key` buys a skill or band combo with Points. Unlock intent is durable before debit and replayed safely after failures. |
| GET | `/topics` | One Content `topic-sequence` read refreshes the shared KP catalog and the user's topic order; returns `skill`, `course`, `hasTopicTest`, statuses and completed lesson counts. Each course skill has an independent topic sequence. |
| POST | `/courses/{id}/test-assignments` | CUSTOMER only; assigns/returns a course final-test package after every topic in that course passes. `COURSE_GATE` at 70% passes the course without blocking another course. |
| GET | `/topics/{id}/lessons` | Lists lesson progress and practice fields plus `paywall` and `freePreview`; also returns topic `skill`, `hasTopicTest`, and `testStatus`. A locked topic still lists its lessons, all `LOCKED`; opening one returns `403 TOPIC_LOCKED`. |
| GET | `/lessons/{id}` | Applies the lesson gate and returns ordered blocks; a passed exercise block includes its solutions. |
| POST | `/lessons/{id}/exercises/{blockId}/submissions` | Grades every question in the block, saves an idempotent response and completes the lesson when all exercise blocks have passed. |
| POST | `/lessons/{id}/essays/{blockId}/submissions` | `{requestId, essayText}`: grades the essay within the request (see below) and returns the band, four criteria, corrections and summary once points are charged. |
| GET | `/writing-submissions/{id}` | Owner only; the grade appears only when `GRADED` (`PAYMENT_PENDING` shows `code`, `GRADING`/`FAILED` show `failureCode`). |
| POST | `/lessons/{id}/complete` | Idempotently completes a lesson with no exercise blocks; lessons with exercises return `409 LESSON_HAS_EXERCISES`. |
| GET | `/lessons/{id}/practice-sets` | Lists lesson practice packages with access level, attempt and clearance status, and whether a package's answers were revealed. |
| POST | `/lessons/{id}/practice-attempts` | Starts or returns the open attempt for a lesson package after lesson completion. |
| GET | `/practice-attempts/{id}` | Returns an owned attempt's questions, or its saved result after submission. |
| POST | `/practice-attempts/{id}/submissions` | Grades every question once per request id, reveals solutions, and may record evidence and a practice review. |
| GET | `/reviews/{id}` | Owned review only (else 404): the theory blocks of its KP, then by `stage`: `PRACTICE` gives one open set of a package never given or revealed (with hints), preferring the teaching lesson, none left → `SKIPPED`; `THEORY` gives up to 3 quick-check questions instead. |
| GET | `/reviews` | Lists owned reviews oldest first; `status` defaults to `PENDING`, optional `skill` filters by skill (and includes legacy unassigned reviews), `limit` defaults to 20 and is capped at 100 (`400` above that). |
| POST | `/reviews/{id}/submissions` | Submits the open set once (`REVIEW_SET_CLOSED` otherwise, `THEORY_REQUIRED` at the theory stage); writes `review_set` evidence; always returns solutions and the audio transcript; 70% → `DONE`, a failure → `THEORY`, the second failed set → `SKIPPED`. |
| POST | `/reviews/{id}/theory-check` | Grades the quick check (`THEORY_NOT_REQUIRED` outside the theory stage), returns solutions, writes no evidence, and moves the review back to `PRACTICE`. |
| POST | `/topics/{id}/test-assignments` | `REVIEW_REQUIRED`, `PRACTICE_REQUIRED`, and `TEST_LOCKED` gates, then returns the open assignment or assigns an unused test code (the least recently used one when all were used); none → `409 TEST_UNAVAILABLE`. |
| GET | `/mastery` | Returns `{knowledgePointId, topicId, skill, mastery, evidenceCount}` for catalog KPs using only the current user's evidence; makes no Content request. |

Topics derive `PASSED` from `passed_at`; the first unpassed topic in each skill is `IN_PROGRESS`
and later topics of that skill are `LOCKED`. Topics without a skill share a separate order.
Course topics no longer have Premium-only gates. The first three lessons in each course skill are free; later lessons open
with an ACTIVE skill/combo unlock, grandfathered lesson progress, or active Premium. Existing lesson progress is
grandfathered by migration, while new progress is not; after Premium expires, lessons outside the free/owned/grandfathered
set lock again. A topic without a final test has
`testStatus: NONE` and passes when all published lessons are completed; requesting its
test assignment returns `409 NO_TOPIC_TEST`. Pending reviews gate only their own skill;
legacy reviews with no skill gate every skill. Removed topics lose their sequence order and leave
the topic list. Lessons become available in order after earlier lessons are completed and their Practice is passed.
Lesson GET, resources, practice-set listing, submissions and completion return `403 PAYWALL` when a lesson is not open.
The topic lesson list keeps this separate from progress `LOCKED` status. Existing access gates still apply after the paywall:
`REVIEW_REQUIRED`, `TOPIC_LOCKED`, `LESSON_LOCKED`, `PRACTICE_REQUIRED` (403, with `lessonIds`). Free practice by knowledge point follows the same lesson-position, unlock and grandfathering rules; the knowledge tree returns `locked` and disables `practiceAvailable` for gated points. Exercise blocks carry `blockKind`: essay blocks show only the prompt, task,
minimum words, pass band and images, never count toward completion and reject exercise
submissions with `409 ESSAY_BLOCK`. Media assets expose `mediaUrl`; an audio transcript
appears only once the lesson is completed.

The Writing demo data move in `V3__skill_tracks.sql` reassigns only the known W1/W2 essay submissions and KP6/KP7 reviews using their seed IDs; it is not a general-purpose migration pattern.

Question objects contain only `questionVersionId`, `sortOrder`, `stem`, `options`, `hint`.
`options: null` represents a fill answer. `answerSpec` and KP mappings are never
returned to learners; solutions and explanations appear only after a block passes.

Content V13 supplies nullable Reading hints through the internal lesson response.
Learning opens a hint only for a valid auto-gradable `FILL`, or a valid `CHOICE` with at least
three options; TFNG also works with absent/empty options. Two-choice questions and
essays receive no hint. A question that was wrong in any submission for the same
user, lesson and block keeps its hint while that block has not passed, including a
later correct answer in a failed block. New responses for a passed block have
`hint: null` for every question. Lesson GET questions and exercise POST results
always include the `hint` key, with `null` when hidden or unavailable. Review set,
quick-check and practice attempt questions carry Content hints; their results keep
`hint: null`. Final assessments do not expose hints.

## Goals, learning activity and study time

These moved from the User Service (migration V40, data copied by `scripts/copy-study-data-to-learning.sh`). Clients keep
calling the paths they always used; the Gateway rewrites them:

| Public path | Learning path |
| --- | --- |
| `/api/users/me/learning-goals[/active\|/{id}/status]` | `/api/learning/goals[...]` |
| `/api/users/me/study-sessions[/{id}/heartbeats\|/{id}/close]` | `/api/learning/study-sessions[...]` |
| `/api/learning/practice-sessions` | `/api/learning/practice-sessions` |
| `/api/users/me/statistics/study-time` | `/api/learning/statistics/study-time` |
| `/api/learning-support/activities[/{id}]` | `/api/learning/activities[...]` |

Study time:

- `POST /study-sessions`: `{clientSessionId, sourceType, sourceId, takeover?}`. UUID identifiers; source types `LESSON`,
  `PRACTICE`, `REVIEW`, `ASSESSMENT`, `WRITING`, `SPEAKING`, `VOCABULARY`. The last three require a learner-owned, matching
  practice-session id; they have no course and contribute only to the `ALL` total.
- `POST /practice-sessions`: `{requestId, kind}` where kind is `WRITING`, `SPEAKING` or `VOCABULARY`; returns `{id, kind, expiresAt}`.
  The request is idempotent per learner and request id, and the issued id is usable for six hours. These sessions are locally
  verified by Learning and are not linked to a course.
- `POST /study-sessions/{id}/heartbeats` and `/close`: `{epoch, sequence, intervals: [{startOffsetMs, endOffsetMs}]}`. At
  most 16 ordered, non-overlapping intervals per request; offsets use the server session anchor. Close includes the final
  flush.
- `GET /statistics/study-time?from=YYYY-MM-DD&to=YYYY-MM-DD&grain=DAY&courseId=UUID`: inclusive range, at most 366 days;
  grain is `DAY` (default), `WEEK` or `MONTH`; the course is optional.

Start returns `sessionId`, `epoch`, `serverStartedAt`, `serverNow`, `leaseExpiresAt`, `nextSequence`, `heartbeatSeconds=30`,
`idleSeconds=120`, `leaseSeconds=90`, `status` and `totalAcceptedMs`. Heartbeat and close return `sessionId`, `epoch`,
`sequence`, `acceptedMs`, `totalAcceptedMs`, `leaseExpiresAt` and `status`. Retry the same payload and sequence after a lost
response; a conflicting payload returns 409 `PAYLOAD_CONFLICT`. A closed or expired session is never revived: use a new
`clientSessionId`. Only one session holds a user lease; an explicit takeover closes the previous session without filling
gaps. The client excludes hidden and idle time; the server limits submitted intervals to elapsed server time and the latest
90 seconds. This measures recorded activity, not verified human attention.

Statistics return `availability`, `generatedAt`, `dataFrom`, `timezonePolicy=RECORDED_LOCAL_DATE`, `scope=ALL|courseId` and
`days`. Each bucket has `date`, `timezone`, `actualSeconds`, `plannedSeconds` and `status` (`NOT_TRACKED`, `FUTURE`,
`PARTIAL_DAY`, `COMPLETE`). Actual is null before measurement or for future dates; a measured inactive date is zero. Course
targets are null. Week and month buckets sum raw milliseconds for dates inside the requested range before converting to whole
seconds, and use the calendar bucket start date. Mixed timezone buckets say `MULTIPLE`; historical intervals keep their
recorded date and timezone. Raw data is not purged automatically.

Goal changes apply from the next local day, never overwrite a recorded day, and supersede pending future choices. The
timezone comes from the User Service (`GET /internal/users/{id}/study-timezone`); when it cannot be read, the last stored
timezone is used, then `Asia/Ho_Chi_Minh`. Starting a study session reschedules an active goal whose timezone has changed
since it was scheduled.

Before a session starts, the Learning Service checks that the source belongs to the learner. `LESSON`, `PRACTICE` and
`REVIEW` are checked in `learning_db`; `WRITING`, `SPEAKING` and `VOCABULARY` are checked against the learner-owned
`practice_sessions` record in the same service; `ASSESSMENT` through `GET /api/assessments/me/statistics/study-context` of the
Assessment Service (bearer and correlation id forwarded; 2 s connect, 3 s read). Owner failure returns 503
`SOURCE_UNAVAILABLE`. For services on the host set `USER_SERVICE_URL=http://localhost:8085` and
`ASSESSMENT_SERVICE_URL=http://localhost:8083`.

`POST /internal/learning/streaks` (not routed by the Gateway) takes `{userIds}` (at most 100) and returns
`{streaks: [{userId, currentDays}], targetBands: [{userId, targetBand}]}`: the streak of the learners who have one and
the target band of the learners who have an `ACTIVE` goal; Community uses it to show both beside profiles.

## Submission, mastery and review state

`GET /api/learning/statistics/progress` supports at most 100 started courses per learner.
Above that limit it returns HTTP 422 with `code: PROGRESS_SCOPE_TOO_LARGE`, including when
`courseId` is selected. This limit is checked before fetching Content metadata; results never use
a truncated curriculum denominator. Missing or incomplete Content metadata remains HTTP 503
`PROGRESS_UNAVAILABLE`.

Submissions require a UUID `requestId` and exactly one answer per block question.
Missing, duplicate or foreign question ids return `422 INVALID_ANSWERS`; unsupported
answer specs return `422 UNGRADABLE_EXERCISE`. A block passes at 70% correct or more.
Reuse of a request id within the same user, lesson and block returns its saved
response, including its original hints even if the block has since passed; reuse
in another scope returns `409 REQUEST_CONFLICT`. Reattempts use a new request id
and resubmit the whole block.

Only the first submission for a user and block writes `lesson_exercise` evidence,
including wrong answers. Later attempts can pass the block without adding evidence.
Hint history separately reads wrong entries from every saved `response.results`,
scoped by user and lesson and grouped by block; it needs no new Learning migration
or `hints_used` field and does not change mastery.
Progress, evidence, submission response and practice clearance are committed in one transaction,
serialized by a PostgreSQL transaction-scoped advisory lock for the user.

Mastery uses the latest five outcomes ordered by `kp_evidence.ordinal`, with recency
weights `0.5, 0.7, 0.85, 0.95, 1.0`. One and two outcomes cap mastery at `0.5` and
`0.8`; no evidence yields `0`. `evidenceCount` counts all stored outcomes for the KP.

Lesson completion no longer creates reviews. The first submission of an unrevealed
practice package writes `practice_set` evidence. A counted practice submission below
70% can create a `PRACTICE` review for KPs below 70% in that attempt, if the KP has
no pending review and an unrevealed eligible set remains. A package is revealed after
either a submitted practice attempt or a submitted review set; later practice of it
still returns solutions but writes no evidence or review. Assessment results retain
the mastery-based review rule. A pending review blocks lesson and practice access in
its skill until `DONE` or `SKIPPED`; a legacy review without a skill blocks every skill. A pending review of an
earlier lesson of the same topic also blocks the lessons after it, whatever its skill.

A pending review is at stage `PRACTICE` (one set) or `THEORY` (read the KP's TEXT
blocks, tagged in Content, then a quick check of up to 3 lesson questions). It starts
at `THEORY` when the KP scored below 40% in the practice attempt that created it or
was wrong in the first submission of the lesson's exercises; assessment reviews make
that lesson check on first open, because the event consumer does not call Content. A
failed set moves it to `THEORY`; the quick check (right or wrong, no evidence) moves it
back to `PRACTICE`. Later failed sets go straight to a new set, so a review repeats until a set is
passed and is `SKIPPED` only when no unrevealed package is left. A set never reuses a package the
learner was given in a review or submitted in practice. `maxFailedSets` is always `null`.

The final topic test needs every lesson completed and practice-cleared. Clearance is
stored on write paths and never revoked by later package publication. Reasons, in
priority order, are `FIRST_SUBMISSION`, `REVIEW_FINISHED`, `ALL_SETS_ATTEMPTED`, and
`NO_PRACTICE`. Catalog and topic reads calculate status without writing pass rows.

## Writing essays

Lessons support `TASK_1` (Academic chart description) and `TASK_2`. Task 1 prompts include
`images[{mediaUrl, altText}]` in Content order; image URLs may be `https://` or Base64 data URIs
(`image/png`, `image/jpeg`, `image/svg+xml`). Clients render them through an image element.
Content requires exactly one essay question per essay block, nonblank `chartFacts` of 1–2,000 characters
and at least one attached `IMAGE` for Task 1; invalid blocks return `INVALID_LESSON_BLOCK`, invalid
media references return `INVALID_MEDIA_REFERENCE`. These are Content validation errors; Learning maps
Content failures as described below. Learners never receive `chartFacts` or `answerSpec`.
The seeded prompts set `minWords` to 150 for Task 1 and 250 for Task 2; submission validation accepts
50–1,000 words for either task.

Contract: [`lesson-writing-v1`](../../docs/contracts/lesson-writing-v1.md). Order: validate (50–1,000 words,
≤ 10,000 characters) → look up `requestId` → load the lesson → check the balance (Access `GET /api/access/me/points`)
→ transaction: lesson gate and a `GRADING` row → daily limit (`llm_daily_usage`, 10 per day in `Asia/Ho_Chi_Minh`)
→ LLM, outside any transaction → grade stored as `PAYMENT_PENDING` → debit 3 points (`POST /internal/access/points/debit`,
key `lesson-writing:{userId}:{requestId}`) → transaction: `GRADED` and `lesson_writing` evidence. Calls to Access use
the learner's own bearer. A resend with the same `requestId` continues where the last one stopped, so the LLM is not
called twice for one grade and points are charged once. LLM failure charges nothing; a grading older than 120 s no
longer blocks the block.

`EssayGrader` sends the essay and Task 1 `chartFacts` as tagged text; it does not send images to the LLM.
The criteria are exactly `TA`, `CC`, `LR`, `GRA` for `TASK_1` (Task Achievement against the chart facts),
and `TR`, `CC`, `LR`, `GRA` for `TASK_2` (Task Response). It accepts 0–9 half bands,
retries one malformed reply with low reasoning effort, trims free
text, and computes the overall band itself. Essays, prompts and LLM output are never logged. The essay block in
`GET /lessons/{id}` shows `latestSubmission` (grade only once `GRADED`) and `sampleAnswer` after the block is passed.

While `learning.grading-service.writing-enabled` is on (the default of the config repository), the grading step runs in
grading-service. `GradingServiceJob` takes a unit of the learner's day, stores a `writing_grading_requests` row and
queues `grading.writing-requested.v1` in one transaction; `WritingGradingCompletedListener` records the answer once per
request. A failed answer gives the unit back. A request without an answer is sent again after 5 minutes under the same id
and fails as `GRADING_ABANDONED` after 15. An essay that waits for an answer is never stale and is never graded here,
even after the switch is turned off.

Test essays are sent by Assessment. Learning listens to those requests and their answers on
`learning.test-essay-grading.v1` and keeps one `test_essay_grades` row per essay, which the learner reads in detail. The
view `assessment_essays` joins them with the essays Learning graded itself (`essay_grading_jobs`), which still happens
while `ASSESSMENT_GRADING_SERVICE_WRITING_ENABLED` is off.

The stored `EssayPrompt` snapshot contains `questionVersionId`, `stem`, `task`, `minWords`, `passBand`,
`chartFacts`, `sampleAnswer`, `images` and `knowledgePointIds`, so retries keep the original prompt.
Writing in final topic tests remains outside the MVP pending the fee policy; essay blocks do not block lesson completion.

Counted lesson and lesson Practice essays can create optional reviews for failed rubric criterion KPs. The default
maximum is two per submission (`learning.writing.criterion-review-limit`), choosing the lowest bands first and requiring
an unrevealed eligible set. These `WRITING_CRITERION` reviews never block lessons, Practice or topic tests and never
affect Practice clearance. They appear in the additive `weak` review-basket group while outside the existing groups.
Free writing, revisions and judged sub knowledge points do not create these reviews. See
[lesson-writing-v1](../../docs/contracts/lesson-writing-v1.md#optional-criterion-reviews) for the rules and limits.

An examiner's finished Writing review is applied to mastery by `ApplyHumanReviewResultUseCase` (from
`assessment.human-review-completed.v1`). Its criterion bands count as `human_review` evidence with weight
`learning.mastery.mp1.source-weights.human-review` (default `0.75`) and replace the AI's criterion evidence for the same essay; its
approved error codes count against their trap points. Up to `learning.human-review.review-limit` (default `2`) optional reviews follow,
shared between `ERROR_PATTERN` and `WRITING_CRITERION`. Dead letters of `learning.human-review-completed.v1.dlq` are replayed with
`POST /api/learning/admin/dead-letters/{queue}/replay`. See [human-review-completed-v1](../../docs/contracts/human-review-completed-v1.md).

## AI Speaking practice

Speaking submissions are graded asynchronously with Azure Speech followed by one LLM request. Each submission snapshots
the active Content rubric, caches Azure analysis by recording, stores learner-facing `display` separately from internal
`signals`, and charges points only after a valid grade is saved. A grade never changes the learner's mastery on its own: Speaking practice from the catalogue is outside the course. The one
exception is the recorded answer of a lesson's practice set (`SPK-REC-n`, opened with
`POST /practice-attempts/{id}/speaking-submissions`): once graded it counts as `lesson_speaking` evidence when that practice
attempt is submitted, on the question's points, on each criterion's point (FC, LR, GRA, PR) and, for marked errors that have a
trap point, as `error_trap` evidence. A criterion below the pass band earns an optional `SPEAKING_CRITERION` review. An AI grade never
blocks: only a human examiner's grade escalates a waiting Writing criterion review, and only from another essay. The scheduler and submission endpoint are disabled by
default until the starter rubric is reviewed. See the [Speaking grading contract](../../docs/contracts/speaking-practice-grading-v1.md).

While `learning.grading-service.speaking-enabled` is on (the default of the config repository), the analysis and the grading
run in grading-service. `SpeakingGradingServiceJob` takes a unit of the learner's day, stores a `speaking_grading_requests`
row and queues `grading.speaking-requested.v1` in one transaction; the learner's standing goes with it.
`SpeakingGradeCompletedListener` records the answer once per request, and an answer without a grade gives the unit back. A
request without an answer is sent again after 5 minutes under the same id and ends as `MAX_ATTEMPTS_REACHED` after 30. A
submission that was sent is never graded here, even after the switch is turned off.

Test Speaking is sent by Assessment. Learning listens to those requests and their answers on
`learning.test-speaking-grading.v1` and keeps them in `placement_speaking_jobs`, which the learner reads in detail. Learning
still grades the ones Assessment sends it while `ASSESSMENT_GRADING_SERVICE_SPEAKING_ENABLED` is off.

## Assessment results

The consumer reads queue `learning.assessment-completed.v2` (bound to `assessment.events` /
`assessment.completed.v2`), with a TTL retry queue and a DLQ. Each result version is applied in one transaction
under the user lock and acknowledged after commit: versions are idempotent per attempt and a higher version replaces
the attempt's `assessment` evidence. Equal or older versions are ignored. No learning goal or existing learning
progress is required, and the consumer makes no HTTP calls. `TOPIC_GATE` selects the latest assignment for the same
user/package version with `consumed_at IS NULL` and `assigned_at <= completed_at`, consumes it even on failure and
passes the topic at 70% (one way); `TOPIC_GATE`, `MOCK` and `OFFICIAL_PRACTICE`
reevaluate reviews; `PLACEMENT` only records its version. Contract violations and the last failed attempt go to the
DLQ with header `x-learning-failure`. Settings: `LEARNING_RETRY_DELAY_MS` (30 s), `LEARNING_MAX_DELIVERY_ATTEMPTS`
(5), `LEARNING_CONSUMER_ENABLED` (true).

Learning errors use `{detail, code}`; `REVIEW_REQUIRED` additionally includes
`reviews` with `reviewId`, `lessonId`, `knowledgePointId`, and `skill` when known. Malformed requests return
422. `REVIEW_REQUIRED` remains HTTP 403, and so is `PRACTICE_REQUIRED` at the lesson gate (with `lessonIds`);
`PRACTICE_LOCKED`, `PRACTICE_REQUIRED` when asking for a topic test (with `lessonIds`), and
`ATTEMPT_ALREADY_SUBMITTED` return HTTP 409. Content reads forward the authenticated internal bearer and `X-Correlation-Id`;
missing content maps to `404 NOT_FOUND`, transport/unavailability errors to
`503 CONTENT_UNAVAILABLE`, and other Content failures to `502 CONTENT_FAILURE`.

## Staff reads

`GET /api/learning/admin/work-items` (Examiner work queue; optional `kind` filter) lists AI result reports (rows of the
older remediation and learner-flag kinds stay listed until finished). It reads only Learning's own data and never calls Content. Roles, filters and shapes:
[learning-staff-area-v1](../../docs/contracts/learning-staff-area-v1.md).

## Structure and references

Layers follow `api → application → domain`, with HTTP, RabbitMQ and JDBC adapters under
`infrastructure`. The domain has no Spring or persistence imports.
The service owns its PostgreSQL schema (Flyway migrations through V36) and does not read other services' databases.

| Layer | Contents |
| --- | --- |
| `domain/aggregate` | `LessonProgress` (blocks passed, completion once), `LearnerCurriculum` (topic order, one-way pass; entity `TopicProgress`), `ReviewItem` (open set, DONE / SKIPPED after three failed sets; entity `ReviewSet`), `TopicTestAssignment` (consumed once, 70% passes), `WritingSubmission` (GRADING → PAYMENT_PENDING → GRADED, GRADING → FAILED → GRADING) |
| `domain/repository` | One repository per aggregate, plus `KnowledgeEvidenceRepository` (evidence and mastery history) and `KnowledgePointCatalogRepository` |
| `domain/service`, `domain/vo` | Pure rules (`MasteryCalculator`, `ReviewRule`, `AnswerSpecGrader`, `PassMark`, `PackageRotation`, …) and value objects (statuses, `KnowledgeEvidence`, `EssayPrompt`, `WritingGrade`) |
| `application/port` | Content, Access and LLM clients; `LearnerLock`, the submission logs replayed by `requestId`, `AssessmentResultLog`, `LlmUsageQuota` |
| `application/service`, `application/usecase` | Lesson gate (`LessonAccess`), review insertion, essay grading, the learner's lesson view (`LessonViewAssembler`, `WritingSubmissionViewAssembler`); one use case per action, invoked via `execute`; controllers map application results to response DTOs |

State changes go through aggregate methods; adapters only read and write rows. Writes of one learner run under
`LearnerLock`. Writing moves out of GRADING without that lock, so `WritingSubmissionRepository.save` writes only if
the row still has the status it was loaded with and returns false otherwise.

- [Internal Content contract](../../docs/contracts/learning-content-internal-v1.md)
- [Answer grading contract](../../docs/contracts/answer-spec-v1.md)
- [Assessment event contract](../../docs/contracts/assessment-completed-v2.md)

## Error trap evidence and feedback

Learning stores trap-child mastery as `error_trap` evidence with weight 0.3; it does not count toward the MP-1.0 practice
limit. Child IDs and error-code mappings come from the local knowledge-point catalog, so grading and evidence writes do
not call Content. After grading, learner-facing results may include the active error type's name and `fixHint` when the
lookup succeeds. Review selection uses the weakest eligible child to choose parent-KP sets and may create one optional
`ERROR_PATTERN` review for that parent. Learner reports and trees nest only trap children with evidence under parents;
child KPs are excluded from parent rollups and practice availability.


## Topic display cache

`TopicCatalog` caches Content topic-sequence responses used for display with Redis keys `cache:learning:topic-sequence:v1:base` and `cache:learning:topic-sequence:v1:error-traps` (60-second TTL). Cache misses, malformed entries, and Redis failures read through to Content. Set `LEARNING_TOPIC_CACHE_ENABLED=false` to disable it; `learning.topic-cache.enabled` defaults to false in application code and true in config-repo, and `learning.topic-cache.ttl-seconds` defaults to 60. State-changing and access-decision reads continue to call Content directly.

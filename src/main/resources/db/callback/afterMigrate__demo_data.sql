-- Badges for the test learners user-service seeds (its afterMigrate__demo_data.sql lists them), so the community feed
-- can be tried without playing for days. Written after every Flyway migrate while DEMO_DATA_ENABLED is true (the
-- default; production sets it to false). Idempotent: a badge already held keeps its award time.
--
--   premium@ielts.demo  ...1013  badges in every tier up to the 365-day streak, so each look can be seen;
--                                community-service has already shared three of them as cards
--   points@ielts.demo   ...1012  three badges; one is shared, FIRST_TOPIC_TEST is left to share by hand
--   free@ielts.demo     ...1011  none, to try sharing an achievement not earned (403)
--
-- No points or XP are granted for these badges: the rows stand in for history, not for a new award.
INSERT INTO learner_badges (user_id, badge_code, awarded_at)
SELECT seed.user_id, seed.badge_code, now() - seed.age
FROM (VALUES ('00000000-0000-0000-0000-000000001013'::uuid, 'STREAK_3', INTERVAL '400 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'STREAK_7', INTERVAL '30 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'STREAK_14', INTERVAL '25 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'STREAK_60', INTERVAL '300 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'STREAK_100', INTERVAL '260 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'STREAK_200', INTERVAL '160 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'STREAK_365', INTERVAL '3 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'LEVEL_5', INTERVAL '40 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'LEVEL_20', INTERVAL '4 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'KP_MAINTAIN_5', INTERVAL '15 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'KP_MAINTAIN_25', INTERVAL '6 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'QUESTS_10', INTERVAL '12 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'STREAK_30', INTERVAL '2 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'LEVEL_10', INTERVAL '5 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'FIRST_TOPIC_TEST', INTERVAL '20 days'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'COURSE_PASSED', INTERVAL '1 day'),
             ('00000000-0000-0000-0000-000000001013'::uuid, 'KP_MAINTAIN_10', INTERVAL '8 days'),
             ('00000000-0000-0000-0000-000000001012'::uuid, 'STREAK_3', INTERVAL '7 days'),
             ('00000000-0000-0000-0000-000000001012'::uuid, 'STREAK_7', INTERVAL '3 days'),
             ('00000000-0000-0000-0000-000000001012'::uuid, 'FIRST_TOPIC_TEST', INTERVAL '6 days'))
     AS seed(user_id, badge_code, age)
WHERE '${demoData}' = 'true'
ON CONFLICT DO NOTHING;

-- Answer history of the forty learners user-service seeds as hocvien01..40@ielts.demo (...1101 to ...1140), so the
-- administrator's activity screen has DAU, WAU, MAU and weekly retention to show. Sample data, not real usage.
--
-- Learners join over the last thirteen weeks; a quarter only answer on their first day, an eighth stop after four weeks, and the rest answer
-- on fewer days as weeks go by. A learner's first day is fixed by the first run, and each row's id comes from the learner, the day
-- and the question, so a later run only adds the days since the last one. The learners have no course, evidence or
-- badge: nothing here changes a score, a league or a flag.
INSERT INTO question_attempt_events (id, user_id, question_version_id, correct, score, max_score, duration_ms, source,
                                     source_reference_id, first_submission, occurred_at)
SELECT md5('demo-activity:' || answer.n || ':' || answer.day || ':' || answer.question)::uuid,
       answer.user_id,
       md5('demo-question:' || answer.question)::uuid,
       answer.correct, CASE WHEN answer.correct THEN 1 ELSE 0 END, 1,
       15000 + abs(hashtext(answer.n || ':' || answer.day || ':' || answer.question || ':time')) % 45000,
       'free_practice',
       md5('demo-session:' || answer.n || ':' || answer.day)::uuid,
       TRUE,
       answer.occurred_at
FROM (
    SELECT active.n, active.user_id, active.day, question,
           abs(hashtext(active.n || ':' || active.day || ':' || question)) % 100 < 68 AS correct,
           -- Between 07:00 and 21:59 Vietnam time, one question a minute.
           (active.day + INTERVAL '7 hours' + question * INTERVAL '1 minute'
               + (abs(hashtext(active.n || ':' || active.day || ':hour')) % 890) * INTERVAL '1 minute')
               AT TIME ZONE 'Asia/Ho_Chi_Minh' AS occurred_at
    FROM (
        SELECT learner.n, learner.user_id, day::date AS day, (day::date - learner.first_day) / 7 AS week,
               day::date = learner.first_day AS is_first_day
        FROM (
            SELECT n, ids.user_id,
                   COALESCE((SELECT (min(e.occurred_at) AT TIME ZONE 'Asia/Ho_Chi_Minh')::date
                             FROM question_attempt_events e WHERE e.user_id = ids.user_id),
                            (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date
                                - (ARRAY[1, 2, 3, 4, 5, 6, 8, 10, 11, 12])[1 + (n - 1) % 10] * 7 - n % 7) AS first_day
            FROM generate_series(1, 40) AS n
            CROSS JOIN LATERAL (SELECT ('00000000-0000-0000-0000-' || lpad((1100 + n)::text, 12, '0'))::uuid AS user_id) ids
        ) learner
        CROSS JOIN LATERAL generate_series(learner.first_day::timestamp,
                                           (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date::timestamp,
                                           INTERVAL '1 day') AS day
    ) active
    CROSS JOIN generate_series(1, 4) AS question
    WHERE active.is_first_day
       OR (abs(hashtext(active.n || ':' || active.day || ':active')) % 100 < GREATEST(60 - active.week * 5, 30)
           AND active.week < CASE WHEN active.n % 4 = 0 THEN 0 WHEN active.n % 8 = 1 THEN 4 ELSE 100000 END)
) answer
WHERE '${demoData}' = 'true'
  AND answer.occurred_at <= now()
ON CONFLICT DO NOTHING;

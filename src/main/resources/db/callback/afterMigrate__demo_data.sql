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

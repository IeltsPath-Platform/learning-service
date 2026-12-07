-- Learning no longer gives points as a reward. Badges and quests still open to learners promise none; a quest already
-- completed keeps what it paid.
UPDATE badges SET reward_points = 0;
UPDATE daily_quests SET points_reward = 0 WHERE completed_at IS NULL;

-- Historical outcomes still record the question's points when their practice set is submitted.
ALTER TABLE human_review_outcomes ADD COLUMN question_points_applied boolean NOT NULL DEFAULT false;

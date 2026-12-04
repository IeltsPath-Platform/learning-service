-- More milestones in the four counted families, so a learner always has a next badge in sight. The conditions live in
-- BadgeRules like the first ones; a learner who already passed a new milestone gets it the next time that family is
-- counted (next answer, level, quest or mastery change), with its points, through the usual award path.
INSERT INTO badges (code, name, description, reward_points) VALUES
    ('STREAK_3', 'Chuỗi 3 ngày', 'Học liên tục 3 ngày.', 2),
    ('STREAK_14', 'Chuỗi 14 ngày', 'Học liên tục 14 ngày.', 8),
    ('STREAK_60', 'Chuỗi 60 ngày', 'Học liên tục 60 ngày.', 30),
    ('STREAK_200', 'Chuỗi 200 ngày', 'Học liên tục 200 ngày.', 70),
    ('STREAK_365', 'Chuỗi 365 ngày', 'Học liên tục trọn một năm.', 100),
    ('KP_MAINTAIN_5', '5 kiến thức vững', 'Có 5 điểm kiến thức ở mức vững.', 2),
    ('KP_MAINTAIN_25', '25 kiến thức vững', 'Có 25 điểm kiến thức ở mức vững.', 10),
    ('KP_MAINTAIN_100', '100 kiến thức vững', 'Có 100 điểm kiến thức ở mức vững.', 40),
    ('KP_MAINTAIN_200', '200 kiến thức vững', 'Có 200 điểm kiến thức ở mức vững.', 80),
    ('LEVEL_5', 'Cấp độ 5', 'Đạt cấp độ 5.', 5),
    ('LEVEL_20', 'Cấp độ 20', 'Đạt cấp độ 20.', 30),
    ('LEVEL_30', 'Cấp độ 30', 'Đạt cấp độ 30.', 50),
    ('LEVEL_50', 'Cấp độ 50', 'Đạt cấp độ 50.', 100),
    ('QUESTS_10', '10 nhiệm vụ ngày', 'Hoàn thành 10 nhiệm vụ ngày.', 3),
    ('QUESTS_100', '100 nhiệm vụ ngày', 'Hoàn thành 100 nhiệm vụ ngày.', 30),
    ('QUESTS_300', '300 nhiệm vụ ngày', 'Hoàn thành 300 nhiệm vụ ngày.', 80);

-- The first two maintain badges spelled the English tier name in their description; the learner never sees that word
-- elsewhere, so it goes.
UPDATE badges SET description = 'Có 10 điểm kiến thức ở mức vững.' WHERE code = 'KP_MAINTAIN_10';
UPDATE badges SET description = 'Có 50 điểm kiến thức ở mức vững.' WHERE code = 'KP_MAINTAIN_50';

-- An open final-test code follows its package when the package is published again or withdrawn. The versions it
-- held before are kept, so an attempt already started on one of them still counts.
ALTER TABLE topic_test_assignments ADD COLUMN previous_version_ids UUID[] NOT NULL DEFAULT '{}';
ALTER TABLE course_test_assignments ADD COLUMN previous_version_ids UUID[] NOT NULL DEFAULT '{}';

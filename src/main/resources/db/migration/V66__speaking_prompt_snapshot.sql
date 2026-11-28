-- What a Speaking submission was about, kept when it is opened like the prompt of an essay: {"title": "<test title>"}.
-- The title lives in Content, which Learning reads only over HTTP, so the history needs its own copy. Submissions opened
-- before this column existed keep it null and are listed without a title.
ALTER TABLE speaking_submissions ADD COLUMN prompt_snapshot JSONB;

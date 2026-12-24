-- The change an answer offers to make, worded as the cook's request; the
-- recipe chat shows it as a button.
ALTER TABLE recipe_chat_messages ADD COLUMN offer TEXT NOT NULL DEFAULT '';

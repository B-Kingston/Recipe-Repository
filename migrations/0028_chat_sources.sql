-- The web pages a chat answer relied on, shown as a Sources pill under it:
-- a JSON array of {"title","url"}, empty when the answer searched nothing.
ALTER TABLE recipe_chat_messages ADD COLUMN sources_json TEXT NOT NULL DEFAULT '';

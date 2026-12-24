-- An answer made by pressing an offer's button names the answer that offered
-- it. saved_json is the recipe as an applied chat change left it, so an offer
-- can be undone while the recipe is still exactly that.
ALTER TABLE recipe_chat_messages ADD COLUMN offered_by TEXT NOT NULL DEFAULT '';
ALTER TABLE recipe_chat_messages ADD COLUMN saved_json TEXT NOT NULL DEFAULT '';

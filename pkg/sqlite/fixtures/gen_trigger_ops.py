import random, sys
seed = int(sys.argv[1]) if len(sys.argv)>1 else 12345
rnd = random.Random(seed)
ops = ["PRAGMA foreign_keys=ON;"]
users = [f"u{i}" for i in range(5)]
for u in users:
    ops.append(f"INSERT INTO users(id,username,password_hash,created_at) VALUES('{u}','{u}','x','t');")
live_recipes = {}
live_blocks = {}   # id -> recipe
live_versions = {} # id -> recipe
live_notes = {}    # id -> recipe
live_chats = {}    # id -> recipe
live_sources = {}  # id -> recipe
all_blocks, all_versions, all_notes, all_chats = [], [], [], []
next_src = 0
next_step = 0
statuses = ["'done'","'pending'","'failed'","'needs_settings'"]
states = ["''","'drafting'","'ready'","'applied'","'discarded'","'failed'"]
roles = ["'user'","'assistant'","'change'"]

def drop_recipe(r):
    live_recipes.pop(r, None)
    for d in (live_blocks, live_versions, live_notes, live_chats, live_sources):
        for k in [k for k,v in d.items() if v == r]:
            del d[k]

for step in range(500):
    if not live_recipes or rnd.randrange(8) == 0:
        r = f"r{step}"
        u = rnd.choice(users)
        ops.append(f"INSERT INTO recipes(id,user_id,title,description,created_at,updated_at) VALUES('{r}','{u}','t{step}','d','t','t');")
        live_recipes[r] = True
    if rnd.randrange(10) == 0:
        r = rnd.choice(list(live_recipes.keys()))
        ops.append(f"UPDATE recipes SET title='u{step}', updated_at='t{step}' WHERE id='{r}';")
    if rnd.randrange(14) == 0 and len(live_recipes) > 1:
        r = rnd.choice(list(live_recipes.keys()))
        ops.append(f"DELETE FROM recipes WHERE id = '{r}';")
        drop_recipe(r)
    if rnd.randrange(4) == 0:
        r = rnd.choice(list(live_recipes.keys()))
        b = f"b{step}"
        sec = rnd.choice(["ingredient","step"])
        ops.append(f"INSERT INTO recipe_blocks(id,recipe_id,section,position,text,optional) VALUES('{b}','{r}','{sec}',{step},'x',{rnd.randrange(0,2)});")
        live_blocks[b] = r; all_blocks.append(b)
    if rnd.randrange(6) == 0 and all_blocks:
        b = rnd.choice(all_blocks)
        ops.append(f"UPDATE recipe_blocks SET text='y{step}', optional={rnd.randrange(0,2)} WHERE id='{b}';")
    if rnd.randrange(7) == 0 and all_blocks:
        b = rnd.choice(all_blocks)
        ops.append(f"DELETE FROM recipe_blocks WHERE id='{b}';")
        live_blocks.pop(b, None)
    if rnd.randrange(4) == 0:
        r = rnd.choice(list(live_recipes.keys()))
        v = f"v{step}"
        ops.append(f"INSERT INTO recipe_versions(id,recipe_id,version,label,snapshot,created_at) VALUES('{v}','{r}',{step+1},'l','{{}}','t');")
        live_versions[v] = r; all_versions.append(v)
    if rnd.randrange(6) == 0 and all_versions:
        v = rnd.choice(all_versions)
        ops.append(f"UPDATE recipe_versions SET label='m{step}', snapshot='{{}}' WHERE id='{v}';")
    if rnd.randrange(5) == 0 and all_versions:
        v = rnd.choice(all_versions)
        ops.append(f"DELETE FROM recipe_versions WHERE id='{v}';")
        live_versions.pop(v, None)
    if rnd.randrange(4) == 0:
        r = rnd.choice(list(live_recipes.keys()))
        n = f"n{step}"
        u = rnd.choice(users)
        ver = rnd.choice(["NULL", str(rnd.randrange(1,5))])
        ops.append(f"INSERT INTO recipe_notes(id,user_id,recipe_id,version,body,created_at,updated_at) VALUES('{n}','{u}','{r}',{ver},'b{step}','t','t');")
        live_notes[n] = r; all_notes.append(n)
    if rnd.randrange(6) == 0 and all_notes:
        n = rnd.choice(all_notes)
        if rnd.randrange(2)==0:
            ops.append(f"UPDATE recipe_notes SET body='c{step}', updated_at='t{step}' WHERE id='{n}';")
        else:
            ops.append(f"DELETE FROM recipe_notes WHERE id='{n}';")
            live_notes.pop(n, None)
    if rnd.randrange(4) == 0:
        r = rnd.choice(list(live_recipes.keys()))
        c = f"c{step}"
        u = rnd.choice(users)
        role = rnd.choice(roles); st = rnd.choice(statuses); cs = rnd.choice(states)
        ops.append(f"INSERT INTO recipe_chat_messages(id,user_id,recipe_id,role,content,status,change_label,change_state,created_at) VALUES('{c}','{u}','{r}',{role},'q{step}',{st},'',{cs},'t');")
        live_chats[c] = r; all_chats.append(c)
    if rnd.randrange(6) == 0 and all_chats:
        c = rnd.choice(all_chats)
        if rnd.randrange(2)==0:
            st = rnd.choice(statuses); cs = rnd.choice(states)
            ops.append(f"UPDATE recipe_chat_messages SET status={st}, change_state={cs}, content='z{step}' WHERE id='{c}';")
        else:
            ops.append(f"DELETE FROM recipe_chat_messages WHERE id='{c}';")
            live_chats.pop(c, None)
    if rnd.randrange(5) == 0 and live_chats and live_notes:
        # keep a chat answer / note coexistence pattern with chat_message_id FK ON DELETE SET NULL
        c = rnd.choice(list(live_chats.keys()))
        ops.append(f"DELETE FROM recipe_chat_messages WHERE id='{c}';")
        live_chats.pop(c, None)
    if rnd.randrange(5) == 0:
        r = rnd.choice(list(live_recipes.keys()))
        s = f"s{step}"; next_src += 1
        ops.append(f"INSERT INTO recipe_sources(id,recipe_id,position,title,url) VALUES('{s}','{r}',{next_src},'t','http://x/{next_src}');")
        live_sources[s] = r
    if rnd.randrange(5) == 0 and live_blocks:
        b = rnd.choice(list(live_blocks.keys()))
        s = f"i{step}"; next_step += 1
        ops.append(f"INSERT INTO recipe_step_ingredients(id,step_id,position,text) VALUES('{s}','{b}',{next_step},'ing');")
    if rnd.randrange(9) == 0 and all_versions:
        v = rnd.choice(all_versions)
        # delete a version's own sync doc first? only if it was inserted via trigger, sync_docs row exists; this can alter behavior; keep occasional
        ops.append(f"DELETE FROM recipe_versions WHERE id='{v}';")
        live_versions.pop(v, None)
    if rnd.randrange(11) == 0 and len(live_recipes) > 1:
        r = rnd.choice(list(live_recipes.keys()))
        ops.append(f"DELETE FROM recipes WHERE id='{r}';")
        drop_recipe(r)
ops.append("UPDATE recipes SET title='final' WHERE id=(SELECT min(id) FROM recipes);")
text = "\n".join(ops) + "\n"
if len(sys.argv) > 2:
    open(sys.argv[2], "w").write(text)
else:
    sys.stdout.write(text)

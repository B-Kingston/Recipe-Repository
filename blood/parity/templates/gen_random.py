#!/usr/bin/env python3
"""Random hostile fixtures for every page, from the view structs in pkg/views.

Usage: gen_random.py VIEWS_DIR OUT N_BIG N_SMALL SEED [unsafe]
N_BIG recipe and settings pages, N_SMALL of every other page. Struct fields
are read from the .blood files and enum-like values from the comparisons in
the templates, so a new field or page is covered without editing this file.
With "unsafe", URL fields also get schemes the views must block.
"""
import glob, json, os, random, re, sys
V=sys.argv[1].rstrip('/')+'/'; out=sys.argv[2]; n_big,n_small,seed=map(int,sys.argv[3:6]); unsafe=len(sys.argv)>6
R=random.Random(seed)
H=['','a','<script>alert(1)</script>','"><img src=x onerror=alert(1)>',"' onmouseover='x",'</textarea><b>','</title><svg/onload=1>','&amp;','&','&#38;','&lt','&quot;&#39;','a\x00b','\x00'*3,'x'*40+'\x00','é\u2028ß','👩‍🍳<','a\r\nb\r','\t \n','`=`','{{.x}}','{% if %}','-->','<!--','x'*31+'<','x'*32+'&','x'*33+'"','<'*70,"'"*33,'%41%zz%','a b+c',']]>','ŉ ß ﬁ','ǆ','İi','\u00a0 x \u3000','Two Words','4','0','javascript:alert(1)','\ufeffz','\x7f\x1b','𝒳','ᾳ','plain text']
SAFEU=['/recipes/r1?view=chart&step=1','https://e.com/a b?x=1&y="<>\'','http://é.com/','//evil.example/x','','#f','?q','mailto:a@b','HTTPS://x/%zz','rel/path:1',' /lead','https://e/\r\n','/a\x00b','tel:1']
BADU=['javascript:alert(1)',' javascript:alert(2)','JaVaScRiPt:alert(3)','data:text/html,<script>','java\nscript:alert(1)','\x01javascript:1','vbscript:x','x:y','javascript&colon;1:2']
E={'role':['user','change','assistant',''],'status':['pending','done','done','done','needs_settings','failed'],'change_state':['','ready','ready','ready','applied','discarded','failed'],'stage':['email','code','unlock','paste','new','linked','linked','linked','delete','??'],'measurement':['metric','imperial','source'],'search_choice':['shared','embeddings','bm25'],'thumb_state':['idle','pending','choosing']}
def s():
    r=R.random()
    if r<.25: return ''
    if r<.75: return R.choice(H)
    return ''.join(R.choice(H) if R.random()<.5 else chr(R.choice([R.randrange(1,128),R.randrange(128,0xd800),R.randrange(0x10000,0x10400)])) for _ in range(R.randrange(1,12)))
def url():
    return R.choice(BADU) if unsafe and R.random()<.4 else R.choice(SAFEU)
def base_val(st,f,ty):
    m=re.match(r'Option<(.*)>$',ty)
    if m: return None if R.random()<.3 else base_val(st,f,m[1])
    m=re.match(r'Vec<(.*)>$',ty)
    if m: return [base_val(st,f,m[1]) for _ in range(R.choice([0,0,1,1,2,3]))]
    if ty=='bool': return R.random()<.5
    if ty in('i64','u64'):
        if f=='timer_seconds': return R.choice([-5,0,5,9,10,59,60,61,3599,3600,86400])
        if f in('active_version','version','version_link','serves','original','options','fixed_version'): return R.randrange(0,5)
        if f in('prep_minutes','cook_minutes'): return R.choice([-3,0,1,5,59,60,61,120,10**12])
        if ty=='i64' and R.random()<.1: return R.choice([-1,-2**62,2**62])
        return R.choice([0,1,2,9,10,99,100,999,1000,12345,2**40])
    if ty=='f64': return 1.5
    if ty=='str':
        if f=='kind' and st=='ItemChange': return R.choice(['added','removed','moved','changed','x"'])
        if f=='kind': return R.choice(['ins','del','same'])
        if f in E: return R.choice(E[f])
        if f in('href','previous_href','next_href','stills','back') and not(st=='NotesPanel') or (st=='Source' and f=='url'): return url()
        if f=='query': return R.choice(['','&serves=6','&serves=6','&','x','&a="<'])
        if f=='cleaner_provider': return R.choice(['','pi','claude','e1','e2'])
        if (st,f) in(('EndpointRow','id'),('Member','id'),('GroupPanel','user_id')): return R.choice(['e1','e2',s()])
        if f in('slug','pinned'): return R.choice(['','a','b','c'])
        if f=='name' and st=='FilingOption' or f=='automatic': return R.choice(['Other','','Desserts & sweets','French',s()])
        return s()
    return {k:val(ty,k,x) for k,x in S[ty]}
S={}
for f in glob.glob(V+'*.blood'):
    for m in re.finditer(r'struct (\w+) \{(.*?)\n\}',open(f).read(),re.S): S[m[1]]=[(a, re.sub(r'\s*=.*$','',b).strip()) for a,b in re.findall(r'pub (\w+): (.+)',m[2])]
T={}
d=open(V+'differential_tests.blood').read()
for m in re.finditer(r'priv fn dt_page_(\w+)\(.*?let view: (\w+) =',d,re.S): T[m[1]]=m[2]
# literals each field is compared with, per page
def lits(page):
    L={}
    for f in [page]+(['recipe_notes','version_tabs'] if page in('recipe','version') else [])+(['recipe_chat','recipe_chat_change'] if 'recipe' in page else []):
        for a,b in re.findall(r'\((?:eq|ne) \$?[\w.]*?\.(\w+) "([^"]*)"\)',open(V+f'templates/{f}.html').read()): L.setdefault(a,set()).add(b)
    return L
HU={'url','verification_uri','retry_url','draft_url','image_url','source_url'}
def val(st,f,ty):
    m=re.match(r'(Option|Vec)<(.*)>$',ty)
    if m:
        if m[1]=='Option': return None if R.random()<.3 else val(st,f,m[2])
        n=R.choice([0,0,1,1,2,3])
        if (st,f)==('LibraryCard','ingredients'): n=R.choice([0,1,2,6,7,8,9,10])
        return [val(st,f,m[2]) for _ in range(n)]
    if ty=='str':
        if PAGE not in('recipe','settings') and f in HU and st not in('PairingView','CloudKeyView'): return url()
        if PAGE not in('recipe','settings') and len(LIT.get(f,()))>0 and f not in('error','notice') and R.random()<.8: return R.choice(sorted(LIT[f])+['other'])
        if f in('selected_preset','key') and R.random()<.6: return R.choice(['openai','custom','x'])
        if f in('id','run_id') and st in('MediaDebugRunRow','MediaDebugRunView'): return R.choice([s(),'ab12-cd-ef','-x','x-','--',''])
        if f=='shelf': return R.choice(['Folders','Cuisines','A <B> & "C"'])  # only fixed labels reach |lower
    if f=='total' or f=='count' or f=='more' or f=='endpoint_count' or f=='url_count': return R.choice([0,1,2,3,7])
    if f=='schema_version': return R.choice([1,2,255])
    if st=='Block' and f=='optional': return R.choice([0,1,-1])
    if f=='card' : return R.choice([0,1,41])
    if ty in S: return {k:val(ty,k,x) for k,x in S[ty]}
    return base_val(st,f,ty)
for PAGE,vt in T.items():
    LIT=lits(PAGE); os.makedirs(f'{out}/{PAGE}',exist_ok=True)
    for i in range(n_big if PAGE in('recipe','settings') else n_small):
        x={k:val(vt,k,t) for k,t in S[vt]}
        if PAGE=='draft': n=len(x['recipe']['steps']); x['step_moments']=[val('DraftView','step_moments','Option<MomentView>') for _ in range(n)]
        if PAGE=='version' and x['versions'] and R.random()<.5: x['version']=x['versions'][0]['version']
        json.dump(x,open(f'{out}/{PAGE}/{i:05}.json','w'))

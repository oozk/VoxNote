"""Makes app/src/main/resources/words: the ordinary words of each language and names that are well known.

Usage: put the npm packages dictionary-en, -nl, -fr, -tr and -es unpacked as DIR/dictionary-XX-VERSION/package,
put the file `words` of https://github.com/enz/german-wordlist (public domain, CC0) in DIR as german-words,
install hunspell and `pip install wordfreq`, then run: python3 tools/make_word_lists.py DIR   (from the project root)
"""
import sys
DIR = sys.argv[1]
OUT = 'app/src/main/resources/words'
import subprocess,wordfreq,os
N=30000
# the German list has no names of places and no abbreviations; these are frequent and too short for names.txt
GERMAN_TOO=set("""wien köln bonn graz linz jena prag genf kiew kuba sylt trier celle worms italien spanien indien syrien libyen kanada australien
österreich schweiz rhein maas isar ostsee nordsee km cm mm kg qm lkw lkws pkw kfz usw bzw nato""".split())
def bad(words,l):
    enc='utf-8'
    d=[x for x in os.listdir(DIR) if x.startswith(f'dictionary-{l}-') and not x.endswith('.tgz')][0]
    r=subprocess.run(['hunspell','-i','utf-8','-l','-d',f'{DIR}/{d}/package/index'],input='\n'.join(words)+'\n',capture_output=True,text=True)
    return set(r.stdout.split('\n'))-{''}
tr_up=lambda w:('İ' if w[0]=='i' else w[0].upper())+w[1:]
top={l:[w for w in wordfreq.top_n_list(l,N) if w.isalpha() and len(w)>1 or w in('i','a','o','y','e','u','à')] for l in('en','nl','fr','de','tr','es')}
names=set()
lows={}
for l in('en','nl','fr','tr','es'):
    low=bad(top[l],l); lows[l]=low
    up=bad([ (tr_up(w) if l=='tr' else w.capitalize()) for w in low],l)
    names|={w for w in low if (tr_up(w) if l=='tr' else w.capitalize()) not in up} if l in('en','nl','fr') else set()
out={}
for l in top:
    if l=='de':
        # not with hunspell: its German dictionary is GPL, and VoxNote is shared with others
        german={w.strip().lower() for w in open(f'{DIR}/german-words',encoding='utf-8')}
        ok=[w for w in top[l] if w in german or w in GERMAN_TOO or w.replace('ss','ß') in german]
    else: ok=[w for w in top[l] if w not in lows[l] and not (l in('nl','fr') and w in names and w not in top[l][:400])]
    out[l]=ok
    print(l,len(top[l]),len(ok),ok[:12],[w for w in('thomas','leuven','maarten','onur','apple','roos','elan','philips','deniz','berlin','apfel','lantus') if w in set(ok)])
os.makedirs(OUT,exist_ok=True)
for l,w in out.items(): open(f'{OUT}/{l}.txt','w').write('\n'.join(w)+'\n')
# known names: frequent words that are no ordinary word, so a real "Fatima" is not taken for a misspelt "Fatma"
allw={w for l in out for w in out[l]}
n=sorted({w for l in top for w in top[l] if len(w)>4}-allw)
print('names',len(n))
open(f'{OUT}/names.txt','w').write('\n'.join(n)+'\n')

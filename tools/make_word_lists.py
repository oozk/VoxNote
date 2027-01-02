"""Makes app/src/main/resources/words: the ordinary words of each language and names that are well known.

Usage: put the npm packages dictionary-en, -nl, -fr, -de, -tr and -es unpacked as DIR/dictionary-XX-VERSION/package,
install hunspell and `pip install wordfreq`, then run: python3 tools/make_word_lists.py DIR   (from the project root)
"""
import sys
DIR = sys.argv[1]
OUT = 'app/src/main/resources/words'
import subprocess,wordfreq,os
N=30000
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
        low=bad(top[l],l); ssok={w for w in low if 'ss' in w and (w.replace('ss','ß') not in bad([w.replace('ss','ß')],l))}; low-=ssok; up=bad([w.capitalize() for w in low],l)
        ok=[w for w in top[l] if w not in low or (w.capitalize() not in up and w not in names)]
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

# tiny made-up corpus (2 surahs) for the engine simulation
import random
random.seed(7)
L="بتثجحخدذرزسشصضطظعغفقكلمنهوي"; V="\u064E\u064F\u0650"
def word():
    n=random.randint(4,8); s=""
    for _ in range(n): s+=random.choice(L)+(random.choice(V) if random.random()<.6 else ("ا" if random.random()<.2 else ""))
    return s
lines=[]
for sura,na in ((1,4),(2,5)):
    for a in range(1,na+1):
        ws=[word() for _ in range(random.randint(4,7))]
        lines.append("\t".join([str(sura),str(a)]+[f"w{sura}_{a}_{i}|{w}" for i,w in enumerate(ws)]))
open("mini.tsv","w",encoding="utf-8").write("\n".join(lines)+"\n")

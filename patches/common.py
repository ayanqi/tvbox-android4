from pathlib import Path
import os,sys
REL=Path('app/src/main/java/com/tvbox/android44/feature/player')
def root():
    for x in ([sys.argv[1]] if len(sys.argv)>1 else [])+[os.getcwd(),os.environ.get('GITHUB_WORKSPACE',''),str(Path(__file__).resolve().parent.parent)]:
        if x and (Path(x)/REL/'VodMediaSources.java').is_file(): return Path(x).resolve()/REL
    raise SystemExit('Cannot locate TVBox4.1+ source')
def put(p,text):
    if p.exists():
        raw=p.read_bytes(); old=raw.decode('utf-8-sig').replace('\r\n','\n')
        if old==text: print('skip',p);return
        raise SystemExit('Unexpected existing file: '+str(p))
    p.write_text(text,encoding='utf-8');print('created',p)
def replace(p,old,new):
    raw=p.read_bytes(); t=raw.decode('utf-8-sig').replace('\r\n','\n')
    if t.count(new)==1: print('skip',p);return
    if t.count(old)!=1: raise SystemExit('Unexpected anchor: '+str(p))
    data=t.replace(old,new).replace('\n','\r\n' if b'\r\n' in raw else '\n').encode();p.write_bytes((b'\xef\xbb\xbf' if raw.startswith(b'\xef\xbb\xbf') else b'')+data)

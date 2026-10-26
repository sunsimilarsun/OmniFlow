#!/usr/bin/env python3
"""B03 additive private Player/PiP declarations. Shared by both host generators."""
from __future__ import annotations
import argparse
import os
from pathlib import Path
import re
import tempfile
import xml.etree.ElementTree as ET

NS = '{http://schemas.android.com/apk/res/android}'
PLAYER = '.MediaPlayerActivity'
RECEIVER = '.PlayerPipActionReceiver'
CONFIG = ('orientation', 'screenSize', 'smallestScreenSize', 'screenLayout')

def rewrite(text: str) -> str:
    if '<!DOCTYPE' in text.upper() or '<!ENTITY' in text.upper():
        raise ValueError('Manifest DTD/entities are not accepted')
    root = ET.fromstring(text)
    apps = root.findall('application')
    if root.tag != 'manifest' or len(apps) != 1:
        raise ValueError('Expected one application')
    app = apps[0]
    def matches(name: str, suffix: str) -> bool:
        return name in (suffix, 'dev.omniflow.omniflow' + suffix)
    players = [x for x in app.findall('activity') if matches(x.get(NS+'name',''),PLAYER)]
    if len(players)!=1: raise ValueError('Expected one existing private player')
    player=players[0]
    if player.get(NS+'exported')!='false' or player.findall('intent-filter'):
        raise ValueError('Unsafe player declaration; refusing to relax protection')
    if player.get(NS+'supportsPictureInPicture') not in (None,'true','false'):
        raise ValueError('Unexpected PiP expression; review manually')
    receivers=[x for x in app.findall('receiver') if matches(x.get(NS+'name',''),RECEIVER)]
    if len(receivers)>1 or receivers and (receivers[0].get(NS+'exported')!='false' or receivers[0].findall('intent-filter')):
        raise ValueError('Unsafe PiP action receiver')
    pattern=r'<activity\b[^>]*android:name="(?:dev\.omniflow\.omniflow)?\.MediaPlayerActivity"[^>]*>'
    found=list(re.finditer(pattern,text,re.S))
    if len(found)!=1: raise ValueError('Unexpected player XML syntax; not rewritten')
    tag=found[0].group()
    def attr(tag: str,key: str,value: str) -> str:
        token='android:'+key
        pat=re.compile(r'\b'+re.escape(token)+r'="[^"]*"')
        new=token+'="'+value+'"'
        if len(pat.findall(tag))>1: raise ValueError('Duplicate attribute')
        if pat.search(tag):return pat.sub(lambda _:new,tag,1)
        close='/>' if tag.endswith('/>') else '>'
        return tag[:-len(close)].rstrip()+'\n            '+new+' '+close
    modes=[x for x in player.get(NS+'configChanges','').split('|') if x]
    for name in CONFIG:
        if name not in modes:modes.append(name)
    tag=attr(attr(tag,'supportsPictureInPicture','true'),'configChanges','|'.join(modes))
    output=text[:found[0].start()]+tag+text[found[0].end():]
    if not receivers:
        output=output.replace('</application>','        <receiver android:name=".PlayerPipActionReceiver" android:exported="false" />\n    </application>',1)
    ET.fromstring(output)
    return output

def main() -> int:
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('manifest',type=Path)
    parser.add_argument('--apply',action='store_true')
    args=parser.parse_args()
    path=args.manifest
    if path.is_symlink() or not path.is_file() or path.stat().st_size>1024*1024:raise SystemExit('Invalid manifest path/size')
    raw=path.read_bytes();text=raw.decode('utf-8');new=rewrite(text)
    if new==text:print('B03 player manifest already current');return 0
    if not args.apply:print('B03 player manifest requires update (read-only)');return 0
    temporary=None
    try:
        with tempfile.NamedTemporaryFile(dir=path.parent,prefix=path.name+'.b03-',delete=False) as stream:
            temporary=Path(stream.name);stream.write(new.encode('utf-8'));stream.flush();os.fsync(stream.fileno())
        os.replace(temporary,path)
    finally:
        if temporary is not None and temporary.exists():temporary.unlink()
    print('B03 private Player/PiP manifest updated');return 0
if __name__=='__main__':raise SystemExit(main())

from common import root,put
import json
from pathlib import Path
# JSON rules are compiled as Java literals.
rules=json.loads(Path(__file__).with_name('ad_rules.json').read_text(encoding='utf-8'))['rules']
rows=[]
for r in rules:
    for h in r['hosts']:
        for rx in r['regex']:
            rows.append('{'+json.dumps(h,ensure_ascii=False)+','+json.dumps(rx,ensure_ascii=False)+'}')
text='package com.tvbox.android44.feature.player;\nimport java.net.URI;\nimport java.util.regex.Pattern;\n// 中文备注：合并所有命中的内置规则，单条错误正则不影响其他规则。\nfinal class HlsAdRules {\n static boolean matches(String base,String url,String tags){\n String host=URI.create(base).getHost();if(host==null)return false;\n boolean hit=false;for(String[] r:ROWS)try{if((host.equalsIgnoreCase(r[0])||host.endsWith("."+r[0])||host.matches(r[0]))&&(Pattern.compile(r[1]).matcher(url).find()||Pattern.compile(r[1]).matcher(tags+"\\n"+url).find()))hit=true;}catch(RuntimeException ignored){}return hit;\n }\n static final String[][] ROWS={'+','.join(rows)+'};\n}\n'
put(root()/'HlsAdRules.java',text)

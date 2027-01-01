package mcagent;

/**
 * 网页控制面板：浏览器打开 http://127.0.0.1:25599/panel 即可用。
 * 只用原生 HTML/JS，不引外部资源，不写 cookie，所有请求都打同源接口。
 */
final class PanelPage {

    private PanelPage() {
    }

    static final String HTML = String.join("\n",
            "<!DOCTYPE html>",
            "<html lang='zh'><head><meta charset='utf-8'><title>mc-agent 控制台</title>",
            "<style>",
            "body{background:#12141a;color:#d8dee9;font:14px/1.6 system-ui,'Microsoft YaHei';margin:0;padding:18px}",
            "h2{margin:0 0 12px;font-size:18px;color:#8fd6ff}",
            "#stat{padding:8px 10px;background:#1b1f27;border-radius:6px;margin-bottom:12px}",
            ".row{display:flex;gap:8px;align-items:center;flex-wrap:wrap;margin-bottom:10px}",
            "input{background:#1b1f27;border:1px solid #2c3340;color:#d8dee9;border-radius:4px;padding:4px 6px}",
            "button{background:#2d6cdf;border:0;color:#fff;border-radius:4px;padding:6px 12px;cursor:pointer}",
            "button:hover{background:#3b7ff0}",
            "button.ghost{background:#2c3340}",
            "table{border-collapse:collapse;width:100%;margin-top:8px}",
            "th,td{text-align:left;padding:4px 8px;border-bottom:1px solid #232936}",
            "th{color:#8fa3bf;font-weight:500}",
            "#log{background:#0d0f14;border:1px solid #232936;border-radius:6px;padding:8px;height:180px;overflow:auto;white-space:pre-wrap;font:12px/1.5 Consolas,monospace;color:#9fb0c8}",
            "</style></head><body>",
            "<h2>mc-agent 控制台</h2>",
            "<div id='stat'>加载中…</div>",
            "<div class='row'>",
            "<input id='nm' value='P1' size='8' title='假人名'>",
            "<input id='x' value='1024' size='5' title='x'>",
            "<input id='y' value='151' size='5' title='y'>",
            "<input id='z' value='1024' size='5' title='z'>",
            "<button onclick='spawn()'>生成假人</button>",
            "<button onclick='call(\"/kit\",{target:document.getElementById(\"nm\").value})'>单人穿甲</button>",
            "<button class='ghost' onclick='call(\"/army/enable\",{on:1})'>军团开</button>",
            "<button class='ghost' onclick='call(\"/army/enable\",{on:0})'>军团关</button>",
            "<button class='ghost' onclick='refresh()'>刷新</button>",
            "</div>",
            "<table><thead><tr><th>名字</th><th>坐标</th><th>血量</th></tr></thead><tbody id='tb'></tbody></table>",
            "<h2 style='margin-top:16px;font-size:14px;color:#8fa3bf'>操作日志</h2>",
            "<div id='log'></div>",
            "<script>",
            "const L=document.getElementById('log');",
            "function say(s){L.textContent=new Date().toLocaleTimeString()+'  '+s+'\\n'+L.textContent;}",
            "async function call(path,q){const u=new URL(path,location.origin);for(const k in q)u.searchParams.set(k,q[k]);try{const t=await(await fetch(u)).text();say(path+' -> '+t.slice(0,400));refresh();}catch(e){say(path+' 失败 '+e);}}",
            "async function refresh(){try{const s=await(await fetch('/status')).json();const p=await(await fetch('/players')).json();document.getElementById('stat').textContent='tick '+s.serverTick+' · 假人 '+p.players.length;document.getElementById('tb').innerHTML=p.players.map(x=>'<tr><td>'+x.name+'</td><td>'+x.x.toFixed(1)+', '+x.y.toFixed(1)+', '+x.z.toFixed(1)+'</td><td>'+x.health+'</td></tr>').join('');}catch(e){document.getElementById('stat').textContent='读取失败 '+e;}}",
            "function spawn(){call('/spawn',{name:document.getElementById('nm').value,x:document.getElementById('x').value,y:document.getElementById('y').value,z:document.getElementById('z').value});}",
            "refresh();setInterval(refresh,3000);",
            "</script></body></html>");
}


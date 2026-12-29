import math
def run(name, f):
    try: f()
    except Exception as e: print("!!", name, type(e).__name__, str(e)[:500], flush=True)
def main():
    p = Phone(412, 860)
    p.shot("01-home"); p.js("document.querySelector('#s-home').scrollTop=420"); time.sleep(.4); p.shot("02-home-down")
    p.tap("[data-tab=library]"); p.shot("03-library")
    p.tap("#s-library [data-a='play:v5']", 0.25); p.shot("04-knob-grows"); time.sleep(1.6); p.shot("05-remote")
    print("taps", p.js("return document.querySelector('#count').textContent"))
    x, y = p.at("#dial"); r = p.js("return document.querySelector('#dial').clientWidth") * .42
    p.move([(x + r * math.cos(a), y + r * math.sin(a)) for a in [i * .12 for i in range(0, 26)]]); p.shot("06-remote-ring"); p.lift(); time.sleep(.8)
    x, y = p.at("#rtime"); p.move([(x - 60, y), (x, y), (x + 90, y)]); p.shot("07-remote-bar"); p.lift(); time.sleep(.6)
    p.tap("#b-sub"); p.shot("08-subtitles"); p.tap("[data-a='subs:Malayalam']", 1.2); p.shot("09-remote-malayalam")
    x, y = p.at("#dial .up"); p.move([(x, y)]); time.sleep(.3); p.lift(); time.sleep(.2); p.shot("10-volume")
    p.tap("#b-more"); p.shot("11-more"); p.tap("#scrim", .5) if False else p.js("document.querySelector('#scrim').click()"); time.sleep(.4)
    p.tap("[data-a=close]"); p.shot("12-library-strip")
    p.tap("[data-tab=live]"); p.shot("13-live"); p.tap("#s-live [data-a='play:k2']", 1.6); p.shot("14-live-playing"); p.tap("#knob"); p.shot("15-remote-live")
    p.tap("[data-a=close]"); p.tap("[data-tab=browser]"); p.shot("16-browser"); p.tap("#s-browser [data-a='site:1']", 1.8); p.shot("17-browser-found")
    p.tap("[data-tab=library]"); p.tap("#s-library [data-a='play:v4']"); p.shot("18-resume"); p.tap("[data-a^='from:v4:2']", 2); p.shot("19-resumed")
    p.tap(".cb.stop"); p.shot("20-stopped"); p.tap("#knob"); p.shot("21-where"); p.tap("[data-a='tv:']", .8)
    p.tap("[data-a=series]"); p.shot("22-series"); p.tap("[data-a='ep:v3']", 1); p.shot("23-player")
    x, y = p.at("#ptime"); p.move([(x - 100, y), (x, y), (x + 40, y)]); p.shot("24-player-preview"); p.lift(); p.end()
def small():
    p = Phone(360, 640); p.shot("30-small-home"); p.tap("[data-tab=library]"); p.tap("#s-library [data-a='play:v5']", 1.8); p.shot("31-small-remote"); p.tap("[data-a=close]"); p.tap("[data-tab=home]"); p.tap("#gear"); p.shot("32-small-settings"); p.end()
def light():
    p = Phone(412, 780, dark=False); p.shot("40-light-home"); p.tap("[data-tab=live]"); p.shot("41-light-live"); p.tap("[data-tab=library]"); p.tap("#s-library [data-a='play:v6']", 1.8); p.shot("42-light-remote"); p.tap("[data-a=close]"); p.shot("43-light-library"); p.end()
def wide():
    p = Phone(1360, 900, touch=False); p.shot("50-wide"); p.js("document.querySelector('[data-a=\"resume:v2\"]').click()"); time.sleep(2); p.shot("51-wide-playing"); p.end()
MEASURE = """
const seen=[],small=[],ink=[]; const vis=(e)=>{const b=e.getBoundingClientRect();if(b.width<2||b.height<2||e.closest('[inert]')||b.bottom<=0||b.top>=innerHeight||b.right<=0||b.left>=innerWidth)return null;const s=getComputedStyle(e);return s.visibility==='hidden'||s.display==='none'?null:b};
for(const e of document.querySelectorAll('#app button,#app input,#app [role=slider]')){if(e.id==='labbtn')continue;const b=vis(e);if(!b)continue;const n=(e.getAttribute('aria-label')||e.placeholder||e.textContent).trim().slice(0,34);seen.push(n);const w=Math.round(b.width),h=Math.round(b.height);if((w<48||h<48)&&!e.matches('input'))small.push(n+' '+w+'x'+h)}
const L=(c)=>{const f=c.map(v=>{v/=255;return v<=.03928?v/12.92:((v+.055)/1.055)**2.4});return .2126*f[0]+.7152*f[1]+.0722*f[2]};const P=(s)=>{const m=s.match(/[\\d.]+/g).map(Number);return m.length<4?[...m,1]:m};
for(const e of document.querySelectorAll('#app *')){if(![...e.childNodes].some(n=>n.nodeType===3&&n.textContent.trim())||!vis(e)||e.closest('#labbtn,#hero,.pic,.shot,.page,#player'))continue;let p=e,bg=null,over=[];while(p&&!bg){const s=getComputedStyle(p);if(s.backgroundImage!=='none'&&p.matches('.pill,.chip,.metal')){bg='skip';break}const c=P(s.backgroundColor);if(c[3]>=1)bg=c;else if(c[3]>0)over.push(c);p=p.parentElement}if(bg==='skip'||!bg)continue;let b=bg.slice(0,3);for(const o of over.reverse())b=b.map((v,i)=>v*(1-o[3])+o[i]*o[3]);const f=P(getComputedStyle(e).color);const a=L(f.slice(0,3)),d=L(b),r=(Math.max(a,d)+.05)/(Math.min(a,d)+.05);if(r<4.5)ink.push(e.textContent.trim().slice(0,20)+' '+r.toFixed(2))}
return [seen.length,seen,small,[...new Set(ink)]]"""
def measure():
    for dark in (False,):
        p = Phone(412, 860, dark=dark)
        def m(n): r = p.js(MEASURE); print("  M", "dark" if dark else "light", n, "choices", r[0], "| small", r[2], "| faint", r[3], "|", r[1] if dark else "", flush=True)
        m("home"); p.tap("[data-tab=browser]"); m("browser start"); p.tap("#s-browser [data-a='site:1']", 1.6); m("page with video"); p.tap("[data-a=foundlist]"); m("found list"); p.js("document.querySelector('#scrim').click()"); time.sleep(.4)
        p.tap("[data-a=pagemenu]"); m("page menu"); p.js("document.querySelector('#scrim').click()"); time.sleep(.4)
        p.tap("[data-tab=live]"); m("live"); p.tap("[data-tab=library]"); m("videos"); p.tap("[data-a='pivot:Music']"); m("music"); p.tap("[data-a='pivot:Photos']"); m("photos"); p.tap("[data-a='pivot:Videos']"); p.tap("#s-library [data-a='play:v5']", 1.8); m("remote"); p.tap("#b-more"); m("remote more"); p.js("document.querySelector('#scrim').click()"); time.sleep(.4); p.tap("#b-sub"); m("subtitles"); p.js("document.querySelector('#scrim').click()"); time.sleep(.4); p.tap("[data-a=close]"); p.tap("#knob"); p.shot("70-light-more") if False else None; p.tap("#b-more"); p.shot("71-light-more"); p.tap("[data-a=here]", 1); m("player"); p.tap("[data-a=pclose]"); p.tap("[data-tab=home]"); p.tap("#gear"); m("settings"); p.end()
def first():
    p = Phone(412, 860); p.js("document.querySelector('#labbtn').click()"); time.sleep(.5); p.shot("63-tools"); p.js("document.querySelector('#scrim').click()"); time.sleep(.4)
    p.js("document.querySelector('#q').focus()"); time.sleep(.5); p.js("const q=document.querySelector('#q');q.value='r';q.dispatchEvent(new Event('input',{bubbles:true}))"); time.sleep(.3); p.shot("64-search")
    p.tap("[data-tab=library]"); p.tap("#s-library [data-a='play:v5']", 1.6); p.js("document.querySelector('#lab').innerHTML; const b=document.createElement('button');b.dataset.a='switch:lost';document.body.append(b);b.click()"); time.sleep(.8); p.shot("65-lost"); p.end()
    p = Phone(412, 860); p.tap("[data-tab=library]"); p.tap("[data-a='pivot:Music']"); p.shot("66-music"); p.tap("[data-a='pivot:Photos']"); p.shot("67-photos"); p.end()
def side():
    p = Phone(860, 400); p.shot("60-side-home"); p.js("document.querySelector('[data-a=\"resume:v2\"]').click()"); time.sleep(2); p.shot("61-side-remote"); p.tap("#b-more"); p.tap("[data-a=here]", 1); p.shot("62-side-player"); p.end()
for n, f in [("measure", measure), ("side", side), ("first", first)]: run(n, f)

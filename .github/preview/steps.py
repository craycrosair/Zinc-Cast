import math
def run(name, f):
    try: f()
    except Exception as e: print("!!", name, type(e).__name__, str(e)[:500], flush=True)
MEASURE = """
const seen=[],small=[],ink=[]; const vis=(e)=>{const b=e.getBoundingClientRect();if(b.width<2||b.height<2||e.closest('[inert]')||b.bottom<=0||b.top>=innerHeight||b.right<=0||b.left>=innerWidth)return null;const s=getComputedStyle(e);return s.visibility==='hidden'||s.display==='none'?null:b};
for(const e of document.querySelectorAll('#app button,#app input,#app .lift,#app [role=slider]')){if(e.id==='labbtn')continue;const b=vis(e);if(!b)continue;const n=(e.getAttribute('aria-label')||e.placeholder||e.textContent).trim().slice(0,34);seen.push(n);const w=Math.round(b.width),h=Math.round(b.height);if((w<48||h<48)&&!e.matches('input'))small.push(n+' '+w+'x'+h)}
const L=(c)=>{const f=c.map(v=>{v/=255;return v<=.03928?v/12.92:((v+.055)/1.055)**2.4});return .2126*f[0]+.7152*f[1]+.0722*f[2]};const P=(s)=>{const m=s.match(/[\\d.]+/g).map(Number);return m.length<4?[...m,1]:m};
for(const e of document.querySelectorAll('#app *')){if(![...e.childNodes].some(n=>n.nodeType===3&&n.textContent.trim())||!vis(e)||e.closest('#labbtn,#hero,.pic,.shot,.page,#player'))continue;let p=e,bg=null,over=[];while(p&&!bg){const s=getComputedStyle(p);if(s.backgroundImage!=='none'&&p.matches('.pill,.face,.split button,.feat,#remote,#sheet')){bg='skip';break}const c=P(s.backgroundColor);if(c[3]>=1)bg=c;else if(c[3]>0)over.push(c);p=p.parentElement}if(bg==='skip'||!bg)continue;let b=bg.slice(0,3);for(const o of over.reverse())b=b.map((v,i)=>v*(1-o[3])+o[i]*o[3]);const f=P(getComputedStyle(e).color);const a=L(f.slice(0,3)),d=L(b),r=(Math.max(a,d)+.05)/(Math.min(a,d)+.05);if(r<4.5)ink.push(e.textContent.trim().slice(0,20)+' '+r.toFixed(2))}
return [seen.length,seen,small,[...new Set(ink)]]"""

def menu(p, k, w=.7): p.tap("#trig", .6); p.tap(f"[data-go={k}]", w)
def flow():
    p = Phone(412, 860); p.shot("01-home"); p.js("document.querySelector('#s-home').scrollTop=300"); time.sleep(.3); p.shot("02-home-down"); p.tap("#trig", .8); p.shot("03-menu"); p.tap("[data-go=videos]"); p.js("document.querySelector('#s-videos').scrollTop=170"); time.sleep(.4); p.shot("04-videos")
    p.tap("#s-videos [data-a='play:v5']", 1.9); p.shot("05-remote"); print("taps", p.js("return document.querySelector('#count').textContent"))
    x, y = p.at("#dial"); r = p.js("return document.querySelector('#dial').clientWidth") * .4
    p.move([(x + r * math.cos(a), y + r * math.sin(a)) for a in [-.8 + i * .1 for i in range(0, 20)]]); p.shot("06-turn"); p.lift(); time.sleep(.7)
    z = lambda k, w=.6: p.tap(f"[data-z={k}]", w)
    z("tl"); p.shot("07-subtitles"); p.tap("[data-a='subs:Malayalam']", 1); z("up", .15); p.shot("08-volume"); z("bl"); p.shot("09-more"); p.js("document.querySelector('#scrim').click()"); time.sleep(.4); p.tap("[data-a=close]"); p.shot("10-bar")
    menu(p, "live"); p.shot("11-live"); p.tap("#s-live [data-a='play:k2']", 1.4); p.shot("12-live-on"); p.tap("[data-a=remote]", 1); p.shot("13-remote-live"); p.end()
def flow2():
    p = Phone(412, 860); x, y = p.at("#trig"); p.move([(x, y), (x - 60, y - 30), (x - 120, y - 75), (x - 150, y - 60)]); time.sleep(.5); p.shot("14-slide"); p.lift(); time.sleep(.6); p.shot("15-slid")
    menu(p, "browser"); p.shot("16-browser"); p.tap("#s-browser [data-a='site:1']", 1.8); p.shot("17-page"); p.tap("[data-a=foundlist]"); p.shot("18-found"); p.js("document.querySelector('#scrim').click()"); time.sleep(.4)
    menu(p, "videos"); p.tap("#s-videos [data-a='play:v4']"); p.shot("19-resume"); p.tap("[data-a^='from:v4:0']", 1.6); p.tap("[data-a=close]"); p.tap("[data-a=stop]"); p.shot("20-stopped"); p.tap(".cpill"); p.shot("21-where"); p.tap("[data-a='tv:']", .8); p.tap("[data-a=series]"); p.shot("22-series"); p.tap("[data-a='ep:v3']", 1); p.shot("23-player"); p.end()
def small():
    p = Phone(360, 640); p.shot("30-small-home"); p.tap("#trig"); p.shot("31-small-menu"); p.tap("[data-go=videos]"); p.shot("32-small-videos"); p.tap("#s-videos [data-a='play:v5']", 1.8); p.shot("33-small-remote"); p.tap("[data-a=close]"); menu(p, "browser"); p.tap("#s-browser [data-a='site:1']", 1.8); p.shot("34-small-page"); p.end()
def light():
    p = Phone(412, 780); p.js("document.querySelector('[data-a=\"go:settings\"]').click()"); time.sleep(.5); p.shot("40-settings"); p.tap("[data-a='theme:light']"); p.tap("[data-a='go:home']"); p.shot("41-light-home"); p.tap("#trig"); p.shot("42-light-menu"); p.tap("[data-go=videos]"); p.tap("#s-videos [data-a='play:v6']", 1.8); p.shot("43-light-remote"); p.end()
def wide():
    p = Phone(1360, 900, touch=False); p.js("document.querySelector('[data-a=\"resume:v2\"]').click()"); time.sleep(2); p.shot("50-wide"); p.end()
def side():
    p = Phone(860, 400); p.shot("60-side-home"); p.js("document.querySelector('[data-a=\"resume:v2\"]').click()"); time.sleep(2); p.shot("61-side-remote"); p.end()
def others():
    p = Phone(412, 860); menu(p, "music"); p.tap("[data-a='song:m1']"); p.shot("70-music"); menu(p, "home"); p.shot("73-home-song"); p.tap("[data-a=songpause]"); p.shot("74-paused"); menu(p, "music"); p.shot("75-resume-song"); menu(p, "photos"); p.shot("71-photos"); p.tap("#trig"); p.tap("[data-go=home]"); p.tap("#s-home .field"); p.shot("72-search"); p.end()
def measure(light):
    p = Phone(412, 860)
    if light: p.js("document.querySelector('[data-a=\"go:settings\"]').click()"); p.tap("[data-a='theme:light']"); p.tap("[data-a='go:home']")
    def m(n): r = p.js(MEASURE); print("  M", "light" if light else "dark", n, r[0], "| small", r[2], "| faint", r[3], flush=True)
    m("home"); p.tap("#trig"); m("menu"); p.tap("[data-go=browser]"); m("browser"); p.tap("#s-browser [data-a='site:1']", 1.6); m("page"); p.tap("[data-a=foundlist]"); m("found"); p.js("document.querySelector('#scrim').click()"); time.sleep(.4)
    for k in ("live", "videos", "music", "photos"): menu(p, k); m(k)
    menu(p, "videos"); p.tap("#s-videos [data-a='play:v5']", 1.8); m("remote"); p.js("document.querySelector('#b-more').click()"); time.sleep(.5); m("more"); p.js("document.querySelector('#scrim').click()"); time.sleep(.4); p.tap("[data-a=close]"); m("bar"); p.end()
def many():
    p = Phone(412, 860); p.js("document.querySelector('[data-a=\"play:v4\"]').click()"); time.sleep(.6); p.tap("[data-a^='from:v4:2']", 1.8); p.tap("[data-z=tr]"); p.shot("80-four-sounds"); p.js("document.querySelector('#scrim').click()"); time.sleep(.5)
    p.tap("[data-z=tl]"); p.shot("81-many-subs"); p.js("document.querySelector('#sheet').scrollTop=420"); time.sleep(.3); p.shot("82-many-subs-down"); p.js("document.querySelector('#sheet').scrollTop=0;const q=document.querySelector('#tf');q.value='eng';q.dispatchEvent(new Event('input',{bubbles:true}))"); time.sleep(.3); p.shot("83-find")
    print("  M many", p.js(MEASURE)[2:], flush=True); p.tap("[data-a='subs:English, signs']", 1); p.shot("84-picked"); p.end()
import threading as _t
jobs = [("many", many), ("small", small), ("others", others)]
for i in range(0, len(jobs), 3):
    ts = [_t.Thread(target=run, args=j) for j in jobs[i:i+3]]; [t.start() for t in ts]; [t.join() for t in ts]

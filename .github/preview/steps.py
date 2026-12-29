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
for n, f in [("main", main), ("small", small), ("light", light), ("wide", wide)]: run(n, f)

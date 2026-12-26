#!/usr/bin/env python3
"""The assistant's tools without a server, on an Android emulator, driven through the screen: code run apart (the real
WebView), an outside service signed in to with the browser, the phone's calendars, a mini-app brought from a file, a
conversation continued from a message, a PDF of the library as a thumbnail, then attached to a message; swiping between
the pictures and videos of the vault, several of them chosen and deleted.

  tools/e2e/tools.py --sdk ~/android-sdk --apk airanis.apk [--out captures/] [--port 5582]

The model and the service are stand-ins on this machine (outside.py). Needs what run.py needs.
"""
import argparse, json, os, re, subprocess, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import outside, run
from run import Phone, first_launch, settings, back_to_chat


def share(p, text):
    """A text given by another app: it waits in the message field."""
    p.sh("am start -a android.intent.action.SEND -t text/plain -p " + run.PKG + " --es android.intent.extra.TEXT $'" + text.replace("\n", "\\n") + "'"); p.tap("^New chat$"); time.sleep(1)


def ask(p, want, wait=40):
    p.tap("^Send$"); p.find(want, wait=wait)


def code(p):
    share(p, 'how many km?\n<document name="runs.csv">\nday,km\nMon,5\nTue,7.5\n</document>')
    ask(p, "network closed undefined undefined.*12\\.5"); p.find("^Runs$|Runs"); p.shot("code")
    share(p, "endless"); ask(p, "stopped after 10 seconds", wait=60); p.shot("code-stopped")


def tools_tab(p): settings(p); p.tap("^Tools$")


def service(p, port):
    tools_tab(p); p.tap("^Add a service$", scroll=True); p.shot("services"); p.tap("^Another service, by its address$"); p.shot("service-warning"); p.tap("^Continue$")
    p.tap(cls="EditText"); p.type(f"http://127.0.0.1:{port}/mcp"); p.tap("^OK$")
    first = p.find("You can go back to the app|^No thanks$", wait=60)       # Chrome's own question, the first time
    if first["text"] == "No thanks": p.tap("^No thanks$")
    p.find("You can go back to the app", wait=30); p.shot("service-browser")
    end = time.time() + 20                                              # connected while the browser is still in front
    while not outside.Garden.state["renewed"] and not outside.Garden.state["token"] and time.time() < end: time.sleep(.5)
    p.sh(f"am start -n $(cmd package resolve-activity --brief {run.PKG} | tail -1)"); time.sleep(2)
    if not any(p.match(n, "The garden", None) for n in p.nodes()):
        back_to_chat(p); tools_tab(p)
    p.find("^The garden$", scroll=True); p.find("Connected, 1 tool", scroll=True); p.shot("service"); back_to_chat(p)
    p.tap(cls="EditText"); p.type("water the garden"); ask(p, "Told: Watered for nobody"); p.shot("service-used")
    assert outside.Garden.state["calls"], "the service was not called"


def calendar(p):
    sync = "caller_is_syncadapter=true&account_name=sam@example.org&account_type=LOCAL"
    at = int(time.time() * 1000)
    p.adb("root", check=False); time.sleep(3); p.adb("wait-for-device")
    p.sh(f"content insert --uri 'content://com.android.calendar/calendars?{sync}' --bind account_name:s:sam@example.org --bind account_type:s:LOCAL "
         "--bind name:s:Work --bind calendar_displayName:s:Work --bind calendar_access_level:i:700 --bind ownerAccount:s:sam@example.org --bind visible:i:1 --bind sync_events:i:1")
    cal = re.search(r"_id=(\d+)", p.sh("content query --uri content://com.android.calendar/calendars --projection _id"))[1]
    p.sh(f"content insert --uri content://com.android.calendar/events --bind calendar_id:i:{cal} --bind title:s:Dentist --bind dtstart:l:{at + 60000} --bind dtend:l:{at + 1860000} --bind eventTimezone:s:UTC")
    tools_tab(p); p.tap("^Show the phone.s calendars$", scroll=True); p.tap("^Allow$"); p.tap("^Work$", scroll=True); p.shot("calendar-chosen"); back_to_chat(p)
    menu(p, "^Unfold Data$|^Data$", "^Calendar$"); p.find("^Dentist$", wait=15); p.shot("calendar")
    p.sh("input keyevent 4"); time.sleep(1); back_to_chat(p)


def menu(p, *steps):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", [n for n in p.nodes() if n["content-desc"] == "Back" and n["clickable"] == "true"][0]["bounds"]))
    p.sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}"); time.sleep(1)
    for s in steps: p.tap(s, scroll=True)


def mini_app(p):
    app = {"id": "day", "label": "My day", "config": {"blocks": [{"title": "To do", "tool": "tasks.tasks_list"}, {"title": "Events", "tool": "calendar.calendar_list"}],
           "actions": [{"label": "Add a task", "tool": "tasks.task_add", "quiet": True, "fields": [{"param": "title", "label": "What"}]}]}}
    (p.out / "my-day.json").write_text(json.dumps(app))
    p.sh("mkdir -p /sdcard/Download"); p.adb("push", str(p.out / "my-day.json"), "/sdcard/Download/my-day.json")
    p.sh("content call --uri content://media --method scan_file --arg /sdcard/Download/my-day.json", check=False)
    menu(p, "^Mini-apps$"); p.shot("grid"); p.tap("^Import a mini-app$"); time.sleep(2)
    if not any(p.match(n, "^my-day.json$", None) for n in p.nodes()):
        p.tap("Show roots"); p.tap("^Downloads$")
    p.tap("^my-day.json$"); p.find("tasks.tasks_list, calendar.calendar_list"); p.shot("mini-app-asks"); p.tap("^Import$")
    p.tap("^My day$"); p.find("^Dentist$"); p.tap("^Add a task$"); p.tap(cls="EditText"); p.type("Paint the fence"); p.tap("^OK$")
    p.find("^Paint the fence$"); p.shot("mini-app"); p.sh("input keyevent 4"); time.sleep(1)


def branch(p):
    p.sh(f"am force-stop {run.PKG}"); p.open(); p.tap(cls="EditText"); p.type("first question"); ask(p, "answer \\d+")
    time.sleep(2.5)       # the keyboard opens and closes: things move
    n = p.find("answer \\d+"); x1, y1, x2, y2 = map(int, re.findall(r"\d+", n["bounds"]))
    x = max(x1, 200) + 30      # not at the very edge: the system keeps that for its own gestures
    p.sh(f"input swipe {x} {(y1 + y2) // 2} {x} {(y1 + y2) // 2} 900"); p.tap("Continue in a new conversation")
    p.find("^From .*first question"); p.shot("branch"); p.tap("^From .*first question"); time.sleep(1)
    assert not any(p.match(x, "^From .*first", None) for x in p.nodes()), "still in the new conversation"


def library(p):
    """A PDF that is all red under its text: its thumbnail is the page itself."""
    text = b"BT /F1 30 Tf 20 700 Td (" + b"Orchard plan with apples and pears, " * 8 + b") Tj ET"
    draw = b"1 0 0 rg 0 0 600 800 re f 0 g " + text
    parts = [b"<</Type/Catalog/Pages 2 0 R>>", b"<</Type/Pages/Kids[3 0 R]/Count 1>>",
             b"<</Type/Page/Parent 2 0 R/MediaBox[0 0 600 800]/Contents 4 0 R/Resources<</Font<</F1 5 0 R>>>>>>",
             b"<</Length %d>>stream\n%s\nendstream" % (len(draw), draw), b"<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>"]
    data, at = b"%PDF-1.4\n", []
    for i, x in enumerate(parts, 1): at.append(len(data)); data += b"%d 0 obj%s endobj\n" % (i, x)
    start = len(data)
    data += b"xref\n0 6\n0000000000 65535 f \n" + b"".join(b"%010d 00000 n \n" % x for x in at) + b"trailer<</Size 6/Root 1 0 R>>\nstartxref\n%d\n%%%%EOF" % start
    (p.out / "orchard.pdf").write_bytes(data)
    p.sh("mkdir -p /sdcard/Download"); p.adb("push", str(p.out / "orchard.pdf"), "/sdcard/Download/orchard.pdf")
    p.sh("content call --uri content://media --method scan_file --arg /sdcard/Download/orchard.pdf", check=False)
    menu(p, "^Library$"); p.tap("^Add documents$"); time.sleep(2)
    if not any(p.match(n, "^orchard.pdf$", None) for n in p.nodes()): p.tap("Show roots"); p.tap("^Downloads$")
    p.tap("^orchard.pdf$"); n = p.find("^orchard.pdf$", wait=20); time.sleep(4); p.shot("library")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n["bounds"]))
    raw = p.adb("exec-out", "screencap"); w = int.from_bytes(raw[:4], "little"); h = int.from_bytes(raw[4:8], "little"); body = raw[len(raw) - w * h * 4:]
    i = ((y1 - 60) * w + x1 + 60) * 4                    # in the tile, above the name
    assert body[i] > 200 and body[i + 1] < 60, f"no thumbnail of the page: {tuple(body[i:i + 3])}"
    p.sh("input keyevent 4"); time.sleep(1); back_to_chat(p)
    p.tap("^Add$"); p.shot("attach-menu"); p.tap("^From the library$"); p.tap("^orchard.pdf"); p.tap(r"^Attach \(1\)$")
    p.find("orchard.pdf", wait=15); p.shot("attached"); p.tap(cls="EditText"); p.type("what is this"); ask(p, "answer \\d+")
    assert "Orchard plan with apples" in json.dumps(outside.Model.asked), "the document did not reach the model"


def swipe(p, left):
    w, h = map(int, re.search(r"(\d+)x(\d+)", p.sh("wm size")).groups())
    x0, x1 = (w * 8 // 10, w * 2 // 10) if left else (w * 2 // 10, w * 8 // 10)
    p.sh(f"input swipe {x0} {h // 2} {x1} {h // 2} 200"); time.sleep(1.2)


def viewer(p):
    """The PDF read in the app; then the vault (no captures there: the screen refuses them)."""
    back_to_chat(p); menu(p, "^Library$"); p.tap("^orchard.pdf$"); time.sleep(3); p.shot("viewer-pdf")
    raw = p.adb("exec-out", "screencap"); w = int.from_bytes(raw[:4], "little"); h = int.from_bytes(raw[4:8], "little"); body = raw[len(raw) - w * h * 4:]
    i = (h // 3 * w + w // 2) * 4
    assert body[i] > 200 and body[i + 1] < 60, f"the page is not drawn: {tuple(body[i:i + 3])}"
    p.sh("input keyevent 4"); time.sleep(1)
    for name, source in (("one.png", "color=red:s=640x480"), ("clip.mp4", "testsrc=s=320x240:r=15"), ("two.png", "color=blue:s=640x480")):
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", source, *(["-t", "20", "-pix_fmt", "yuv420p"] if name.endswith("mp4") else ["-frames:v", "1"]), str(p.out / name)], check=True)
        p.adb("push", str(p.out / name), f"/sdcard/Download/{name}"); p.sh(f"content call --uri content://media --method scan_file --arg /sdcard/Download/{name}", check=False)
    p.tap("^Vault$"); p.tap("^Create the vault$|^Create"); time.sleep(1)
    fields = [n for n in p.nodes() if "EditText" in n["class"]]
    for n in fields[:2]:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n["bounds"])); p.sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}"); p.type("abcd1234")
    p.tap("^OK$"); p.tap("^I wrote it down$")
    vault_files(p)


def vault_files(p):
    for name in ("one.png", "clip.mp4", "two.png"):
        p.tap("^Add documents$"); time.sleep(2)
        if not any(p.match(n, f"^{name}$", None) for n in p.nodes()): p.tap("Show roots"); p.tap("^Downloads$")
        p.tap(f"^{name}$", scroll=True); p.find("^Change the code$", wait=20, scroll=True); p.find(f"^{name}$", wait=20)
    p.tap("^two.png$"); p.find("^1 / 3$"); swipe(p, True); p.find("^2 / 3$")          # latest first; the clip is in the middle
    p.find(cls="SeekBar"); swipe(p, True); p.find("^3 / 3$"); swipe(p, True); p.find("^3 / 3$"); swipe(p, False); p.find("^2 / 3$")
    p.sh("input keyevent 4"); time.sleep(1)
    p.tap("^clip.mp4$"); p.find(cls="SeekBar"); time.sleep(3)
    w, h = map(int, re.search(r"(\d+)x(\d+)", p.sh("wm size")).groups())
    p.sh(f"input tap {w // 2} {h // 2}"); time.sleep(1)                                  # paused by a touch, not closed
    p.find("^2 / 3$"); p.sh("input keyevent 4"); time.sleep(1)
    n = p.find("^one.png$"); x1, y1, x2, y2 = map(int, re.findall(r"\d+", n["bounds"])); x, y = (x1 + x2) // 2, (y1 + y2) // 2
    p.sh(f"input swipe {x} {y} {x} {y} 900"); p.find("^1 selected$"); p.tap("^clip.mp4$"); p.find("^2 selected$")
    p.tap("^Delete$"); p.find("^Delete 2 files"); p.tap("^DELETE$|^Delete$"); time.sleep(3)
    left = [n["text"] for n in p.nodes()]; assert "two.png" in left and "one.png" not in left and "clip.mp4" not in left, left


def main():
    a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    a.add_argument("--sdk", required=True); a.add_argument("--apk", required=True); a.add_argument("--out", default="e2e-tools"); a.add_argument("--port", type=int, default=5582)
    a.add_argument("--image", default="system-images;android-34;google_apis;x86_64"); a.add_argument("--attach", action="store_true"); a.add_argument("--keep", action="store_true")
    a.add_argument("--only", default="", help="some steps only: code,service,calendar,mini_app,branch,library,viewer (after library)")
    o = a.parse_args()
    p, failed = Phone(o.sdk, os.path.abspath(o.out), o.port, o.image, "airanis-e2e-tools"), []
    p.attach, p.keep = o.attach, o.keep
    model, garden = outside.serve(outside.Model), outside.serve(outside.Garden)

    def step(name, fn, *x):
        t = time.time()
        try: fn(*x); print(f"ok      {name} ({time.time() - t:.0f} s)", flush=True)
        except Exception as e: failed.append(name); print(f"FAILED  {name}: {type(e).__name__} {e}", flush=True); return False
        return True
    try:
        if step("emulator", p.start) and step("install", lambda: p.adb("install", o.apk, timeout=180)):
            p.adb("reverse", f"tcp:{garden.server_port}", f"tcp:{garden.server_port}")
            p.sh("echo 'chrome --disable-fre --no-default-browser-check --no-first-run' > /data/local/tmp/chrome-command-line; am set-debug-app --persistent com.android.chrome", check=False)
            if step("first launch, without a server", first_launch, p, model.server_port):
                steps = {"code": (code, p), "service": (service, p, garden.server_port), "calendar": (calendar, p), "mini_app": (mini_app, p), "branch": (branch, p), "library": (library, p), "viewer": (viewer, p)}
                for name, (fn, *x) in steps.items():
                    if (not o.only or name in o.only.split(",")) and not step(name, fn, *x):
                        p.sh(f"am force-stop {run.PKG}"); p.open()
        step("no crash", lambda: [(_ for _ in ()).throw(AssertionError(c)) for c in p.crashes()[:1]])
    finally:
        try: (p.out / "logcat.txt").write_bytes(p.adb("logcat", "-d", timeout=30, check=False))
        except Exception: pass
        (p.out / "requests.json").write_text(json.dumps(outside.Model.asked, indent=1, ensure_ascii=False)); p.stop()
    print("FAILED: " + ", ".join(failed) if failed else "All good."); sys.exit(bool(failed))


if __name__ == "__main__": main()

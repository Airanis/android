#!/usr/bin/env python3
"""The app attached to a chat, in the emulator's real WebView (unit tests have none): it shows, a box ticked reveals its
explanation and is still ticked after a restart.

  tools/e2e/page.py --sdk ~/android-sdk --apk debug.apk --page checklist.html [--out captures/]

Needs a debug build (the page is put in the app's folder with run-as) and the emulator run.py made (its "airanis-e2e").
The page: harness/airanis_harness/builtin/checklist_page.py, with an item "Bridge" explained by "One arch".
"""
import argparse, hashlib, importlib.util, json, os, pathlib, subprocess, sys, time

here = pathlib.Path(__file__).resolve().parent
a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
for n in ("--sdk", "--apk", "--page"): a.add_argument(n, required=True)
a.add_argument("--package", default="org.airanis.app")
a.add_argument("--image", default="system-images;android-34;google_apis;x86_64")
a.add_argument("--port", type=int, default=5584)
a.add_argument("--out", default="e2e-page")
o = a.parse_args()
spec = importlib.util.spec_from_file_location("e2e_run", here / "run.py")
run = importlib.util.module_from_spec(spec); spec.loader.exec_module(run)

p = run.Phone(o.sdk, o.out, o.port, o.image)
guest = hashlib.sha256(b"guest").hexdigest()[:16]
page = {"id": "walk", "title": "Walk", "type": "html", "conversation": "", "createdAt": 1, "updatedAt": 1,
        "versions": [{"n": 1, "content": pathlib.Path(o.page).read_text(), "at": 1, "note": ""}]}


def show():
    p.sh(f"am force-stop {o.package}")
    p.sh(f"am start -n {o.package}/org.airanis.core.ui.ArtifactActivity --es artifact_id walk --ez artifact_app true")


try:
    p.start()
    p.adb("install", "-r", "-g", o.apk, timeout=180)
    p.adb("root"); time.sleep(3)                                # the screen is not exported: only root opens it directly
    local = p.out / "walk.json"; local.write_text(json.dumps(page))
    p.adb("push", str(local), "/data/local/tmp/walk.json"); p.sh("chmod 644 /data/local/tmp/walk.json")
    p.sh(f"run-as {o.package} sh -c 'mkdir -p files/artifact/{guest} && cp /data/local/tmp/walk.json files/artifact/{guest}/walk.json'")
    show(); p.find("Bridge", wait=40); p.shot("page")
    assert not any(p.match(n, "One arch", None) for n in p.nodes()), "explained before it is found"
    p.tap("Bridge"); p.find("One arch"); p.shot("ticked"); time.sleep(1)
    show(); p.find("One arch", wait=40); p.shot("restarted")
    log = p.sh("logcat -d -b crash", check=False)               # the tool that reads the screen may crash too: not the app
    (p.out / "crash.log").write_text(log)
    assert f"Process: {o.package}" not in log, log[-1500:]
    print("OK: the page shows, explains once ticked, and remembers")
except Exception as e:
    p.shot("failed"); print("FAILED:", e); sys.exit(1)
finally:
    p.stop()

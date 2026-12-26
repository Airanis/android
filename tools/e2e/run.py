#!/usr/bin/env python3
"""End-to-end test of a built APK on an Android emulator, driven through the screen like a person.

  tools/e2e/run.py --sdk ~/android-sdk --apk airanis.apk [--old previous.apk] [--out captures/]

It creates a throwaway emulator (x86_64 system image with ARM translation: Android 11 or later), starts a fake
OpenAI-compatible API on this machine that keeps every request it receives, then checks: the notice on first launch,
"Without a server", the API settings, a message whose e-mail address and phone number must not reach the API, the
answer with them put back, the "Sent to the API" sheet, and what is left after a restart,
the app in four other languages, and the camera shown to the assistant (its bar, its stop). With --old, the previous
version is installed and used first, then updated: chats and settings must still be there. No real key, no account.
Needs: Python 3, the SDK's emulator and platform-tools, access to /dev/kvm. A screenshot is taken at each step.
"""
import argparse, http.server, json, os, pathlib, re, struct, subprocess, sys, threading, time
import xml.etree.ElementTree as ET

PKG = "org.airanis.app"
MAIL, PHONE, KEY = "alice.martin@example.org", "0612345678", "sk-test-only"
SEEN = []                       # every request the fake API received: (path, headers, body)


class FakeApi(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def do_GET(self):
        SEEN.append((self.path, dict(self.headers), ""))
        self.reply("application/json", json.dumps({"data": [{"id": "fake-model"}]}))

    def do_POST(self):
        raw = self.rfile.read(int(self.headers.get("Content-Length", 0))).decode()
        SEEN.append((self.path, dict(self.headers), raw))
        users = [m["content"] for m in json.loads(raw)["messages"] if m["role"] == "user"]
        last = users[-1] if users and isinstance(users[-1], str) else ""
        chunks = ["RECEIVED ", last[-600:], " END"]
        self.reply("text/event-stream", "".join("data: " + json.dumps({"choices": [{"index": 0, "delta": {"content": x}}]}) + "\n\n"
                                                 for x in chunks) + "data: [DONE]\n\n")

    def reply(self, kind, text):
        data = text.encode()
        self.send_response(200); self.send_header("Content-Type", kind); self.send_header("Content-Length", str(len(data)))
        self.end_headers(); self.wfile.write(data)


class Phone:
    def __init__(self, sdk, out, port, image, name="airanis-e2e"):
        self.sdk, self.out, self.port, self.image, self.name = pathlib.Path(sdk), pathlib.Path(out), port, image, name
        self.attach = self.keep = False
        self.serial, self.n, self.proc = f"emulator-{port}", 0, None
        self.out.mkdir(parents=True, exist_ok=True)

    def adb(self, *a, timeout=60, check=True):
        r = subprocess.run([str(self.sdk / "platform-tools/adb"), "-s", self.serial, *a], capture_output=True, timeout=timeout)
        if check and r.returncode: raise RuntimeError(f"adb {a[0]}: {(r.stderr or r.stdout).decode(errors='replace')[-300:]}")
        return r.stdout

    def sh(self, cmd, **k): return self.adb("shell", cmd, **k).decode(errors="replace")

    def start(self):
        if self.attach: self.sh(f"pm uninstall {PKG}; logcat -c", check=False); return
        env = dict(os.environ, ANDROID_SDK_ROOT=str(self.sdk), ANDROID_HOME=str(self.sdk))
        subprocess.run([str(self.sdk / "cmdline-tools/latest/bin/avdmanager"), "create", "avd", "-f", "-n", self.name, "-k", self.image,
                        "-d", "pixel_5"], input=b"no\n", env=env, check=True, capture_output=True)
        log = open(self.out / "emulator.log", "w")
        self.proc = subprocess.Popen([str(self.sdk / "emulator/emulator"), "-avd", self.name, "-port", str(self.port), "-no-window",
            "-no-audio", "-no-boot-anim", "-no-snapshot", "-wipe-data", "-gpu", "swiftshader_indirect", "-memory", "3072", "-cores", "4",
            "-no-metrics", "-tcpdump", str(self.out / "network.pcap")], stdout=log, stderr=log, env=env, start_new_session=True)
        end = time.time() + 240
        while time.time() < end:
            if self.proc.poll() is not None: raise RuntimeError("the emulator stopped: see emulator.log")
            try:
                if self.sh("getprop sys.boot_completed", timeout=10).strip() == "1": break
            except (RuntimeError, subprocess.TimeoutExpired): pass
            time.sleep(2)
        else: raise RuntimeError("the emulator did not start in 4 minutes")
        for s in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"): self.sh(f"settings put global {s} 0")
        self.sh("settings put secure show_ime_with_hard_keyboard 0; input keyevent 82")

    def stop(self):
        if self.proc and self.proc.poll() is None and not self.keep:
            try: self.adb("emu", "kill", timeout=15, check=False); self.proc.wait(30)
            except subprocess.TimeoutExpired: self.proc.terminate()

    def shot(self, name):
        self.n += 1
        (self.out / f"{self.n:02d}-{name}.png").write_bytes(self.adb("exec-out", "screencap", "-p"))

    def nodes(self):
        for _ in range(4):
            self.sh("rm -f /sdcard/e2e.xml; uiautomator dump /sdcard/e2e.xml", timeout=40, check=False)
            raw = self.adb("exec-out", "cat", "/sdcard/e2e.xml", check=False)
            try: return [e.attrib for e in ET.fromstring(raw).iter("node")]
            except ET.ParseError: time.sleep(1)
        raise RuntimeError("the screen could not be read")

    @staticmethod
    def match(n, want, cls):
        return (cls is None or n["class"].endswith(cls)) and (want is None or any(re.search(want, n[k], re.I | re.S) for k in ("text", "content-desc")))

    def find(self, want=None, cls=None, wait=20, scroll=False):
        end = time.time() + wait
        while True:
            nodes = self.nodes()
            hit = [n for n in nodes if self.match(n, want, cls)]
            if hit: return hit[0]
            if time.time() > end:
                self.shot("missing")
                raise AssertionError(f"not on the screen: {want or cls}; seen: " + " | ".join(n["text"] or n["content-desc"] for n in nodes if n["text"] or n["content-desc"])[:700])
            if scroll: self.sh("input swipe 540 1700 540 900 300")
            time.sleep(.5)

    def tap(self, *a, **k):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", self.find(*a, **k)["bounds"]))
        self.sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}"); time.sleep(.6)

    def type(self, text): self.sh("input text '" + text.replace(" ", "%s") + "'"); time.sleep(.4)

    def open(self):
        self.sh(f"monkey -p {PKG} -c android.intent.category.LAUNCHER 1"); time.sleep(2)

    def crashes(self):
        return [l for l in self.sh("logcat -d -b crash", check=False).splitlines() if PKG in l or "FATAL" in l]


def first_launch(p, api, old=False):
    p.open()
    if not old or any(p.match(n, "Before you start", None) for n in p.nodes()):     # 0.2.2 could lose the notice
        p.find("Before you start"); p.shot("notice"); p.tap("^I understand$")
    doors = any(p.match(n, "^With my API key$", None) for n in p.nodes())          # since 0.5.0
    if doors:
        p.shot("doors"); p.tap("^With my API key$"); p.tap("^Other$")
        p.tap("api\\.example\\.org", cls="EditText"); p.type(f"http://10.0.2.2:{api}/v1")
        p.tap("^API key$", cls="EditText"); p.type(KEY); p.shot("api-key")
        p.tap("^Check and continue$", scroll=True); p.find("^Message$", cls="EditText", wait=30)
    else: p.tap("^Without a server$", cls="TextView", scroll=True); p.shot("without-server"); p.tap("^Continue$")
    time.sleep(2); p.shot("chat")
    if any(n["package"].endswith("permissioncontroller") for n in p.nodes()):
        assert old, "a permission is asked at the first launch"
        p.tap("^Don.t allow$")
    if doors: return
    settings(p); model_tab(p)
    p.tap("^API address$", scroll=True); p.tap(cls="EditText"); p.type(f"http://10.0.2.2:{api}/v1"); p.tap("^OK$")
    p.tap("^API key$", scroll=True); p.tap(cls="EditText"); p.type(KEY); p.tap("^OK$")
    p.find("fake-model|Automatic|10\\.0\\.2\\.2", scroll=True); p.shot("settings")
    back_to_chat(p)


def languages(p):
    """Android 13 and later: the app in another language than the phone, and back."""
    try:
        for tag, word in (("de", "Nachricht"), ("es", "Mensaje"), ("it", "Messaggio"), ("fr", "Message")):
            p.sh(f"cmd locale set-app-locales {PKG} --user 0 --locales {tag}; am force-stop {PKG}"); p.open()
            p.find(f"^{word}$", cls="EditText"); p.shot(f"language-{tag}")
    finally: p.sh(f"cmd locale set-app-locales {PKG} --user 0 --locales en; am force-stop {PKG}"); p.open()
    p.find("^Message$", cls="EditText")


def camera(p):
    """The camera shown to the assistant: on after a choice, said on the screen, off at once with Stop."""
    used = lambda: PKG in p.sh("dumpsys media.camera").split("Active Camera Clients:")[-1].split("Allowed user")[0]
    p.sh(f"pm grant {PKG} android.permission.CAMERA; pm grant {PKG} android.permission.RECORD_AUDIO")
    p.sh(f"am start -n {PKG}/org.airanis.core.ui.AssistantActivity"); p.tap("^Show the camera or the screen$"); p.shot("camera-choice")
    assert not used(), "the camera is on before anything is chosen"
    p.tap("^Camera$", cls="Button"); p.find("The assistant sees your camera"); time.sleep(4); p.shot("camera-on")
    assert used(), "the camera is not on"
    p.tap("^Stop$"); time.sleep(2); p.shot("camera-off")
    assert not used(), "the camera is still on after Stop"
    assert not any(p.match(n, "The assistant sees your camera", None) for n in p.nodes()), "the bar is still there"
    p.sh(f"am force-stop {PKG}"); p.open(); p.find("^Message$", cls="EditText")


def settings(p):
    bounds = [n for n in p.nodes() if n["content-desc"] == "Back" and n["clickable"] == "true"]
    assert bounds, "no menu button"
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", bounds[0]["bounds"]))
    p.sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}"); time.sleep(.8)
    p.tap("^Settings$")


def model_tab(p):
    """Since 0.3.0 what answers (phone, server, API) has its own tab in Settings."""
    if any(p.match(n, "^Model$", None) for n in p.nodes()) and any(p.match(n, "^General$", None) for n in p.nodes()): p.tap("^Model$")


def light_theme(p):
    """Settings, then the chat behind it, take the light theme at once."""
    if any(p.match(n, "^Settings$", None) for n in p.nodes()): p.tap("^Settings$")      # the drawer is already open
    else: settings(p)
    p.tap("^Theme$", scroll=True); p.tap("^Light$"); p.find("^Theme$", scroll=True); time.sleep(1); p.shot("light-settings")
    back_to_chat(p); time.sleep(1); p.shot("light-chat")


def back_to_chat(p):
    for _ in range(4):
        if any(p.match(n, "^Message$", "EditText") for n in p.nodes()): return
        p.sh("input keyevent 4"); time.sleep(.8)
    p.find("^Message$", cls="EditText")


def send(p, text):
    before = len([1 for s in SEEN if "completions" in s[0]])
    p.tap(cls="EditText"); p.type(text); p.tap("^Send$")
    p.find("RECEIVED.*END", wait=40)
    posts = [s for s in SEEN if "completions" in s[0]]
    assert len(posts) > before, "nothing reached the API"
    return posts[before:]


def check_anonymized(p, posts):
    raw = "\n".join(b for _, _, b in posts)
    for secret in (MAIL, "alice.martin", PHONE): assert secret not in raw, f"the API received {secret}"
    assert re.search(r"EMAIL_\d", raw), "no e-mail token in the request"
    assert any(h.get("Authorization") == f"Bearer {KEY}" for _, h, _ in posts), "the key did not reach the API"
    p.find("RECEIVED.*" + re.escape(MAIL)); p.shot("answer-restored")


def check_sheet(p):
    p.sh("input keyevent 4") if any("inputmethod" in n["package"] for n in p.nodes()) else None
    p.tap("^Sent to the API$"); p.find("Your message, as the API read it"); p.find("EMAIL_"); p.shot("sent-sheet")
    p.sh("input keyevent 4"); time.sleep(.6)


def names(p, source):
    """The name finder (GLiNER): downloaded from the settings like a person ("download"), or a folder put on the phone."""
    if source == "download":
        settings(p); model_tab(p); p.tap("^Name finder", scroll=True); p.find("^Ready: names", wait=600); p.shot("name-finder"); back_to_chat(p)
    else:
        folder = f"/sdcard/Android/data/{PKG}/files/phone-ner"
        p.adb("root"); time.sleep(3); p.adb("wait-for-device"); p.sh(f"mkdir -p {folder}")
        for f in ("model.onnx", "model.onnx.data", "tokenizer.json"): p.adb("push", os.path.join(source, f), f"{folder}/{f}", timeout=300)
        p.sh(f"touch {folder}/.complete"); settings(p); model_tab(p); p.find("^Ready: names", scroll=True); p.shot("name-finder"); back_to_chat(p)
    before = len(SEEN)
    p.tap(cls="EditText"); p.type("Je suis Bastien Kermadec et ma soeur Helene habite a Quimper"); p.tap("^Send$")
    p.find("RECEIVED.*Bastien Kermadec.*END", wait=120); p.shot("names-restored")
    raw = "\n".join(b for path, _, b in SEEN[before:] if "completions" in path)
    assert "soeur" in raw, "the message did not reach the API"
    for w in ("Bastien", "Kermadec", "Helene", "Quimper"): assert w not in raw.split('"role": "user"')[-1].split('"role":"user"')[-1], f"the API received the name {w}"


def restart(p):
    p.sh(f"am force-stop {PKG}"); p.open(); time.sleep(1)
    p.find("^Message$", cls="EditText")
    assert not any(p.match(n, "Before you start|^Your server$", None) for n in p.nodes()), "the app started from scratch"


def check_kept(p, word):
    hit = lambda: any(p.match(n, word, None) for n in p.nodes())
    if not hit():
        b = [n for n in p.nodes() if n["content-desc"] == "Back" and n["clickable"] == "true"][0]
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", b["bounds"])); p.sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}"); time.sleep(1)
        if not hit(): p.tap("^Unfold Recent$")
    p.find(word, wait=10); p.shot("kept"); back_to_chat(p)


def asked(pcap):
    """What the emulator sends to ports 53 and 443. Not the answers: a Google certificate lists the names of its collectors."""
    end, at, out = "<" if pcap[:4] in (b"\xd4\xc3\xb2\xa1", b"\x4d\x3c\xb2\xa1") else ">", 24, []
    while at + 16 <= len(pcap):
        size = struct.unpack(end + "I", pcap[at + 8:at + 12])[0]
        ip = pcap[at + 30:at + 16 + size]; at += 16 + size                  # after the Ethernet header
        if len(ip) < 40: continue
        four = ip[0] >> 4 == 4
        data = ip[(ip[0] & 15) * 4 if four else 40:]
        if (ip[9] if four else ip[6]) in (6, 17) and data[2:4] in (b"\x00\x35", b"\x01\xbb"): out.append(data)
    return b"\n".join(out)


def check_network(p):
    """Names asked on the network (DNS and TLS, whole emulator): none of a known collector. network.pcap has it all."""
    raw = re.sub(rb"[\x00-\x1f]", b".", asked((p.out / "network.pcap").read_bytes()))
    assert len(raw) > 1000, "nothing was recorded"
    bad = set(re.findall(rb"(?i)events\.data\.microsoft|app-measurement|crashlytics|google-analytics|sentry\.io|appcenter\.ms", raw))
    assert not bad, f"telemetry on the network: {bad}"


def main():
    a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    a.add_argument("--sdk", required=True); a.add_argument("--apk", required=True); a.add_argument("--old")
    a.add_argument("--out", default="e2e-out"); a.add_argument("--port", type=int, default=5580)
    a.add_argument("--image", default="system-images;android-34;google_apis;x86_64")
    a.add_argument("--names", help="also test the name finder: \"download\" (300 MB), or a folder with the model's files")
    a.add_argument("--attach", action="store_true", help="use the emulator already running on --port (no network check)")
    a.add_argument("--keep", action="store_true", help="leave the emulator running at the end")
    o = a.parse_args()
    if not os.access("/dev/kvm", os.R_OK | os.W_OK): sys.exit("no access to /dev/kvm: the emulator would be far too slow")
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakeApi); threading.Thread(target=server.serve_forever, daemon=True).start()
    api = server.server_address[1]
    p, failed = Phone(o.sdk, os.path.abspath(o.out), o.port, o.image), []
    p.attach, p.keep = o.attach, o.keep

    def step(name, fn, *x):
        t = time.time()
        try: r = fn(*x); print(f"ok      {name} ({time.time() - t:.0f} s)", flush=True); return r
        except Exception as e: failed.append(name); print(f"FAILED  {name}: {e}", flush=True); raise

    text = f"Bonjour ecris a {MAIL} ou au {PHONE}"
    try:
        step("emulator", p.start)
        if o.old:
            step("previous version: install", lambda: p.adb("install", o.old, timeout=180))
            step("previous version: first launch", first_launch, p, api, True)
            step("previous version: message", send, p, "avant mise a jour")
            step("update over it", lambda: p.adb("install", "-r", o.apk, timeout=180))
            step("chats and settings kept by the update", lambda: (restart(p), check_kept(p, "avant mise a jour")))
            p.adb("uninstall", PKG)
        step("install", lambda: p.adb("install", o.apk, timeout=180))
        step("first launch, without a server", first_launch, p, api)
        posts = step("message sent and answered", send, p, text)
        step("e-mail and phone number hidden from the API", check_anonymized, p, posts)
        step("sheet « Sent to the API »", check_sheet, p)
        if o.names: step("names hidden from the API", names, p, o.names)
        step("restart: everything kept", lambda: (restart(p), check_kept(p, "Bonjour ecris")))
        step("light theme", light_theme, p)
        step("German, Spanish, Italian, French", languages, p)
        step("camera shown to the assistant", camera, p)
        if not o.attach: step("no known telemetry on the network", check_network, p)
        step("no crash", lambda: [(_ for _ in ()).throw(AssertionError(c)) for c in p.crashes()[:1]])
    except Exception: pass
    finally:
        try: (p.out / "logcat.txt").write_bytes(p.adb("logcat", "-d", timeout=30, check=False))
        except Exception: pass
        (p.out / "requests.json").write_text(json.dumps([{"path": s[0], "body": s[2]} for s in SEEN], indent=1, ensure_ascii=False))
        p.stop(); server.shutdown()
    print("FAILED: " + ", ".join(failed) if failed else "All good."); sys.exit(bool(failed))


if __name__ == "__main__": main()

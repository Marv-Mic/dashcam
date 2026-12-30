"""Puts a finished bundle on Google Play's internal test. Usage: play.py <package> <bundle.aab>, token in PLAY_TOKEN."""
import json, os, sys, urllib.error, urllib.request

package, bundle = sys.argv[1:3]
BASE = "https://androidpublisher.googleapis.com"
APP = f"/androidpublisher/v3/applications/{package}/edits"


def call(method, path, body=None, kind="application/json"):
    data = json.dumps(body).encode() if isinstance(body, dict) else body
    ask = urllib.request.Request(BASE + path, data=data, method=method, headers={
        "Authorization": "Bearer " + os.environ["PLAY_TOKEN"], "Content-Type": kind})
    with urllib.request.urlopen(ask, timeout=300) as answer:
        return json.loads(answer.read() or b"{}")


def release(status):
    edit = call("POST", APP, {})["id"]
    with open(bundle, "rb") as f:
        code = call("POST", f"/upload{APP}/{edit}/bundles?uploadType=media", f.read(), "application/octet-stream")["versionCode"]
    call("PUT", f"{APP}/{edit}/tracks/internal",
         {"track": "internal", "releases": [{"status": status, "versionCodes": [str(code)]}]})
    call("POST", f"{APP}/{edit}:commit", {})
    return code


try:
    try:
        print(f"Build {release('completed')} is on Google Play's internal test.")
    except urllib.error.HTTPError as e:
        why = e.read().decode()
        if "draft app" not in why:
            raise SystemExit(f"::error::Google Play said {e.code}: {why}")
        # Until Google has reviewed the app once, it only takes drafts from outside the console.
        print(f"::warning::Build {release('draft')} is uploaded as a draft. Press publish in Play Console.")
except urllib.error.HTTPError as e:
    raise SystemExit(f"::error::Google Play said {e.code}: {e.read().decode()}")

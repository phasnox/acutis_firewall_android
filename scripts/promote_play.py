#!/usr/bin/env python3
"""Promote a version from the internal testing track to production.

Usage: PLAY_CONFIG_JSON='<service account json>' python3 scripts/promote_play.py <version_code>

The release notes come from fastlane/metadata/android/en-US/changelogs/<version_code>.txt
when that file exists. The production release is set to completed, i.e. a 100% rollout.
"""

import json
import os
import sys

import google.auth.transport.requests as transport
import requests
from google.oauth2 import service_account

PACKAGE = "com.acutis.firewall"
SCOPE = "https://www.googleapis.com/auth/androidpublisher"
API = f"https://androidpublisher.googleapis.com/androidpublisher/v3/applications/{PACKAGE}/edits"
NOTES_DIR = "fastlane/metadata/android/en-US/changelogs"


def call(session, method, url, **kwargs):
    response = session.request(method, url, timeout=60, **kwargs)
    if not response.ok:
        sys.exit(f"{method} {url} failed with {response.status_code}: {response.text}")
    return response.json() if response.content else {}


def main() -> int:
    if len(sys.argv) != 2:
        sys.exit("usage: promote_play.py <version_code>")
    version_code = sys.argv[1].strip()
    config = os.environ.get("PLAY_CONFIG_JSON")
    if not config:
        sys.exit("PLAY_CONFIG_JSON is not set")

    notes_path = os.path.join(NOTES_DIR, f"{version_code}.txt")
    notes = open(notes_path, encoding="utf-8").read().strip() if os.path.exists(notes_path) else ""
    if len(notes) > 500:
        sys.exit(f"{notes_path} is {len(notes)} characters; Play allows 500")

    credentials = service_account.Credentials.from_service_account_info(
        json.loads(config), scopes=[SCOPE]
    )
    credentials.refresh(transport.Request())
    session = requests.Session()
    session.headers["Authorization"] = f"Bearer {credentials.token}"

    edit_id = call(session, "POST", API)["id"]
    internal = call(session, "GET", f"{API}/{edit_id}/tracks/internal")
    internal_codes = [c for r in internal.get("releases", []) for c in r.get("versionCodes", [])]
    if version_code not in internal_codes:
        sys.exit(f"version code {version_code} is not on the internal track (found {internal_codes})")

    release = {"versionCodes": [version_code], "status": "completed"}
    if notes:
        release["releaseNotes"] = [{"language": "en-US", "text": notes}]
    track = call(
        session,
        "PUT",
        f"{API}/{edit_id}/tracks/production",
        json={"track": "production", "releases": [release]},
    )
    call(session, "POST", f"{API}/{edit_id}:commit")
    print(json.dumps(track, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())

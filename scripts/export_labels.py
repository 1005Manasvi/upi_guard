"""Downloads reviewers' decisions as training labels for the fraud model.

  python scripts/export_labels.py --admin-email admin@upiguard.local --admin-password ... --out labels.json
  cd fraud-service && python -m training.retrain --labels ../labels.json

Uses only the Python standard library. The file holds amounts, counts and account ages, no names or UPI IDs.
"""
import argparse
import json
import sys
import urllib.error
import urllib.request

sys.stdout.reconfigure(encoding="utf-8")


def call(base, method, path, body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(base + path, method=method, headers=headers,
                                 data=json.dumps(body).encode() if body is not None else None)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.status, json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e:
        return e.code, None


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--api", default="http://127.0.0.1:3000/api")
    ap.add_argument("--admin-email", required=True)
    ap.add_argument("--admin-password", required=True)
    ap.add_argument("--out", default="labels.json")
    args = ap.parse_args()
    base = args.api.rstrip("/")

    status, body = call(base, "POST", "/auth/login", {"email": args.admin_email, "password": args.admin_password})
    if status != 200:
        sys.exit(f"Admin login failed ({status}).")
    status, export = call(base, "GET", "/admin/training-labels", token=body["accessToken"])
    if status != 200:
        sys.exit(f"Export failed ({status}).")
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(export, f, indent=2)
    print(f"Saved {export['labels']} labels ({export['fraud']} fraud, {export['legit']} cleared) to {args.out}; "
          f"{export['skippedNoFeatures']} older payments had no stored features.")


if __name__ == "__main__":
    main()

python find_repo_bug.py
#!/usr/bin/env python3
import requests
import base64
import getpass
import os
import sys

REPO_OWNER = "amirhosinhosini101"
REPO_NAME = "jshwkd"
BRANCH = "master"
OUT_DIR = "found_files"

NAME_PATTERNS = [
    "MessageObject.java",
    "MessagesController.java",
    "ChatMessageCell.java",
    "ChatActivity.java",
]

CONTENT_PATTERNS = [
    "DELETED",
    "getUser(",
    "getChat(",
    "PeerChannel",
    "from_id",
]

def main():
    token = getpass.getpass("GitHub token (پنهان تایپ میشه): ").strip()
    if not token:
        print("[-] توکن وارد نشد.")
        sys.exit(1)

    headers = {
        "Authorization": f"Bearer {token}",
        "Accept": "application/vnd.github.v3+json",
    }

    print("[*] در حال دریافت کل ساختار ریپازیتوری...")
    tree_url = f"https://api.github.com/repos/{REPO_OWNER}/{REPO_NAME}/git/trees/{BRANCH}?recursive=1"
    resp = requests.get(tree_url, headers=headers)
    if resp.status_code != 200:
        print(f"[-] خطا در دریافت درخت ریپازیتوری: {resp.status_code} - {resp.text}")
        sys.exit(1)

    tree = resp.json().get("tree", [])
    java_files = [item["path"] for item in tree if item["type"] == "blob" and item["path"].endswith(".java")]
    print(f"[+] تعداد فایل‌های .java پیدا شده در مخزن: {len(java_files)}")

    matched = set()

    # مرحله ۱: تطبیق بر اساس اسم فایل
    print("\n=== تطبیق بر اساس اسم فایل ===")
    for path in java_files:
        fname = path.split("/")[-1]
        if fname in NAME_PATTERNS:
            print(f"  اسم‌مچ: {path}")
            matched.add(path)

    # مرحله ۲: تطبیق بر اساس محتوا (دانلود و چک تک‌تک فایل‌ها)
    print("\n=== در حال بررسی محتوای فایل‌ها (ممکنه طول بکشه) ===")
    os.makedirs(OUT_DIR, exist_ok=True)

    for i, path in enumerate(java_files, 1):
        print(f"  [{i}/{len(java_files)}] بررسی: {path}", end="\r")
        content_url = f"https://api.github.com/repos/{REPO_OWNER}/{REPO_NAME}/contents/{path}?ref={BRANCH}"
        r = requests.get(content_url, headers=headers)
        if r.status_code != 200:
            continue
        data = r.json()
        if data.get("encoding") != "base64":
            continue
        try:
            text = base64.b64decode(data["content"]).decode("utf-8", errors="ignore")
        except Exception:
            continue

        if any(pattern in text for pattern in CONTENT_PATTERNS):
            matched.add(path)

    print("\n\n=== دانلود فایل‌های نهایی ===")
    for path in sorted(matched):
        content_url = f"https://api.github.com/repos/{REPO_OWNER}/{REPO_NAME}/contents/{path}?ref={BRANCH}"
        r = requests.get(content_url, headers=headers)
        if r.status_code != 200:
            print(f"  [-] نشد دانلود بشه: {path}")
            continue
        data = r.json()
        content = base64.b64decode(data["content"])
        local_name = path.replace("/", "__")
        local_path = os.path.join(OUT_DIR, local_name)
        with open(local_path, "wb") as f:
            f.write(content)
        print(f"  ذخیره شد: {local_path}  (مسیر اصلی: {path})")

    print(f"\n[+] تمام. {len(matched)} فایل در پوشه ./{OUT_DIR} ذخیره شد.")

if __name__ == "__main__":
    main()

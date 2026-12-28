# -*- coding: utf-8 -*-
"""BLOOD - VYRO-compatible Minecraft content discovery and publisher.

VYRO integration:
  handle_message(text) -> str
  __VYRO_SCHEDULE_TICK__() -> None

The script creates config.json and state.json on first run.
Supported discovery source: Modrinth API (Minecraft Java projects).
RSS feeds are supported for link-only video/content announcements.
Publishing: Telegram Bot API and Rubika Bot API v3 (text + source link).
No credentials are embedded in this source. Automatic publishing is OFF by default.
"""
import json
import logging
import re
import time
import hashlib
import xml.etree.ElementTree as ET
from pathlib import Path
from datetime import datetime, timezone
from urllib.parse import urlparse
import requests

ROOT = Path(__file__).resolve().parent
CONFIG_PATH = ROOT / "config.json"
STATE_PATH = ROOT / "state.json"
LOG_PATH = ROOT / "blood.log"
logging.basicConfig(filename=str(LOG_PATH), level=logging.INFO,
                    format="%(asctime)s %(levelname)s %(message)s")
LOG = logging.getLogger("BLOOD")
SESSION = requests.Session()
SESSION.headers.update({"User-Agent": "BLOOD-VYRO/2.0"})
MODRINTH = "https://api.modrinth.com/v2"

DEFAULT_CONFIG = {
    "platform": "java",
    "content_type": "mod",
    "minecraft_version": "1.20.1",
    "loader": "fabric",
    "search_query": "",
    "sort": "downloads",
    "result_limit": 20,
    "telegram": {"enabled": False, "bot_token": "", "chat_id": ""},
    "rubika": {"enabled": False, "bot_token": "", "chat_id": ""},
    "rss_feeds": [],
    "post_template": "🧱 {title}\n\n{description}\n\nنسخه: {versions}\nلودر: {loaders}\nدانلود: {url}\n\n#Minecraft #BLOOD",
    "video_template": "🎬 {title}\n{url}\n#Minecraft",
    "auto_publish": False,
    "min_hours_between_posts": 8,
    "max_posts_per_day": 3,
    "publish_days": ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"],
    "publish_hours": [],
    "timezone": "local"
}
DEFAULT_STATE = {
    "seen": [], "pending": {}, "history": [],
    "last_post": 0, "day": "", "daily_count": 0,
    "last_scheduler_minute": ""
}


def load_json(path, default):
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
        return value if isinstance(value, dict) else default.copy()
    except (OSError, ValueError):
        return default.copy()


def atomic_save(path, value):
    temp = path.with_suffix(path.suffix + ".tmp")
    temp.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")
    temp.replace(path)


if not CONFIG_PATH.exists():
    atomic_save(CONFIG_PATH, DEFAULT_CONFIG)
CFG = load_json(CONFIG_PATH, DEFAULT_CONFIG)
STATE = load_json(STATE_PATH, DEFAULT_STATE)
for key, value in DEFAULT_CONFIG.items():
    CFG.setdefault(key, value)
for key, value in DEFAULT_STATE.items():
    STATE.setdefault(key, value)


def save_state():
    atomic_save(STATE_PATH, STATE)


def save_config():
    atomic_save(CONFIG_PATH, CFG)


def http_json(method, url, **kwargs):
    kwargs.setdefault("timeout", 25)
    response = SESSION.request(method, url, **kwargs)
    response.raise_for_status()
    try:
        data = response.json()
    except ValueError:
        raise RuntimeError("پاسخ سرویس JSON معتبر نیست.")
    return data


def safe_https_url(value):
    parsed = urlparse(value or "")
    return parsed.scheme == "https" and bool(parsed.hostname)


def normalize_platform():
    value = str(CFG.get("platform", "java")).lower()
    return value if value in ("java", "bedrock", "both") else "java"


def modrinth_search():
    if normalize_platform() != "java":
        return [], "منبع جست‌وجوی فعلی فقط Minecraft Java را پوشش می‌دهد؛ برای Bedrock منبع تأییدشده‌ای تنظیم نشده است."
    kind = str(CFG.get("content_type", "mod")).lower()
    allowed = ("mod", "modpack", "resourcepack", "shader", "datapack")
    if kind not in allowed:
        return [], "نوع محتوا معتبر نیست. گزینه‌ها: " + ", ".join(allowed)
    facets = [[f"project_type:{kind}"]]
    version = str(CFG.get("minecraft_version", "")).strip()
    loader = str(CFG.get("loader", "any")).lower()
    if version:
        facets.append([f"versions:{version}"])
    valid_loaders = ("fabric", "forge", "neoforge", "quilt")
    if kind == "mod" and loader != "any":
        if loader not in valid_loaders:
            return [], "لودر معتبر نیست."
        facets.append([f"categories:{loader}"])
    sort = CFG.get("sort", "downloads")
    if sort not in ("relevance", "downloads", "follows", "newest", "updated"):
        sort = "downloads"
    limit = max(1, min(50, int(CFG.get("result_limit", 20))))
    data = http_json("GET", MODRINTH + "/search", params={
        "query": str(CFG.get("search_query", "")),
        "facets": json.dumps(facets),
        "index": sort,
        "limit": limit
    })
    return data.get("hits", []), None


def get_project_version(project_id):
    params = {}
    version = str(CFG.get("minecraft_version", "")).strip()
    loader = str(CFG.get("loader", "any")).lower()
    if version:
        params["game_versions"] = json.dumps([version])
    if loader != "any":
        params["loaders"] = json.dumps([loader])
    versions = http_json("GET", MODRINTH + "/project/" + project_id + "/version",
                         params=params)
    return versions[0] if versions else None


def make_project_candidate(hit):
    project_id = hit.get("project_id") or hit.get("id")
    if not project_id:
        return None
    version = get_project_version(project_id)
    if not version:
        return None
    files = version.get("files") or []
    primary = next((item for item in files if item.get("primary")), None)
    file_info = primary or (files[0] if files else None)
    if not file_info or not safe_https_url(file_info.get("url")):
        return None
    vals = {
        "id": project_id,
        "title": str(hit.get("title") or "Minecraft project")[:180],
        "description": str(hit.get("description") or "بدون توضیحات")[:700],
        "versions": ", ".join(version.get("game_versions") or []) or "نامشخص",
        "loaders": ", ".join(version.get("loaders") or []) or "نامشخص",
        "url": file_info["url"],
        "project_url": "https://modrinth.com/" + str(hit.get("project_type", "mod")) + "/" + project_id,
        "source": "Modrinth",
        "kind": "project"
    }
    vals["fingerprint"] = hashlib.sha256(
        (project_id + "|" + vals["url"]).encode("utf-8")
    ).hexdigest()
    return vals


def rss_candidates():
    found = []
    feeds = CFG.get("rss_feeds", [])
    if not isinstance(feeds, list):
        return found
    for feed_url in feeds[:20]:
        if not safe_https_url(feed_url):
            continue
        try:
            response = SESSION.get(feed_url, timeout=18)
            response.raise_for_status()
            root = ET.fromstring(response.content)
            entries = root.findall(".//item")
            if not entries:
                entries = root.findall(".//{http://www.w3.org/2005/Atom}entry")
            for entry in entries[:15]:
                title = (entry.findtext("title") or "Minecraft video").strip()
                link = (entry.findtext("link") or "").strip()
                if not link:
                    atom_link = entry.find("{http://www.w3.org/2005/Atom}link")
                    if atom_link is not None:
                        link = atom_link.attrib.get("href", "")
                if not safe_https_url(link):
                    continue
                fp = hashlib.sha256(link.encode("utf-8")).hexdigest()
                found.append({
                    "id": fp[:16], "fingerprint": fp, "title": title[:180],
                    "description": "محتوای تازه از خوراک RSS تنظیم‌شده.",
                    "versions": "—", "loaders": "—", "url": link,
                    "project_url": link, "source": "RSS", "kind": "video"
                })
        except Exception:
            LOG.exception("RSS feed failed: %s", feed_url)
    return found


def render_candidate(item):
    template_key = "video_template" if item.get("kind") == "video" else "post_template"
    template = CFG.get(template_key) or DEFAULT_CONFIG[template_key]
    try:
        return template.format(**item)
    except (KeyError, ValueError, IndexError):
        return item.get("title", "Minecraft") + "\n" + item.get("url", "")


def remember_seen(item):
    fp = item.get("fingerprint") or item.get("id")
    if fp not in STATE["seen"]:
        STATE["seen"].append(fp)
    STATE["seen"] = STATE["seen"][-5000:]


def discover_candidates(include_rss=True):
    candidates = []
    errors = []
    try:
        hits, error = modrinth_search()
        if error:
            errors.append(error)
        else:
            for hit in hits:
                try:
                    candidate = make_project_candidate(hit)
                    if candidate:
                        candidates.append(candidate)
                except Exception:
                    LOG.exception("Could not inspect Modrinth candidate")
    except Exception as exc:
        LOG.exception("Modrinth search failed")
        errors.append("Modrinth: " + str(exc))
    if include_rss:
        candidates.extend(rss_candidates())
    unique, output = set(), []
    for item in candidates:
        fp = item.get("fingerprint")
        if fp and fp not in unique and fp not in STATE["seen"]:
            unique.add(fp)
            output.append(item)
    return output, errors


def telegram_send(target, text):
    token = target.get("bot_token", "")
    chat_id = target.get("chat_id", "")
    if not token or not chat_id:
        return False, "تنظیمات مقصد تلگرام ناقص است."
    data = http_json("POST", f"https://api.telegram.org/bot{token}/sendMessage",
                     json={"chat_id": chat_id, "text": text,
                           "disable_web_page_preview": False})
    if not data.get("ok"):
        return False, str(data.get("description", "Telegram rejected the message"))
    return True, "Telegram: sent"


def rubika_send(target, text):
    token = target.get("bot_token", "")
    chat_id = target.get("chat_id", "")
    if not token or not chat_id:
        return False, "تنظیمات مقصد روبیکا ناقص است."
    data = http_json("POST", f"https://botapi.rubika.ir/v3/{token}/sendMessage",
                     json={"chat_id": chat_id, "text": text})
    if str(data.get("status", "")).upper() != "OK":
        return False, str(data.get("status_det") or "Rubika rejected the message")
    return True, "Rubika: sent"


def enabled_targets():
    targets = []
    for name in ("telegram", "rubika"):
        config = CFG.get(name, {})
        if isinstance(config, dict) and config.get("enabled"):
            targets.append((name, config))
    return targets


def publish_item(item, force=False):
    if not force and not CFG.get("auto_publish", False):
        return False, "انتشار خودکار خاموش است."
    if not can_publish_now(force=force):
        return False, "محدودیت زمان‌بندی یا سقف انتشار روزانه فعال است."
    targets = enabled_targets()
    if not targets:
        return False, "هیچ مقصد فعالی تنظیم نشده است."
    message = render_candidate(item)
    results = []
    success_count = 0
    for name, target in targets:
        try:
            ok, detail = telegram_send(target, message) if name == "telegram" else rubika_send(target, message)
            results.append(detail)
            success_count += int(ok)
        except Exception as exc:
            LOG.exception("%s publishing failed", name)
            results.append(name + ": " + str(exc))
    if success_count:
        STATE["last_post"] = time.time()
        STATE["daily_count"] = STATE.get("daily_count", 0) + 1
        remember_seen(item)
        record_history(item, "published" if success_count == len(targets) else "partial",
                       " | ".join(results))
        save_state()
        return True, "\n".join(results)
    record_history(item, "failed", " | ".join(results))
    save_state()
    return False, "\n".join(results)


def record_history(item, status, detail=""):
    STATE.setdefault("history", []).append({
        "title": item.get("title", ""),
        "url": item.get("url", ""),
        "source": item.get("source", ""),
        "kind": item.get("kind", ""),
        "status": status,
        "detail": detail,
        "time": datetime.now(timezone.utc).isoformat()
    })
    STATE["history"] = STATE["history"][-500:]


def can_publish_now(force=False):
    today = datetime.now().strftime("%Y-%m-%d")
    if STATE.get("day") != today:
        STATE["day"], STATE["daily_count"] = today, 0
    if STATE.get("daily_count", 0) >= int(CFG.get("max_posts_per_day", 3)):
        return False
    if force:
        return True
    days = CFG.get("publish_days", [])
    if days and datetime.now().strftime("%a") not in days:
        return False
    hours = CFG.get("publish_hours", [])
    if hours:
        current_hour = datetime.now().hour
        try:
            if current_hour not in [int(hour) for hour in hours]:
                return False
        except (ValueError, TypeError):
            return False
    minimum = max(0, int(CFG.get("min_hours_between_posts", 8)))
    return time.time() - float(STATE.get("last_post", 0)) >= minimum * 3600


def scan_and_queue():
    items, errors = discover_candidates(include_rss=True)
    for item in items:
        STATE.setdefault("pending", {})[item["id"]] = item
    if len(STATE["pending"]) > 200:
        STATE["pending"] = dict(list(STATE["pending"].items())[-200:])
    save_state()
    return items, errors


def preview(item):
    return "پیش‌نمایش (هنوز منتشر نشده):\n\n" + render_candidate(item) + "\n\nشناسه: " + item["id"]


def get_pending(item_id):
    item = STATE.get("pending", {}).get(item_id)
    if item:
        return item
    for candidate in STATE.get("pending", {}).values():
        if candidate.get("fingerprint", "").startswith(item_id):
            return candidate
    return None


def status_text():
    targets = [name for name, _ in enabled_targets()] or ["هیچ‌کدام"]
    return (
        "🩸 BLOOD — وضعیت\n"
        f"پلتفرم: {normalize_platform()}\n"
        f"نوع محتوا: {CFG.get('content_type')}\n"
        f"نسخه: {CFG.get('minecraft_version')}\n"
        f"لودر: {CFG.get('loader')}\n"
        f"مقصدها: {', '.join(targets)}\n"
        f"در صف بررسی: {len(STATE.get('pending', {}))}\n"
        f"انتشار امروز: {STATE.get('daily_count', 0)} / {CFG.get('max_posts_per_day', 3)}\n"
        f"تاریخچه: {len(STATE.get('history', []))}\n"
        f"انتشار خودکار: {'روشن' if CFG.get('auto_publish') else 'خاموش'}"
    )


def help_text():
    return (
        "🩸 ربات پست‌گزار BLOOD\n"
        "/status — وضعیت ربات\n"
        "/scan — جست‌وجوی محتوای تازه و افزودن به صف\n"
        "/queue — نمایش موارد منتظر تأیید\n"
        "/preview ID — پیش‌نمایش یک مورد\n"
        "/approve ID — تأیید و انتشار یک مورد\n"
        "/publish ID — انتشار فوری با رعایت سقف روزانه\n"
        "/history — آخرین انتشارها\n"
        "/videos — پیوندهای RSS\n"
        "/help — راهنما\n\n"
        "نکته: انتشار خودکار در تنظیمات اولیه خاموش است."
    )


def handle_message(text):
    raw = (text or "").strip()
    parts = raw.split()
    command = parts[0].lower() if parts else ""
    try:
        if command in ("/start", "/help", "شروع", "راهنما"):
            return help_text()
        if command in ("/status", "وضعیت"):
            return status_text()
        if command in ("/scan", "/search", "جستجو", "جست‌وجو"):
            items, errors = scan_and_queue()
            if not items:
                return "مورد تازه‌ای پیدا نشد." + (("\n" + "\n".join(errors)) if errors else "")
            lines = ["موارد تازه برای بررسی:"]
            for item in items[:10]:
                lines.append(f"- {item['title']} | شناسه: {item['id']} | منبع: {item['source']}")
            if errors:
                lines.extend(["خطاهای منبع:", *errors])
            lines.append("برای مشاهده متن از /preview ID و برای انتشار از /approve ID استفاده کن.")
            return "\n".join(lines)
        if command == "/queue":
            pending = list(STATE.get("pending", {}).values())
            if not pending:
                return "صف خالی است. /scan را اجرا کن."
            return "\n".join(
                f"{x.get('title')} | {x.get('source')} | ID: {x.get('id')}"
                for x in pending[:20]
            )
        if command in ("/preview", "/approve", "/publish"):
            if len(parts) < 2:
                return "شناسه محتوا را هم وارد کن."
            item = get_pending(parts[1])
            if not item:
                return "این شناسه در صف وجود ندارد؛ ابتدا /scan را اجرا کن."
            if command == "/preview":
                return preview(item)
            ok, detail = publish_item(item, force=True)
            if ok:
                STATE.get("pending", {}).pop(item["id"], None)
                save_state()
                return "انتشار انجام شد:\n" + detail
            return "انتشار انجام نشد:\n" + detail
        if command == "/history":
            rows = STATE.get("history", [])[-10:]
            if not rows:
                return "تاریخچه‌ای وجود ندارد."
            return "\n".join(
                f"{x.get('status')} — {x.get('title')} — {x.get('time','')}"
                for x in reversed(rows)
            )
        if command == "/videos":
            items = [x for x in rss_candidates() if x.get("kind") == "video"]
            return "\n\n".join(x["title"] + "\n" + x["url"] for x in items[:10]) if items else "موردی از RSS پیدا نشد."
        return "دستور ناشناخته است. /help را بفرست."
    except requests.RequestException as exc:
        LOG.exception("Network error")
        return "خطای ارتباط با سرویس: " + str(exc)
    except Exception as exc:
        LOG.exception("Command failed")
        return "خطای داخلی: " + str(exc)


def __VYRO_SCHEDULE_TICK__():
    """Called by VYRO scheduler; safe to call periodically."""
    try:
        minute = datetime.now().strftime("%Y-%m-%d %H:%M")
        if STATE.get("last_scheduler_minute") == minute:
            return
        STATE["last_scheduler_minute"] = minute
        if not CFG.get("auto_publish", False):
            save_state()
            return
        items, errors = scan_and_queue()
        if errors:
            LOG.warning("Discovery warnings: %s", errors)
        if not items or not can_publish_now():
            return
        item = items[0]
        ok, detail = publish_item(item, force=False)
        LOG.info("Scheduled publish: %s %s", ok, detail)
    except Exception:
        LOG.exception("Scheduled tick failed")


if __name__ == "__main__":
    print(help_text())

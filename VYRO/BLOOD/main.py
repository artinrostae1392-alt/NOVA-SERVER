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
import secrets
import mimetypes
import zipfile
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path
from datetime import datetime, timezone
from urllib.parse import urlparse
import requests
import threading

def choose_data_directory():
    """Choose a writable persistent directory; embedded hosts may expose / as read-only."""
    candidates = []
    try:
        candidates.append(Path(__file__).resolve().parent / "BLOOD_DATA")
    except NameError:
        pass
    try:
        candidates.append(Path.home() / ".blood")
    except Exception:
        pass
    try:
        candidates.append(Path.cwd() / "BLOOD_DATA")
    except Exception:
        pass
    candidates.append(Path(tempfile.gettempdir()) / "BLOOD_DATA")
    for folder in candidates:
        try:
            folder.mkdir(parents=True, exist_ok=True)
            probe = folder / ".write_test"
            probe.write_text("ok", encoding="utf-8")
            probe.unlink()
            return folder
        except (OSError, PermissionError):
            continue
    # Last-resort in-memory operation is not possible for persistent state;
    # use a temp directory and let the host report a clear error if it is unavailable.
    return Path(tempfile.gettempdir())


ROOT = choose_data_directory()
CONFIG_PATH = ROOT / "config.json"
STATE_PATH = ROOT / "state.json"
LOG_PATH = ROOT / "blood.log"
_handlers = [logging.StreamHandler()]
try:
    _handlers.insert(0, logging.FileHandler(str(LOG_PATH), encoding="utf-8"))
except OSError:
    pass
logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s", handlers=_handlers)
LOG = logging.getLogger("BLOOD")
SESSION = requests.Session()
_PUBLISHING_IDS = set()
_PUBLISHING_LOCK = threading.Lock()
SESSION.headers.update({"User-Agent": "BLOOD-VYRO/2.0"})
MODRINTH = "https://api.modrinth.com/v2"
RUNTIME_TOKEN = str(globals().get("BOT_TOKEN", "") or "")
RUNTIME_PLATFORM = str(globals().get("BOT_PLATFORM", "rubika") or "rubika").lower()

DEFAULT_CONFIG = {
    "platform": "java",
    "content_type": "mod",
    "minecraft_version": "1.20.1",
    "loader": "fabric",
    "search_query": "",
    "sort": "newest",
    "result_limit": 10,
    "telegram": {"enabled": False, "bot_token": "", "chat_id": ""},
    "rubika": {"enabled": False, "bot_token": "", "chat_id": ""},
    "rss_feeds": ["https://www.youtube.com/feeds/videos.xml?channel_id=UC1sELGmy5jp5fQUugmuYlXQ"],
    "bedrock_rss_feeds": ["https://mcpedl.com/feed/"],
    "post_template": "🧱 {title}\n\n{description}\n\nنسخه: {versions}\nلودر: {loaders}\nدانلود: {url}\n\n#Minecraft #BLOOD",
    "video_template": "🎬 {title}\n{url}\n#Minecraft",
    "auto_publish": False,
    "auto_video_enabled": True,
    "auto_mod_enabled": True,
    "attach_files": True,
    "max_download_mb": 80,
    "max_archive_entries": 2500,
    "min_hours_between_posts": 0,
    "max_posts_per_day": 48,
    "publish_days": ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"],
    "publish_hours": [],
    "timezone": "local"
}
DEFAULT_STATE = {
    "seen": [], "pending": {}, "history": [],
    "last_post": 0, "day": "", "daily_count": 0,
    "last_scheduler_minute": "", "channel_verified": False, "verify_code": "", "verify_expires": 0, "setup_step": "", "last_auto_cycle": 0, "video_caption": "", "mod_caption": "", "file_caption": "", "caption_review_id": "", "caption_review_approved": False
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
if not isinstance(CFG.get("rss_feeds"), list) or not CFG.get("rss_feeds"):
    CFG["rss_feeds"] = list(DEFAULT_CONFIG["rss_feeds"])
for key, value in DEFAULT_STATE.items():
    STATE.setdefault(key, value)
if not isinstance(CFG.get("bedrock_rss_feeds"), list) or not CFG.get("bedrock_rss_feeds"):
    CFG["bedrock_rss_feeds"] = list(DEFAULT_CONFIG["bedrock_rss_feeds"])

if RUNTIME_TOKEN:
    if "rubika" in RUNTIME_PLATFORM or "روبیکا" in RUNTIME_PLATFORM:
        CFG.setdefault("rubika", {}).update({"enabled": True, "bot_token": RUNTIME_TOKEN})
    elif "telegram" in RUNTIME_PLATFORM:
        CFG.setdefault("telegram", {}).update({"enabled": True, "bot_token": RUNTIME_TOKEN})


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


def download_project_file(item):
    """Download only from Modrinth's official CDN; never unpack or execute content."""
    parsed = urlparse(item.get("url", ""))
    if parsed.scheme != "https" or parsed.hostname not in ("cdn.modrinth.com", "modrinth.com"):
        raise RuntimeError("دامنه فایل دانلودی مجاز نیست.")
    max_bytes = max(1, min(500, int(CFG.get("max_download_mb", 80)))) * 1024 * 1024
    folder = ROOT / "downloads"
    folder.mkdir(exist_ok=True)
    name = Path(item.get("file_name") or "minecraft-content.jar").name
    name = re.sub(r"[^A-Za-z0-9._-]", "_", name)[:120] or "content.bin"
    target = folder / (item.get("fingerprint", "")[:16] + "_" + name)
    digest = hashlib.sha256()
    total = 0
    response = SESSION.get(item["url"], stream=True, timeout=40)
    response.raise_for_status()
    length = response.headers.get("Content-Length")
    if length and int(length) > max_bytes:
        raise RuntimeError("حجم فایل از سقف مجاز بیشتر است.")
    with target.open("wb") as stream:
        for chunk in response.iter_content(64 * 1024):
            if not chunk:
                continue
            total += len(chunk)
            if total > max_bytes:
                stream.close()
                target.unlink(missing_ok=True)
                raise RuntimeError("حجم فایل از سقف مجاز بیشتر است.")
            digest.update(chunk)
            stream.write(chunk)
    if total == 0:
        target.unlink(missing_ok=True)
        raise RuntimeError("فایل دانلودشده خالی است.")
    return target, digest.hexdigest()


def inspect_download(path):
    """Conservative static archive screening, not an antivirus verdict."""
    # The outer JAR is the expected mod package; inspect its archive contents.
    dangerous = (".exe", ".dll", ".bat", ".cmd", ".ps1", ".sh", ".msi",
                 ".scr", ".com", ".vbs", ".apk")
    max_entries = max(1, min(10000, int(CFG.get("max_archive_entries", 2500))))
    if not zipfile.is_zipfile(path):
        return False, "ساختار فایل ZIP/JAR قابل بررسی نیست؛ انتشار فایل متوقف شد."
    try:
        with zipfile.ZipFile(path, "r") as archive:
            entries = archive.infolist()
            if len(entries) > max_entries:
                return False, "تعداد فایل‌های داخل آرشیو غیرعادی و بیش از حد مجاز است."
            total_uncompressed = 0
            for entry in entries:
                normalized = entry.filename.replace("\\", "/")
                if normalized.startswith("/") or re.match(r"^[A-Za-z]:", normalized):
                    return False, "مسیر غیرمجاز داخل آرشیو شناسایی شد."
                if any(part == ".." for part in normalized.split("/")):
                    return False, "مسیر خروج از پوشه داخل آرشیو شناسایی شد."
                if normalized.lower().endswith(dangerous):
                    return False, "فایل اجرایی/اسکریپتی غیرمنتظره داخل آرشیو شناسایی شد."
                total_uncompressed += entry.file_size
                if total_uncompressed > 300 * 1024 * 1024:
                    return False, "حجم بازشده آرشیو بیش از سقف بررسی است."
                if entry.file_size > 5 * 1024 * 1024 and entry.compress_size == 0:
                    return False, "نسبت فشرده‌سازی مشکوک است."
                if entry.compress_size and entry.file_size / entry.compress_size > 200:
                    return False, "احتمال آرشیو فشرده‌سازی‌شده غیرعادی وجود دارد."
            bad = archive.testzip()
            if bad:
                return False, "خرابی CRC در یکی از فایل‌های آرشیو تشخیص داده شد."
    except (OSError, zipfile.BadZipFile, RuntimeError) as exc:
        return False, "آرشیو قابل بررسی نیست: " + str(exc)
    return True, "بررسی ساختار آرشیو موفق بود؛ این نتیجه تضمین پاک‌بودن از بدافزار نیست."


def download_project_image(item):
    url = str(item.get("image_url") or "")
    parsed = urlparse(url)
    if parsed.scheme != "https" or parsed.hostname not in ("cdn.modrinth.com", "images.modrinth.com"):
        return None
    response = SESSION.get(url, timeout=25)
    response.raise_for_status()
    content_type = response.headers.get("Content-Type", "").split(";")[0].lower()
    extensions = {"image/png": ".png", "image/jpeg": ".jpg", "image/webp": ".webp", "image/gif": ".gif"}
    if content_type not in extensions or len(response.content) > 10 * 1024 * 1024 or not response.content:
        return None
    folder = ROOT / "downloads"
    folder.mkdir(exist_ok=True)
    target = folder / (str(item.get("fingerprint", "image"))[:16] + extensions[content_type])
    target.write_bytes(response.content)
    return target


def telegram_send_photo(target, path, caption):
    token, chat_id = target.get("bot_token", ""), target.get("chat_id", "")
    if not token or not chat_id:
        return False, "تنظیمات مقصد تلگرام ناقص است."
    endpoint = f"https://api.telegram.org/bot{token}/sendPhoto"
    with path.open("rb") as stream:
        response = SESSION.post(endpoint, data={"chat_id": chat_id, "caption": caption[:900]},
            files={"photo": (path.name, stream, mimetypes.guess_type(path.name)[0] or "image/jpeg")}, timeout=60)
    response.raise_for_status()
    data = response.json()
    return bool(data.get("ok")), "Telegram: photo sent" if data.get("ok") else str(data.get("description", "Telegram rejected photo"))


def rubika_send_image(target, path, caption):
    chat_id = target.get("chat_id", "")
    if not chat_id:
        return False, "تنظیمات مقصد روبیکا ناقص است."
    try:
        file_id, upload_detail = rubika_upload_file(target, path, "Image")
        if not file_id:
            return False, "آپلود تصویر روبیکا ناموفق بود: " + upload_detail
        data = rubika_request(target, "sendImage", {
            "chat_id": chat_id,
            "file_id": file_id,
            "text": caption[:900]
        })
    except Exception as exc:
        return False, "خطای ارسال تصویر روبیکا: " + str(exc)
    if not isinstance(data, dict) or str(data.get("status", "")).upper() != "OK":
        return False, "روبیکا تصویر را نپذیرفت؛ پاسخ API: " + rubika_error_detail(data)
    return True, "Rubika: image sent"


def telegram_send_document(target, path, caption):
    token, chat_id = target.get("bot_token", ""), target.get("chat_id", "")
    if not token or not chat_id:
        return False, "تنظیمات مقصد تلگرام ناقص است."
    endpoint = f"https://api.telegram.org/bot{token}/sendDocument"
    with path.open("rb") as stream:
        response = SESSION.post(endpoint,
            data={"chat_id": chat_id, "caption": caption[:900]},
            files={"document": (path.name, stream,
                    mimetypes.guess_type(path.name)[0] or "application/octet-stream")},
            timeout=90)
    response.raise_for_status()
    data = response.json()
    return (bool(data.get("ok")), "Telegram: document sent" if data.get("ok")
            else str(data.get("description", "Telegram rejected document")))


def normalize_platform():
    value = str(CFG.get("platform", "java")).strip().lower()
    aliases = {
        "جاوا": "java", "minecraft java": "java",
        "بدراک": "bedrock", "minecraft bedrock": "bedrock",
        "هر دو": "both", "هر دو پلتفرم": "both", "java + bedrock": "both"
    }
    value = aliases.get(value, value)
    return value if value in ("java", "bedrock", "both") else "java"


def set_platform(value):
    value = str(value or "").strip().lower()
    aliases = {
        "جاوا": "java", "java": "java",
        "بدراک": "bedrock", "bedrock": "bedrock",
        "هر دو": "both", "هر دو پلتفرم": "both", "both": "both",
        "java + bedrock": "both", "java/bedrock": "both"
    }
    selected = aliases.get(value, value)
    if selected not in ("java", "bedrock", "both"):
        return False
    CFG["platform"] = selected
    save_config()
    return True


def modrinth_search(query=None):
    # Modrinth supplies Java projects. In "both" mode keep Java results
    # and let the Bedrock RSS source contribute its own results separately.
    if normalize_platform() == "bedrock":
        return [], None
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
        "query": str(query if query is not None else CFG.get("search_query", "")).strip(),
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
    title = str(hit.get("title") or "Minecraft project")[:180]
    # Skip technical dependencies and libraries in the general mod feed.
    if re.search(r"\b(api|library|libraries|core|framework|dependency|dependencies)\b", title, re.I):
        return None
    vals = {
        "id": project_id,
        "title": title,
        "description": str(hit.get("description") or "")[:700],
        "description_fa": "",
        "image_url": str(hit.get("icon_url") or ""),
        "versions": ", ".join(version.get("game_versions") or []) or "نامشخص",
        "loaders": ", ".join(version.get("loaders") or []) or "نامشخص",
        "url": file_info["url"],
        "project_url": "https://modrinth.com/" + str(hit.get("project_type", "mod")) + "/" + project_id,
        "source": "Modrinth",
        "kind": "project",
        "file_name": str(file_info.get("filename") or (project_id + ".jar"))[:180]
    }
    vals["fingerprint"] = hashlib.sha256(
        (project_id + "|" + vals["url"]).encode("utf-8")
    ).hexdigest()
    return vals


def is_safe_minecraft_post(title, description=""):
    text_value = (str(title or "") + " " + str(description or "")).lower()
    blocked_terms = (
        "weapon", "weapons", "firearm", "firearms", "gun", "guns", "rifle",
        "pistol", "shotgun", "grenade", "explosive", "explosives", "bomb",
        "knife", "knives", "sword", "swords", "realistic combat"
    )
    return not any(term in text_value for term in blocked_terms)


def rss_candidates(feed_key="rss_feeds", content_kind="video"):
    found = []
    feeds = CFG.get(feed_key, [])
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
                description = (entry.findtext("description") or "").strip()
                if not is_safe_minecraft_post(title, description):
                    continue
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
                    "versions": "Bedrock" if content_kind == "bedrock" else "—",
                    "loaders": "Bedrock" if content_kind == "bedrock" else "—",
                    "url": link, "project_url": link,
                    "source": "Bedrock RSS" if content_kind == "bedrock" else "RSS",
                    "kind": content_kind
                })
        except Exception:
            LOG.exception("RSS feed failed: %s", feed_url)
    return found


def translate_description_fa(text_value):
    text_value = re.sub(r"<[^>]+>", " ", str(text_value or "")).strip()
    if not text_value:
        return "توضیحات سازنده برای این محتوا ثبت نشده است."
    try:
        response = SESSION.get(
            "https://api.mymemory.translated.net/get",
            params={"q": text_value[:900], "langpair": "en|fa"},
            timeout=12
        )
        response.raise_for_status()
        translated = response.json().get("responseData", {}).get("translatedText", "")
        translated = re.sub(r"<[^>]+>", "", str(translated)).strip()
        if translated and "MYMEMORY WARNING" not in translated.upper():
            return translated[:1200]
    except Exception:
        LOG.exception("Persian description translation failed")
    return "ترجمهٔ فارسی توضیحات در حال حاضر در دسترس نیست."


def render_candidate(item):
    if item.get("kind") == "project" and not item.get("description_fa"):
        item["description_fa"] = translate_description_fa(item.get("description", ""))
    values = dict(item)
    values.update({
        "description": item.get("description_fa") or item.get("description") or "توضیحات این مود ثبت نشده است.",
        "title": item.get("title", "Minecraft"),
        "versions": item.get("versions", "نامشخص"),
        "loaders": item.get("loaders", "نامشخص"),
        "project_url": item.get("project_url", ""),
        "source": item.get("source", "Modrinth"),
        "url": item.get("url", "")
    })
    if item.get("caption_override") is not None:
        return str(item.get("caption_override") or "").strip()
    if item.get("kind") == "project":
        template = STATE.get("mod_caption") or CFG.get("post_template", DEFAULT_CONFIG["post_template"])
    else:
        template = STATE.get("video_caption") or CFG.get("video_template", DEFAULT_CONFIG["video_template"])
    try:
        return template.format(**values).strip()
    except (KeyError, ValueError, IndexError):
        LOG.exception("Invalid custom caption template")
        return str(values["title"])


def render_file_caption(item):
    description = item.get("description_fa") or item.get("description") or "توضیحات سازنده برای این مود ثبت نشده است."
    description = re.sub(r"<[^>]+>", " ", str(description)).strip()
    values = {
        "title": item.get("title", "Minecraft"),
        "description": description[:900],
        "versions": item.get("versions", "نامشخص"),
        "loaders": item.get("loaders", "نامشخص"),
        "file_name": item.get("file_name", "mod.jar"),
        "project_url": item.get("project_url", ""),
        "source": item.get("source", "Modrinth")
    }
    template = STATE.get("file_caption") or (
        "📦 دانلود فایل مود\\n"
        "🧩 {title}\\n\\n"
        "📝 توضیحات: {description}\\n\\n"
        "🎮 نسخه سازگار: {versions}\\n"
        "⚙️ لودر: {loaders}\\n"
        "⬇️ فایل همین پیام را دریافت کن."
    )
    try:
        return template.format(**values).strip()
    except (KeyError, ValueError, IndexError):
        LOG.exception("Invalid custom file caption template")
        return "📦 دانلود فایل مود: " + values["title"]


def remember_seen(item):
    fp = item.get("fingerprint") or item.get("id")
    if fp not in STATE["seen"]:
        STATE["seen"].append(fp)
    STATE["seen"] = STATE["seen"][-5000:]


def discover_candidates(include_rss=True):
    candidates = []
    errors = []
    try:
        if normalize_platform() in ("java", "both"):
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
    platform = normalize_platform()
    if include_rss:
        if platform in ("java", "both"):
            candidates.extend(rss_candidates("rss_feeds", "video"))
        if platform in ("bedrock", "both"):
            candidates.extend(rss_candidates("bedrock_rss_feeds", "bedrock"))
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


def rubika_request(target, method, payload):
    token = target.get("bot_token", "")
    if not token:
        raise RuntimeError("توکن روبیکا تنظیم نشده است.")
    return http_json("POST", f"https://botapi.rubika.ir/v3/{token}/{method}", json=payload)


MAIN_KEYPAD = {
    "rows": [
        {"buttons": [{"button_text": "🔎 جست‌وجو", "id": "blood_scan", "type": "Simple"}, {"button_text": "📋 صف انتشار", "id": "blood_queue", "type": "Simple"}]},
        {"buttons": [{"button_text": "🎬 ویدئوها", "id": "blood_videos", "type": "Simple"}, {"button_text": "🧱 بدراک", "id": "blood_bedrock", "type": "Simple"}]},
        {"buttons": [{"button_text": "📊 وضعیت", "id": "blood_status", "type": "Simple"}, {"button_text": "⚙️ تنظیمات و راهنما", "id": "blood_settings", "type": "Simple"}]},
        {"buttons": [{"button_text": "🚀 ارسال همین الان", "id": "blood_post_now", "type": "Simple"}, {"button_text": "⏭️ پست بعدی", "id": "blood_next", "type": "Simple"}]},
        {"buttons": [{"button_text": "🎮 Java", "id": "blood_java", "type": "Simple"}, {"button_text": "🟩 Bedrock", "id": "blood_bedrock_platform", "type": "Simple"}, {"button_text": "🔀 هر دو", "id": "blood_both", "type": "Simple"}]}
    ],
    "resize_keyboard": True,
    "on_time_keyboard": False
}
BUTTON_COMMANDS = {
    "🔎 جست‌وجوی مود": "/scan", "🔎 جست‌وجو": "/scan", "جست‌وجو": "/scan", "جستجو": "/scan",
    "📋 صف انتشار": "/queue", "صف انتشار": "/queue", "صف": "/queue",
    "🎬 فهرست ویدئوها": "/videos", "🎬 ویدئوها": "/videos", "ویدئوها": "/videos",
    "🧱 محتوای Bedrock": "/bedrock", "🧱 بدراک": "/bedrock", "بدراک": "/bedrock",
    "📊 وضعیت ربات": "/status", "📊 وضعیت": "/status", "وضعیت": "/status",
    "⚙️ تنظیمات": "/settings", "⚙️ تنظیمات و راهنما": "/settings", "تنظیمات": "/settings",
    "🚀 انتشار فوری": "/post_now", "🚀 ارسال همین الان": "/post_now", "ارسال همین الان": "/post_now", "ارسال فوری": "/post_now",
    "⏭️ زمان پست بعدی": "/next", "⏭️ پست بعدی": "/next", "پست بعدی": "/next",
    "🎮 انتخاب Java": "/platform java", "🎮 Java": "/platform java", "Java": "/platform java", "جاوا": "/platform java",
    "🟩 انتخاب Bedrock": "/platform bedrock", "🟩 Bedrock": "/platform bedrock", "Bedrock": "/platform bedrock", "بدراک": "/platform bedrock",
    "🔀 هر دو پلتفرم": "/platform both", "🔀 هر دو": "/platform both", "هر دو": "/platform both", "هر دو پلتفرم": "/platform both",
    "▶️ روشن‌کردن ویدئو": "/video_on", "▶️ ویدئو روشن": "/video_on", "ویدئو روشن": "/video_on",
    "⏸ خاموش‌کردن ویدئو": "/video_off", "⏸ ویدئو خاموش": "/video_off", "ویدئو خاموش": "/video_off",
    "🧩 روشن‌کردن مود": "/mod_on", "🧩 ماد روشن": "/mod_on", "ماد روشن": "/mod_on",
    "⏸ خاموش‌کردن مود": "/mod_off", "⏸ ماد خاموش": "/mod_off", "ماد خاموش": "/mod_off",
    "🕘 تاریخچه": "/history", "تاریخچه": "/history",
    "❔ راهنمای دستورات": "/help", "❔ راهنما": "/help", "راهنما": "/help",
    "🏠 منوی اصلی": "/start", "شروع": "/start", "منو": "/start", "منوی اصلی": "/start",
    "📚 بخش محتوا": "/menu_content", "⚙️ بخش تنظیمات": "/menu_settings", "🚀 بخش انتشار": "/menu_publish",
    "⬅️ بازگشت به منو": "/start", "🖼️ قالب کپشن": "/caption_templates", "🧾 پیش‌نمایش/تأیید": "/queue",
    "✅ تأیید کپشن": "/caption_confirm", "✅ تایید کپشن": "/caption_confirm",
    "✏️ ویرایش کپشن": "/caption_edit", "✏️ تغییر کپشن": "/caption_edit", "✏️ تغییر کپشن بعد از تأیید": "/caption_edit",
    "🚀 انتشار نهایی": "/caption_publish", "❌ لغو بررسی": "/caption_cancel",
    "blood_scan": "/scan", "blood_queue": "/queue", "blood_videos": "/videos",
    "blood_bedrock": "/bedrock", "blood_status": "/status", "blood_settings": "/settings",
    "blood_post_now": "/post_now", "blood_next": "/next", "blood_java": "/platform java",
    "blood_bedrock_platform": "/platform bedrock", "blood_both": "/platform both"
}
def rubika_error_detail(data):
    if not isinstance(data, dict):
        return "پاسخ غیرمنتظره از روبیکا: " + str(data)[:300]
    parts = []
    for key in ("status", "status_det", "error", "message", "description"):
        value = data.get(key)
        if value not in (None, ""):
            parts.append(key + "=" + str(value)[:180])
    return " | ".join(parts) or ("پاسخ روبیکا: " + json.dumps(data, ensure_ascii=False)[:300])


def rubika_send_plain(target, text):
    chat_id = target.get("chat_id", "")
    if not chat_id:
        return False, "شناسه مقصد روبیکا تنظیم نشده است."
    data = rubika_request(target, "sendMessage", {"chat_id": chat_id, "text": text})
    if not isinstance(data, dict) or str(data.get("status", "")).upper() != "OK":
        return False, rubika_error_detail(data)
    return True, "Rubika: sent"


def rubika_send(target, text):
    chat_id = target.get("chat_id", "")
    if not chat_id:
        return False, "تنظیمات مقصد روبیکا ناقص است."
    payload = {"chat_id": chat_id, "text": text}
    data = rubika_request(target, "sendMessage", payload)
    if not isinstance(data, dict) or str(data.get("status", "")).upper() != "OK":
        return False, rubika_error_detail(data)
    return True, "Rubika: sent"


def rubika_upload_file(target, path, media_type="File"):
    """Upload bytes to Rubika first; Bot API send methods require the returned file_id."""
    path = Path(path)
    if not path.is_file():
        return None, "فایل برای ارسال روی سرور وجود ندارد: " + str(path)
    size = path.stat().st_size
    if size <= 0:
        return None, "فایل دانلودشده خالی است."

    request_result = rubika_request(target, "requestSendFile", {"type": media_type})
    if not isinstance(request_result, dict) or str(request_result.get("status", "")).upper() != "OK":
        return None, "درخواست آماده‌سازی آپلود رد شد: " + rubika_error_detail(request_result)

    upload_data = request_result.get("data") or {}
    upload_url = upload_data.get("upload_url") if isinstance(upload_data, dict) else None
    if not upload_url or not str(upload_url).startswith("https://"):
        return None, "روبیکا آدرس معتبر آپلود برنگرداند."

    mime = mimetypes.guess_type(path.name)[0] or "application/octet-stream"
    with path.open("rb") as stream:
        response = SESSION.post(
            upload_url,
            files={"file": (path.name, stream, mime)},
            timeout=120
        )
    response.raise_for_status()
    try:
        uploaded = response.json()
    except ValueError:
        return None, "پاسخ مرحله بارگذاری فایل JSON معتبر نیست: " + response.text[:300]

    if not isinstance(uploaded, dict) or str(uploaded.get("status", "")).upper() != "OK":
        return None, "بارگذاری فایل در سرور روبیکا ناموفق بود: " + rubika_error_detail(uploaded)

    uploaded_data = uploaded.get("data") or {}
    file_id = uploaded_data.get("file_id") if isinstance(uploaded_data, dict) else None
    if not file_id:
        return None, "روبیکا پس از بارگذاری شناسه file_id برنگرداند."
    return str(file_id), "Rubika: upload complete"


def rubika_send_file(target, path, caption):
    chat_id = target.get("chat_id", "")
    if not chat_id:
        return False, "تنظیمات مقصد روبیکا ناقص است."
    try:
        file_id, upload_detail = rubika_upload_file(target, path, "File")
        if not file_id:
            return False, "آپلود فایل روبیکا ناموفق بود: " + upload_detail
        data = rubika_request(target, "sendFile", {
            "chat_id": chat_id,
            "file_id": file_id,
            "text": caption[:900]
        })
    except Exception as exc:
        return False, "خطای ارسال فایل روبیکا: " + str(exc)
    if not isinstance(data, dict) or str(data.get("status", "")).upper() != "OK":
        return False, "روبیکا فایل را نپذیرفت؛ پاسخ API: " + rubika_error_detail(data)
    return True, "Rubika: file sent"


def enabled_targets():
    # This destination is for channel publishing only. VYRO sends command replies
    # to the private chat that originated each incoming message.
    name, config = active_target()
    if isinstance(config, dict) and config.get("enabled") and config.get("chat_id"):
        return [(name, config)]
    return []


def _publish_item_impl(item, force=False):
    if not force and not CFG.get("auto_publish", False):
        return False, "انتشار خودکار خاموش است."
    if not can_publish_now(force=force):
        return False, "محدودیت زمان‌بندی یا سقف انتشار روزانه فعال است."
    targets = enabled_targets()
    if not targets:
        return False, "هیچ مقصد فعالی تنظیم نشده است."

    message = render_candidate(item)
    attachment = None
    image_attachment = None
    if item.get("kind") == "project":
        try:
            image_attachment = download_project_image(item)
            if not image_attachment:
                LOG.warning("No usable project image URL for %s", item.get("title", "unknown"))
        except Exception:
            LOG.exception("Project cover image download failed")

    if CFG.get("attach_files", True) and item.get("kind") == "project":
        try:
            attachment, file_hash = download_project_file(item)
            clean, scan_detail = inspect_download(attachment)
            if not clean:
                attachment.unlink(missing_ok=True)
                record_history(item, "blocked", scan_detail)
                save_state()
                return False, "فایل برای انتشار رد شد: " + scan_detail
            item["file_sha256"] = file_hash
            LOG.info("Archive inspection: %s | SHA-256: %s", scan_detail, file_hash)
        except Exception as exc:
            LOG.exception("Download or archive inspection failed")
            return False, "دانلود/بررسی فایل ناموفق بود؛ چیزی منتشر نشد: " + str(exc)

    results = []
    successful_deliveries = 0
    for name, target in targets:
        try:
            # Image and mod file are independent deliveries. A failed image
            # must never prevent attempting the actual mod file.
            if image_attachment:
                photo_ok, photo_detail = (
                    telegram_send_photo(target, image_attachment, message)
                    if name == "telegram" else rubika_send_image(target, image_attachment, message)
                )
                results.append("تصویر: " + photo_detail)
                successful_deliveries += int(photo_ok)

            if attachment:
                file_ok, file_detail = (
                    telegram_send_document(target, attachment, render_file_caption(item))
                    if name == "telegram" else rubika_send_file(target, attachment, render_file_caption(item))
                )
                results.append("فایل: " + file_detail)
                successful_deliveries += int(file_ok)

            if not image_attachment and not attachment:
                text_ok, text_detail = (
                    telegram_send(target, message) if name == "telegram"
                    else rubika_send(target, message)
                )
                results.append("متن: " + text_detail)
                successful_deliveries += int(text_ok)
        except Exception as exc:
            LOG.exception("%s publishing failed", name)
            results.append(name + ": " + str(exc))

    for temporary_file in (attachment, image_attachment):
        if temporary_file:
            try:
                temporary_file.unlink(missing_ok=True)
            except OSError:
                LOG.warning("Could not remove temporary download: %s", temporary_file)

    if successful_deliveries:
        STATE["last_post"] = time.time()
        STATE["daily_count"] = STATE.get("daily_count", 0) + 1
        remember_seen(item)
        record_history(item, "published" if successful_deliveries >= len(targets) else "partial",
                       " | ".join(results))
        save_state()
        return True, "\n".join(results)

    record_history(item, "failed", " | ".join(results) or "هیچ محتوایی برای ارسال آماده نشد.")
    save_state()
    return False, "\n".join(results) or "هیچ محتوایی برای ارسال آماده نشد."


def publish_item(item, force=False):
    key = str(item.get("fingerprint") or item.get("id") or item.get("url") or item.get("title") or "unknown")
    with _PUBLISHING_LOCK:
        if key in _PUBLISHING_IDS:
            return False, "این محتوا همین حالا در حال انتشار است؛ درخواست تکراری نادیده گرفته شد."
        _PUBLISHING_IDS.add(key)
    try:
        return _publish_item_impl(item, force=force)
    finally:
        with _PUBLISHING_LOCK:
            _PUBLISHING_IDS.discard(key)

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


def platform_label():
    return {"java": "Minecraft Java", "bedrock": "Minecraft Bedrock", "both": "Java + Bedrock"}[normalize_platform()]


def next_post_text():
    if not CFG.get("auto_publish", False):
        return "⏸ انتشار خودکار خاموش است. برای ارسال دستی از «🚀 ارسال همین الان» استفاده کن."
    last = float(STATE.get("last_auto_cycle", 0) or 0)
    due = datetime.fromtimestamp(max(time.time(), last + 2 * 3600) if last else time.time())
    # No automatic publishing from midnight until 09:00 local server time.
    if due.hour < 9:
        due = due.replace(hour=9, minute=0, second=0, microsecond=0)
    elif due.hour >= 24:
        due = (due.replace(hour=0, minute=0, second=0, microsecond=0) +
               __import__("datetime").timedelta(days=1)).replace(hour=9)
    when = due.strftime("%Y-%m-%d ساعت %H:%M")
    pending = list(STATE.get("pending", {}).values())
    platform = normalize_platform()
    pending = [x for x in pending if platform == "both" or
               (platform == "java" and x.get("kind") in ("project", "video")) or
               (platform == "bedrock" and x.get("kind") == "bedrock")]
    upcoming = pending[0].get("title", "هنوز محتوایی در صف نیست") if pending else "هنوز محتوایی در صف نیست"
    return "⏭️ پست بعدی\n\nزمان بررسی/ارسال خودکار: " + when + "\nمحتوای آماده: " + upcoming + "\n\nزمان‌بندی ماد: هر ۲ ساعت، فقط از ۰۹:۰۰ تا ۲۳:۵۹. در ساعات ممنوعه ارسال انجام نمی‌شود."


def status_text():
    targets = [name for name, _ in enabled_targets()] or ["هیچ‌کدام"]
    return (
        "🩸 BLOOD — وضعیت\n"
        f"پلتفرم: {platform_label()}\n"
        f"نوع محتوا: {CFG.get('content_type')}\n"
        f"نسخه: {CFG.get('minecraft_version')}\n"
        f"لودر: {CFG.get('loader')}\n"
        f"مقصدها: {', '.join(targets)}\n"
        f"در صف بررسی: {len(STATE.get('pending', {}))}\n"
        f"انتشار امروز: {STATE.get('daily_count', 0)} / {CFG.get('max_posts_per_day', 3)}\n"
        f"تاریخچه: {len(STATE.get('history', []))}\n"
        f"انتشار خودکار: {'روشن' if CFG.get('auto_publish') else 'خاموش'}\n"
        f"ارسال ویدئو: {'روشن' if CFG.get('auto_video_enabled', True) else 'خاموش'}\n"
        f"ارسال ماد: {'روشن' if CFG.get('auto_mod_enabled', True) else 'خاموش'}\n"
        f"ارسال فایل پیوست: {'روشن' if CFG.get('attach_files') else 'خاموش'}\n"
        + next_post_text()
    )


def active_target():
    if "telegram" in RUNTIME_PLATFORM:
        return "telegram", CFG.get("telegram", {})
    return "rubika", CFG.get("rubika", {})


def settings_text():
    name, target = active_target()
    channel = target.get("chat_id") or "تنظیم نشده"
    java_count = len(CFG.get("rss_feeds", [])) if isinstance(CFG.get("rss_feeds"), list) else 0
    bedrock_count = len(CFG.get("bedrock_rss_feeds", [])) if isinstance(CFG.get("bedrock_rss_feeds"), list) else 0
    return (
        "⚙️ تنظیمات BLOOD\n\n"
        f"🎮 پلتفرم: {platform_label()}\n"
        f"📣 مقصد انتشار: {name}\n"
        f"🔗 کانال: {channel}\n"
        f"📡 منابع Java: {java_count} | منابع Bedrock: {bedrock_count}\n"
        f"⏱ انتشار خودکار: {'روشن' if CFG.get('auto_publish') else 'خاموش'}\n"
        f"🎬 ویدئو: {'روشن' if CFG.get('auto_video_enabled', True) else 'خاموش'}\n"
        f"🧩 ماد/افزونه: {'روشن' if CFG.get('auto_mod_enabled', True) else 'خاموش'}\n\n"
        "تغییر پلتفرم: /platform java یا /platform bedrock یا /platform both\n"
        "تنظیم کانال: /channel شناسه_کانال"
    )


def help_text():
    return (
        "🩸 BLOOD | راهنمای سریع\n\n"
        "🔎 جست‌وجو: /scan نام\n"
        "📋 صف: /queue\n"
        "👁 پیش‌نمایش: /preview شناسه\n"
        "🚀 ارسال فوری: /post_now\n"
        "⏭ پست بعدی: /next\n"
        "🎮 پلتفرم: /platform java | bedrock | both\n"
        "📊 وضعیت: /status\n"
        "⚙️ تنظیمات: /settings\n"
        "📣 کانال: /channel شناسه\n"
        "🎬 ویدئو: /video_on یا /video_off\n"
        "🧩 ماد: /mod_on یا /mod_off"
    )

def begin_channel_verification(target):
    if not target.get("chat_id") or not target.get("bot_token"):
        return "اول شناسه چت کانال را با /channel CHAT_ID تنظیم کن؛ @username ممکن است شناسه معتبر API نباشد."
    code = str(secrets.randbelow(900000) + 100000)
    message = "کد تأیید BLOOD: " + code + "\nاین کد را برای تأیید، در پیوی ربات بفرست."
    ok, detail = rubika_send_plain(target, message)
    if not ok:
        return "ارسال کد تأیید به کانال ناموفق بود: " + detail
    STATE["verify_code"] = code
    STATE["verify_expires"] = time.time() + 900
    STATE["channel_verified"] = False
    STATE["setup_step"] = ""
    save_state()
    return "کد تأیید در کانال ارسال شد. آن را در پیوی همین ربات بفرست. کد ۱۵ دقیقه اعتبار دارد."


def finish_caption_setup():
    STATE["setup_step"] = ""
    CFG["auto_publish"] = True
    CFG["min_hours_between_posts"] = 0
    CFG["max_posts_per_day"] = max(48, int(CFG.get("max_posts_per_day", 48)))
    STATE["last_auto_cycle"] = 0
    save_config()
    save_state()
    return "تنظیمات کامل شد. انتشار خودکار هر دو ساعت فعال شد."


def keyboard_response(message, rows):
    return "KEYBOARD:" + json.dumps({"text": message, "buttons": rows}, ensure_ascii=False)


def caption_review_response(item, approved=False, note=""):
    message = (
        "🧾 بررسی کپشن پست\\n\\n" + str(item.get("title", "بدون عنوان")) + "\\n\\n"
        + render_candidate(item) + "\\n\\n"
        + ("✅ کپشن تأیید شده است." if approved else "📝 کپشن هنوز تأیید نشده است.")
        + ("\\n" + note if note else "")
    )
    rows = (
        [["🚀 انتشار نهایی"], ["✏️ تغییر کپشن بعد از تأیید"], ["❌ لغو بررسی", "🏠 منوی اصلی"]]
        if approved else
        [["✅ تأیید کپشن", "✏️ ویرایش کپشن"], ["❌ لغو بررسی", "🏠 منوی اصلی"]]
    )
    return keyboard_response(message, rows)


def begin_caption_review(item):
    STATE["caption_review_id"] = str(item.get("id", ""))
    STATE["caption_review_approved"] = False
    STATE["setup_step"] = ""
    save_state()
    return caption_review_response(item)


def get_caption_review_item():
    item_id = str(STATE.get("caption_review_id") or "")
    return get_pending(item_id) if item_id else None


def handle_message(text):
    raw = (text or "").strip()
    raw = BUTTON_COMMANDS.get(raw, raw)
    parts = raw.split()
    command = parts[0].lower() if parts else ""
    try:
        if not CFG.get("attach_files", False):
            CFG["attach_files"] = True
            save_config()
        # Ignore channel-originated updates before parsing commands or verification codes.
        incoming_chat = str(globals().get("CHAT_ID", "") or "")
        _, publish_target = active_target()
        publish_chat = str(publish_target.get("chat_id", "") or "")
        if incoming_chat and publish_chat and incoming_chat == publish_chat:
            return ""
        # Text-only code matching; forward origin is unavailable in VYRO.
        if STATE.get("verify_code") and time.time() <= float(STATE.get("verify_expires", 0)) and re.search(r"(?:کد تأیید BLOOD:\s*)?(\d{6})", raw) and re.search(r"(?:کد تأیید BLOOD:\s*)?(\d{6})", raw).group(1) == str(STATE.get("verify_code")):
            STATE["verify_code"] = ""
            STATE["verify_expires"] = 0
            STATE["channel_verified"] = True
            if CFG.get("auto_video_enabled", True):
                STATE["setup_step"] = "video_caption"
                save_state()
                return "کد درست است؛ پیوی تأیید شد. مطمئن شو ربات در کانال مدیر است. حالا قالب کپشن ویدئو را بفرست.\n\nهر خطی که می‌خواهی از اطلاعات خودکار پر شود، از این علامت‌ها استفاده کن:\n{title} = عنوان ویدئو\n{description} = توضیحات\n{url} = لینک ویدئو\n{source} = منبع\n\nنمونه (همین را می‌توانی کپی کنی):\n🎬 {title}\n\n📝 {description}\n🔗 {url}\n\n#Minecraft #BLOOD\n\nمتن‌های ثابت و ایموجی‌ها را هم می‌توانی دلخواه بنویسی."
            STATE["video_caption"] = ""
            if CFG.get("auto_mod_enabled", True):
                STATE["setup_step"] = "mod_caption"
                save_state()
                return "کد درست است؛ پیوی تأیید شد. مطمئن شو ربات در کانال مدیر است. ارسال ویدئو خاموش است، پس تنظیم کپشن ویدئو رد شد. حالا قالب کپشن ماد را بفرست؛ اختیاری است و برای رد کردن /skip را بفرست."
            STATE["setup_step"] = ""
            save_state()
            return finish_caption_setup()
        if STATE.get("verify_code") and time.time() > float(STATE.get("verify_expires", 0)):
            STATE["verify_code"] = ""
            STATE["verify_expires"] = 0
            save_state()
        if STATE.get("setup_step") == "edit_post_caption":
            item = get_caption_review_item()
            if not item:
                STATE["setup_step"] = ""
                save_state()
                return "پست انتخاب‌شده دیگر در صف نیست؛ ویرایش لغو شد."
            if raw.lower() in ("/cancel_caption", "لغو"):
                STATE["setup_step"] = ""
                save_state()
                return caption_review_response(item, approved=bool(STATE.get("caption_review_approved")))
            item["caption_override"] = raw
            STATE["setup_step"] = ""
            STATE["caption_review_approved"] = False
            save_state()
            return caption_review_response(item, approved=False, note="کپشن جدید ذخیره شد؛ برای انتشار باید دوباره تأییدش کنی.")
        if STATE.get("setup_step") == "video_caption":
            STATE["video_caption"] = raw
            STATE["setup_step"] = "mod_caption"
            save_state()
            return "قالب ویدئو ذخیره شد. حالا قالب کپشن ماد را بفرست.\n\nعلامت‌های قابل استفاده برای ماد:\n{title} = نام ماد\n{description} = توضیحات ماد\n{versions} = نسخه‌های سازگار ماینکرفت\n{loaders} = لودرها مثل Forge یا Fabric\n{url} = لینک دانلود مستقیم فایل\n{project_url} = صفحه اصلی ماد\n{source} = منبع انتشار\n\nنمونه (همین را می‌توانی کپی کنی):\n🧩 {title}\n\n📝 توضیحات: {description}\n🎮 نسخه‌ها: {versions}\n⚙️ لودرها: {loaders}\n📥 دانلود: {url}\n🌐 صفحه ماد: {project_url}\n\n#Minecraft #BLOOD\n\nهر چیزی بیرون از آکولادها متن ثابت است؛ علامت‌ها را دقیقاً با همین حروف انگلیسی بنویس.\n\nاگر نمی‌خواهی قالب اختصاصی ماد داشته باشی، /skip یا «رد کردن» را بفرست تا قالب پیش‌فرض استفاده شود."
        if STATE.get("setup_step") == "mod_caption":
            if raw.lower() in ("/skip", "skip", "رد کردن", "ردش کن", "بدون کپشن", "پیش‌فرض"):
                STATE["mod_caption"] = ""
            else:
                STATE["mod_caption"] = raw
            STATE["setup_step"] = "file_caption"
            save_state()
            return (
                "قالب معرفی مود ذخیره شد. حالا متن جداگانه‌ای را بنویس که همراه فایل مود ارسال شود.\\n\\n"
                "علامت‌های قابل استفاده: {title} نام مود، {versions} نسخه‌ها، {loaders} لودرها، "
                "{description} توضیحات فارسی مود، {file_name} نام فایل، {project_url} صفحه مود، {source} منبع.\\n\\n"
                "نمونه پیشنهادی:\\n📦 فایل مود آماده دانلود است\\n🧩 {title}\\n"
                "📝 توضیحات: {description}\\n🎮 نسخه: {versions} | ⚙️ لودر: {loaders}\\n⬇️ فایل را از پیوست دریافت کن.\\n\\n"
                "برای متن پیش‌فرض /skip را بفرست."
            )
        if STATE.get("setup_step") == "file_caption":
            STATE["file_caption"] = "" if raw.lower() in ("/skip", "skip", "رد کردن", "پیش‌فرض") else raw
            save_state()
            return finish_caption_setup()
        if raw.lower() in ("ادمین کردم", "ادمین شد", "ادمینش کردم"):
            name, target = active_target()
            if RUNTIME_TOKEN:
                target["bot_token"] = RUNTIME_TOKEN
                target["enabled"] = True
            return begin_channel_verification(target)
        if command in ("/start", "/help", "شروع", "راهنما"):
            name, target = active_target()
            if RUNTIME_TOKEN:
                target["bot_token"] = RUNTIME_TOKEN
                target["enabled"] = True
            if not target.get("chat_id"):
                intro = "ربات روشن شد.\nاول کانال را تنظیم کن:\n/channel شناسه_کانال"
            elif not target.get("bot_token"):
                intro = "کانال ثبت شده، اما توکن در VYRO موجود نیست."
            else:
                intro = "ربات آماده است. برای جست‌وجو: /scan نام محتوا"
            return keyboard_response(intro + "\\n\\n" + help_text(), [
                ["🔎 جست‌وجو", "📋 صف انتشار"],
                ["🚀 بخش انتشار", "🧾 پیش‌نمایش/تأیید"],
                ["📚 بخش محتوا", "⚙️ بخش تنظیمات"],
                ["📊 وضعیت", "🕘 تاریخچه"],
                ["🖼️ قالب کپشن", "❔ راهنما"]
            ])
        if command in ("/channel", "/setchannel", "کانال"):
            if len(parts) < 2:
                return "شناسه چت کانال را بفرست. مثال: /channel CHAT_ID (شناسه‌ای که API روبیکا برای کانال می‌دهد)"
            channel_id = parts[1].strip()
            if len(channel_id) > 200 or not re.fullmatch(r"[@A-Za-z0-9_+-]+", channel_id):
                return "شناسه کانال معتبر نیست."
            name, target = active_target()
            target["chat_id"] = channel_id
            STATE["channel_verified"] = False
            STATE["verify_code"] = ""
            STATE["verify_expires"] = 0
            STATE["setup_step"] = ""
            CFG["auto_publish"] = False
            save_state()
            if RUNTIME_TOKEN:
                target["bot_token"] = RUNTIME_TOKEN
            target["enabled"] = True
            save_config()
            return "کانال ذخیره شد. ربات را در کانال مدیر کن و بنویس: ادمین کردم"
        if command == "/verify":
            name, target = active_target()
            return begin_channel_verification(target)
        if command in ("/platform", "/edition", "پلتفرم"):
            selected_text = " ".join(parts[1:]).strip()
            if not selected_text:
                return ("🎮 پلتفرم فعلی: " + platform_label() +
                        "\nبرای تغییر یکی از این فرمان‌ها را بفرست:\n"
                        "/platform java\n/platform bedrock\n/platform both")
            if not set_platform(selected_text):
                return "گزینه معتبر نیست. فقط Java، Bedrock یا «هر دو» را انتخاب کن."
            return "✅ پلتفرم ذخیره شد: " + platform_label()
        if command == "/platform_menu":
            return "🎮 انتخاب پلتفرم\n/java — Java\n/platform bedrock — Bedrock\n/platform both — هر دو"
        if command == "/menu_content":
            return keyboard_response("📚 بخش محتوا", [
                ["🔎 جست‌وجوی مود", "🎬 فهرست ویدئوها"],
                ["🧱 محتوای Bedrock", "📋 صف انتشار"],
                ["⬅️ بازگشت به منو"]
            ])
        if command == "/menu_settings":
            return keyboard_response("⚙️ بخش تنظیمات", [
                ["🎮 انتخاب Java", "🟩 انتخاب Bedrock"],
                ["🔀 هر دو پلتفرم", "📊 وضعیت ربات"],
                ["▶️ روشن‌کردن ویدئو", "⏸ خاموش‌کردن ویدئو"],
                ["🧩 روشن‌کردن مود", "⏸ خاموش‌کردن مود"],
                ["🖼️ قالب کپشن", "🕘 تاریخچه"],
                ["⬅️ بازگشت به منو"]
            ])
        if command == "/menu_publish":
            return keyboard_response("🚀 بخش انتشار", [
                ["🚀 انتشار فوری", "📋 صف انتشار"],
                ["⏭️ زمان پست بعدی", "🕘 تاریخچه"],
                ["⬅️ بازگشت به منو"]
            ])
        if command == "/caption_templates":
            return "برای ویرایش کپشن یک پست، شناسه آن را از صف بردار و /approve شناسه را بفرست. پس از تأیید هم امکان تغییر کپشن باقی می‌ماند."
        if command in ("/post_now", "/send_now", "ارسال فوری", "ارسال همین الان"):
            # Manual publishing intentionally bypasses the automatic quiet-hour
            # window and interval; the daily safety quota remains in force.
            if not enabled_targets():
                return "❌ مقصد انتشار تنظیم نشده است. ابتدا /channel را تنظیم کن."
            platform = normalize_platform()
            def allowed_for_platform(candidate):
                kind = candidate.get("kind")
                return platform == "both" or (platform == "java" and kind in ("project", "video")) or (platform == "bedrock" and kind == "bedrock")
            pending = [x for x in STATE.get("pending", {}).values() if allowed_for_platform(x)]
            errors = []
            if not pending:
                found, errors = scan_and_queue()
                pending = [x for x in STATE.get("pending", {}).values() if allowed_for_platform(x)]
            if not pending:
                detail = "\n".join(errors) if errors else "منبع فعلاً محتوای تازه‌ای برنگرداند."
                return "❌ چیزی برای انتشار پیدا نشد.\n" + detail
            item = pending[0]
            ok, detail = publish_item(item, force=True)
            if ok:
                STATE.get("pending", {}).pop(item["id"], None)
                save_state()
                return "✅ پست واقعاً توسط API مقصد پذیرفته شد.\n\n" + detail
            return "❌ ارسال ناموفق بود؛ API مقصد پست را تأیید نکرد.\n" + detail
        if command in ("/next", "/next_post", "پست بعدی"):
            return next_post_text()
        if command in ("/settings", "تنظیمات"):
            return keyboard_response(settings_text(), [
                ["🎮 انتخاب Java", "🟩 انتخاب Bedrock"],
                ["🔀 هر دو پلتفرم", "🖼️ قالب کپشن"],
                ["▶️ روشن‌کردن ویدئو", "⏸ خاموش‌کردن ویدئو"],
                ["🧩 روشن‌کردن مود", "⏸ خاموش‌کردن مود"],
                ["⬅️ بازگشت به منو"]
            ])
        if command in ("/video_on", "/video_off", "/mod_on", "/mod_off", "ویدئو روشن", "ویدئو خاموش", "ماد روشن", "ماد خاموش"):
            if command in ("/video_on", "/video_off", "ویدئو روشن", "ویدئو خاموش"):
                enabled = command in ("/video_on", "ویدئو روشن")
                CFG["auto_video_enabled"] = enabled
                save_config()
                return "ارسال خودکار ویدئو " + ("روشن شد." if enabled else "خاموش شد.")
            enabled = command in ("/mod_on", "ماد روشن")
            CFG["auto_mod_enabled"] = enabled
            save_config()
            return "ارسال خودکار ماد " + ("روشن شد." if enabled else "خاموش شد.")
        if command in ("/status", "وضعیت"):
            return status_text()
        if command in ("/scan", "/search", "جستجو", "جست‌وجو"):
            query = " ".join(parts[1:]).strip()
            if not query:
                return "چی پیدا کنم؟ مثال: /scan shader"
            CFG["search_query"] = query
            save_config()
            items, errors = scan_and_queue()
            if not items:
                return "چیزی پیدا نشد. اسم دیگری امتحان کن." + (("\n" + "\n".join(errors)) if errors else "")
            lines = ["نتایج جست‌وجو:"]
            for item in items[:10]:
                lines.append(f"- {item['title']} | ID: {item['id']}")
            lines.append("برای پیش‌نمایش: /preview شناسه")
            lines.append("برای انتشار: /approve شناسه")
            return "\n".join(lines)
        if command == "/queue":
            pending = list(STATE.get("pending", {}).values())
            if not pending:
                return "صف خالی است. /scan را اجرا کن."
            return "\n".join(
                f"{x.get('title')} | {x.get('source')} | ID: {x.get('id')}"
                for x in pending[:20]
            )
        if command in ("/preview", "/approve", "/publish", "پیش‌نمایش", "تأیید", "تایید", "انتشار"):
            if len(parts) < 2:
                return "شناسه محتوا را هم وارد کن."
            item = get_pending(parts[1])
            if not item:
                return "این شناسه در صف وجود ندارد؛ ابتدا /scan را اجرا کن."
            if command in ("/preview", "پیش‌نمایش"):
                return preview(item)
            return begin_caption_review(item)
        if command == "/caption_confirm":
            item = get_caption_review_item()
            if not item:
                return "موردی برای تأیید کپشن انتخاب نشده است؛ از صف /approve شناسه را بفرست."
            STATE["caption_review_approved"] = True
            save_state()
            return caption_review_response(item, approved=True, note="می‌توانی منتشر کنی یا حتی بعد از تأیید، کپشن را تغییر بدهی.")
        if command == "/caption_edit":
            item = get_caption_review_item()
            if not item:
                return "موردی برای ویرایش انتخاب نشده است؛ ابتدا /approve شناسه را بفرست."
            STATE["setup_step"] = "edit_post_caption"
            save_state()
            return "✏️ کپشن جدید را کامل بفرست. این متن جایگزین کپشن فعلی همین پست می‌شود. برای لغو /cancel_caption را بفرست."
        if command == "/caption_cancel":
            STATE["caption_review_id"] = ""
            STATE["caption_review_approved"] = False
            STATE["setup_step"] = ""
            save_state()
            return "بررسی کپشن لغو شد."
        if command == "/caption_publish":
            item = get_caption_review_item()
            if not item:
                return "موردی برای انتشار انتخاب نشده است."
            if not STATE.get("caption_review_approved"):
                return "ابتدا کپشن را تأیید کن."
            ok, detail = publish_item(item, force=True)
            if ok:
                STATE.get("pending", {}).pop(item["id"], None)
                STATE["caption_review_id"] = ""
                STATE["caption_review_approved"] = False
                save_state()
                return "✅ انتشار انجام شد:\\n" + detail
            return "❌ ارسال ناموفق بود؛ پست در صف باقی ماند.\\n" + detail
        if command == "/cancel_caption":
            STATE["setup_step"] = ""
            save_state()
            item = get_caption_review_item()
            return caption_review_response(item, approved=bool(STATE.get("caption_review_approved"))) if item else "ویرایش کپشن لغو شد."
        if command == "/history":
            rows = STATE.get("history", [])[-10:]
            if not rows:
                return "تاریخچه‌ای وجود ندارد."
            return "\n".join(
                f"{x.get('status')} — {x.get('title')} — {x.get('time','')}"
                for x in reversed(rows)
            )
        if command == "/videos":
            items = [x for x in rss_candidates("rss_feeds", "video") if x.get("kind") == "video"]
            return "\n\n".join(x["title"] + "\n" + x["url"] for x in items[:10]) if items else "موردی از RSS پیدا نشد."
        if command == "/bedrock":
            items = rss_candidates("bedrock_rss_feeds", "bedrock")
            return "\n\n".join(x["title"] + "\n" + x["url"] for x in items[:10]) if items else "موردی از خوراک Bedrock پیدا نشد."
        if raw.startswith("/"):
            return "این دستور شناخته‌شده نیست. /help را برای فهرست فرمان‌ها بفرست."
        return ""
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
        if not CFG.get("auto_publish", False) or not STATE.get("channel_verified", False):
            save_state()
            return
        # Local server time: pause automatic publishing from 00:00 through 08:59.
        local_now = datetime.now()
        if local_now.hour < 9:
            save_state()
            return
        if time.time() - float(STATE.get("last_auto_cycle", 0)) < 2 * 3600:
            save_state()
            return
        STATE["last_auto_cycle"] = time.time()
        save_state()
        items, errors = scan_and_queue()
        if errors:
            LOG.warning("Discovery warnings: %s", errors)
        if not items:
            return
        platform = normalize_platform()
        videos = [item for item in items if item.get("kind") == "video"][:2] if platform in ("java", "both") and CFG.get("auto_video_enabled", True) else []
        # Publish at most ONE mod per two-hour cycle.
        mods = [item for item in items if item.get("kind") == "project"][:1] if platform in ("java", "both") and CFG.get("auto_mod_enabled", True) else []
        bedrock_items = [item for item in items if item.get("kind") == "bedrock"][:1] if platform in ("bedrock", "both") and CFG.get("auto_mod_enabled", True) else []
        batch = videos + mods + bedrock_items
        if not batch:
            return
        LOG.info("Scheduled batch: %s videos, %s Java projects, %s Bedrock posts", len(videos), len(mods), len(bedrock_items))
        for item in batch:
            if not can_publish_now():
                LOG.warning("Daily publishing limit reached during batch")
                break
            ok, detail = publish_item(item, force=False)
            LOG.info("Scheduled publish (%s): %s %s", item.get("kind"), ok, detail)
    except Exception:
        LOG.exception("Scheduled tick failed")


if __name__ == "__main__":
    print(help_text())

BUTTON_COMMANDS = {
    "🔎 جست‌وجو": "/scan", "جست‌وجو": "/scan", "جستجو": "/scan",
    "📋 صف انتشار": "/queue", "صف انتشار": "/queue", "صف": "/queue",
    "🎬 ویدئوها": "/videos", "ویدئوها": "/videos",
    "🧱 بدراک": "/bedrock", "بدراک": "/bedrock",
    "📊 وضعیت": "/status", "وضعیت": "/status",
    "⚙️ تنظیمات": "/settings", "⚙️ تنظیمات و راهنما": "/settings", "تنظیمات": "/settings",
    "🚀 ارسال همین الان": "/post_now", "ارسال همین الان": "/post_now", "ارسال فوری": "/post_now",
    "⏭️ پست بعدی": "/next", "پست بعدی": "/next",
    "🎮 Java": "/platform java", "Java": "/platform java", "جاوا": "/platform java",
    "🟩 Bedrock": "/platform bedrock", "Bedrock": "/platform bedrock", "بدراک": "/platform bedrock",
    "🔀 هر دو": "/platform both", "هر دو": "/platform both", "هر دو پلتفرم": "/platform both",
    "▶️ ویدئو روشن": "/video_on", "ویدئو روشن": "/video_on",
    "⏸ ویدئو خاموش": "/video_off", "ویدئو خاموش": "/video_off",
    "🧩 ماد روشن": "/mod_on", "ماد روشن": "/mod_on",
    "⏸ ماد خاموش": "/mod_off", "ماد خاموش": "/mod_off",
    "🕘 تاریخچه": "/history", "تاریخچه": "/history",
    "❔ راهنما": "/help", "راهنما": "/help",
    # Also accept callback/button identifiers if the host sends IDs instead of labels.
    "blood_scan": "/scan", "blood_queue": "/queue",
    "blood_videos": "/videos", "blood_bedrock": "/bedrock",
    "blood_status": "/status", "blood_settings": "/settings",
    "blood_post_now": "/post_now", "blood_next": "/next",
    "blood_java": "/platform java",
    "blood_bedrock_platform": "/platform bedrock",
    "blood_both": "/platform both",
    "ارسال": "/post_now", "ارسال پست": "/post_now",
    "شروع": "/start", "منو": "/start", "منوی اصلی": "/start",
    "فهرست": "/help", "پست فوری": "/post_now", "انتشار فوری": "/post_now",
    "تنظیمات و راهنما": "/settings", "مادها": "/scan"

    "🔎 جست‌وجوی مود": "/scan", "🎬 فهرست ویدئوها": "/videos",
    "🧱 محتوای Bedrock": "/bedrock", "📊 وضعیت ربات": "/status",
    "🚀 انتشار فوری": "/post_now", "⏭️ زمان پست بعدی": "/next",
    "🎮 انتخاب Java": "/platform java", "🟩 انتخاب Bedrock": "/platform bedrock",
    "🔀 هر دو پلتفرم": "/platform both",
    "▶️ روشن‌کردن ویدئو": "/video_on", "⏸ خاموش‌کردن ویدئو": "/video_off",
    "🧩 روشن‌کردن مود": "/mod_on", "⏸ خاموش‌کردن مود": "/mod_off",
    "❔ راهنمای دستورات": "/help", "🏠 منوی اصلی": "/start",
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
        file_id, detail = rubika_upload_file(target, path, "File")
        if not file_id:
            return False, detail
        data = rubika_request(target, "sendFile", {
            "chat_id": chat_id,
            "file_id": file_id,
            "text": caption[:900]
        })
    except Exception as exc:
        return False, "خطای آپلود یا ارسال فایل روبیکا: " + str(exc)
    if not isinstance(data, dict):
        return False, "پاسخ نامعتبر روبیکا در sendFile: " + str(data)[:500]
    if str(data.get("status", "")).upper() != "OK":
        return False, "روبیکا فایل را نپذیرفت؛ پاسخ API: " + rubika_error_detail(data)
    return True, "Rubika: file sent"


def enabled_targets():
    # This destination is for channel publishing only. VYRO sends command replies
    # to the private chat that originated each incoming message.
    name, config = active_target()
    if isinstance(config, dict) and config.get("enabled") and config.get("chat_id"):
        return [(name, config)]
    return []


def publish_item(item, force=False):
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
    success_count = 0
    for name, target in targets:
        try:
            if image_attachment:
                photo_ok, photo_detail = (
                    telegram_send_photo(target, image_attachment, message)
                    if name == "telegram" else rubika_send_image(target, image_attachment, message)
                )
                results.append(photo_detail)
                if not photo_ok:
                    continue
                if attachment:
                    file_ok, file_detail = (
                        telegram_send_document(target, attachment, render_file_caption(item))
                        if name == "telegram" else rubika_send_file(target, attachment, render_file_caption(item))
                    )
                    results.append(file_detail)
                    success_count += int(file_ok)
                else:
                    success_count += 1
            elif attachment:
                ok, detail = (
                    telegram_send_document(target, attachment, render_file_caption(item))
                    if name == "telegram" else rubika_send_file(target, attachment, render_file_caption(item))
                )
                results.append(detail)
                success_count += int(ok)
            else:
                ok, detail = telegram_send(target, message) if name == "telegram" else rubika_send(target, message)
                results.append(detail)
                success_count += int(ok)
        except Exception as exc:
            LOG.exception("%s publishing failed", name)
            results.append(name + ": " + str(exc))
    for temporary_file in (attachment, image_attachment):
        if temporary_file:
            try:
                temporary_file.unlink(missing_ok=True)
            except OSError:
                LOG.warning("Could not remove temporary download: %s", temporary_file)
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
                "{file_name} نام فایل، {project_url} صفحه مود، {source} منبع.\\n\\n"
                "نمونه پیشنهادی:\\n📦 فایل مود آماده دانلود است\\n🧩 {title}\\n"
                "🎮 نسخه: {versions} | ⚙️ لودر: {loaders}\\n⬇️ فایل را از پیوست دریافت کن.\\n\\n"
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
            menu = {
                "text": intro + "\\n\\n" + help_text(),
                "buttons": [
                    ["🔎 جست‌وجوی مود", "📋 صف انتشار"],
                    ["🚀 انتشار فوری", "⏭️ زمان پست بعدی"],
                    ["🎬 فهرست ویدئوها", "🧱 محتوای Bedrock"],
                    ["🎮 انتخاب Java", "🟩 انتخاب Bedrock"],
                    ["🔀 هر دو پلتفرم", "📊 وضعیت ربات"],
                    ["⚙️ تنظیمات", "🕘 تاریخچه"],
                    ["▶️ روشن‌کردن ویدئو", "⏸ خاموش‌کردن ویدئو"],
                    ["🧩 روشن‌کردن مود", "⏸ خاموش‌کردن مود"],
                    ["❔ راهنمای دستورات", "🏠 منوی اصلی"]
                ]
            }
            return "KEYBOARD:" + json.dumps(menu, ensure_ascii=False)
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
            return settings_text()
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

# -*- coding: utf-8 -*-
"""BLOOD smart Minecraft poster for VYRO.
Host hooks: handle_message(text), __VYRO_SCHEDULE_TICK__().
Keep config.json and all tokens local; never commit secrets.
"""
import json, logging, time, xml.etree.ElementTree as ET
from pathlib import Path
from datetime import datetime, timezone
from urllib.parse import urlparse
import requests

ROOT = Path(__file__).resolve().parent
CFG_FILE, STATE_FILE = ROOT/"config.json", ROOT/"state.json"
logging.basicConfig(filename=str(ROOT/"blood.log"), level=logging.INFO)
LOG = logging.getLogger("BLOOD")
API = "https://api.modrinth.com/v2"
DEFAULT = {
 "platform":"java","content_type":"mod","minecraft_version":"1.20.1",
 "loader":"fabric","query":"popular","telegram_bot_token":"",
 "telegram_chat_id":"","rss_feeds":[],
 "post_template":"🧱 {title}\n\n{description}\n\nنسخه: {versions}\nلودر: {loaders}\nدانلود: {url}\n\n#Minecraft #BLOOD",
 "min_hours_between_posts":24,"max_posts_per_day":3,"auto_publish":False
}
def read(path, default):
 try: return json.loads(path.read_text(encoding="utf-8"))
 except (OSError,ValueError): return default.copy()
CFG=read(CFG_FILE,DEFAULT)
STATE=read(STATE_FILE,{"seen":[],"history":[],"last_post":0,"day":"","daily_count":0})
def save():
 tmp=STATE_FILE.with_suffix(".tmp")
 tmp.write_text(json.dumps(STATE,ensure_ascii=False,indent=2),encoding="utf-8")
 tmp.replace(STATE_FILE)
def get(url,params=None):
 r=requests.get(url,params=params,timeout=20,headers={"User-Agent":"BLOOD-VYRO/1.0"})
 r.raise_for_status()
 return r.json()
def search():
 if CFG.get("platform","java")!="java":
  return [],"جست‌وجوی خودکار فعلاً فقط برای Java فعال است؛ Bedrock را حدس نمی‌زنم."
 kind=CFG.get("content_type","mod")
 if kind not in ("mod","modpack","resourcepack","shader","datapack"):
  return [],"دسته محتوا نامعتبر است."
 facets=[[f"project_type:{kind}"]]
 ver,loader=CFG.get("minecraft_version",""),CFG.get("loader","")
 if ver: facets.append([f"versions:{ver}"])
 if kind=="mod" and loader and loader!="any":
  if loader not in ("fabric","forge","neoforge","quilt"): return [],"لودر نامعتبر است."
  facets.append([f"categories:{loader}"])
 q=CFG.get("query","popular")
 data=get(API+"/search",{"query":"" if q=="popular" else q,"facets":json.dumps(facets),"index":"downloads","limit":15})
 return data.get("hits",[]),None
def versions(pid):
 params={}
 if CFG.get("minecraft_version"): params["game_versions"]=json.dumps([CFG["minecraft_version"]])
 if CFG.get("loader") and CFG["loader"]!="any": params["loaders"]=json.dumps([CFG["loader"]])
 data=get(API+"/project/"+pid+"/version",params)
 return data[0] if data else None
def valid_url(url):
 p=urlparse(url or "")
 return p.scheme=="https" and p.hostname in ("cdn.modrinth.com","modrinth.com")
def send_telegram(message):
 token,chat=CFG.get("telegram_bot_token",""),CFG.get("telegram_chat_id","")
 if not token or not chat: return False,"توکن یا شناسه کانال تلگرام تنظیم نشده است."
 r=requests.post(f"https://api.telegram.org/bot{token}/sendMessage",
  json={"chat_id":chat,"text":message,"disable_web_page_preview":False},timeout=25)
 r.raise_for_status()
 d=r.json()
 return bool(d.get("ok")),d.get("description","Telegram")
def can_post():
 day=datetime.now().strftime("%Y-%m-%d")
 if STATE.get("day")!=day: STATE["day"],STATE["daily_count"]=day,0
 if STATE.get("daily_count",0)>=int(CFG.get("max_posts_per_day",3)): return False
 return time.time()-float(STATE.get("last_post",0))>=max(0,int(CFG.get("min_hours_between_posts",24)))*3600
def discover(publish=False):
 hits,error=search()
 if error: return error
 for hit in hits:
  pid=hit.get("project_id") or hit.get("id")
  if not pid or pid in STATE.get("seen",[]): continue
  try: v=versions(pid)
  except Exception: LOG.exception("Version lookup failed"); continue
  if not v: continue
  fs=v.get("files",[])
  f=next((x for x in fs if x.get("primary")),fs[0] if fs else None)
  if not f or not valid_url(f.get("url")): continue
  vals={"title":hit.get("title","Minecraft project"),
   "description":(hit.get("description") or "بدون توضیحات")[:600],
   "versions":", ".join(v.get("game_versions",[])[:8]) or "نامشخص",
   "loaders":", ".join(v.get("loaders",[])) or "نامشخص","url":f["url"]}
  template=CFG.get("post_template",DEFAULT["post_template"])
  try: message=template.format(**vals)
  except (KeyError,ValueError): message=vals["title"]+"\n"+vals["url"]
  rec={"id":pid,"title":vals["title"],"url":vals["url"],
       "time":datetime.now(timezone.utc).isoformat(),"status":"preview"}
  if publish:
   if not CFG.get("auto_publish",False): return "انتشار خودکار خاموش است."
   if not can_post(): return "محدودیت فاصله یا تعداد انتشار روزانه فعال است."
   ok,detail=send_telegram(message)
   rec.update(status="published" if ok else "failed",detail=detail)
   if ok:
    STATE["last_post"]=time.time()
    STATE["daily_count"]=STATE.get("daily_count",0)+1
  STATE.setdefault("seen",[]).append(pid); STATE["seen"]=STATE["seen"][-3000:]
  STATE.setdefault("history",[]).append(rec); STATE["history"]=STATE["history"][-500:]
  save()
  return ("نتیجه انتشار:\n" if publish else "پیش‌نمایش:\n")+message+("\n"+rec.get("detail","") if publish else "\nبرای انتشار، تنظیمات محلی را کامل کن.")
 return "محتوای تازه‌ای مطابق فیلترها پیدا نشد."
def videos():
 out=[]
 for feed in CFG.get("rss_feeds",[]):
  try:
   r=requests.get(feed,timeout=15,headers={"User-Agent":"BLOOD-VYRO/1.0"}); r.raise_for_status()
   root=ET.fromstring(r.content)
   for item in root.findall(".//item")[:10]:
    title,link=item.findtext("title","Video"),item.findtext("link","")
    if link.startswith("https://"): out.append((title,link))
  except Exception: LOG.exception("RSS feed failed")
 return out
def status():
 return ("🩸 BLOOD\nپلتفرم: "+str(CFG.get("platform"))+
 "\nدسته: "+str(CFG.get("content_type"))+"\nنسخه: "+str(CFG.get("minecraft_version"))+
 "\nلودر: "+str(CFG.get("loader"))+"\nموارد ثبت‌شده: "+str(len(STATE.get("seen",[])))+
 "\nانتشار امروز: "+str(STATE.get("daily_count",0))+
 "\nانتشار خودکار: "+("روشن" if CFG.get("auto_publish") else "خاموش"))
def handle_message(text):
 c=(text or "").strip().lower()
 if c in ("/start","/help","شروع","راهنما"):
  return "🩸 پست‌گزار هوشمند بلاد\n/status وضعیت ربات\n/search جست‌وجو و پیش‌نمایش\n/videos لینک ویدئوهای RSS\nانتشار خودکار پیش‌فرض خاموش است."
 if c in ("/status","وضعیت"): return status()
 if c in ("/search","جستجو","جست‌وجو"):
  try: return discover(False)
  except Exception as e: LOG.exception("Search failed"); return "خطای جست‌وجو: "+str(e)
 if c in ("/videos","ویدیوها"):
  items=videos()
  return "\n\n".join(t+"\n"+u for t,u in items[:8]) if items else "ویدئویی پیدا نشد؛ RSS را در config.json تنظیم کن."
 return "دستور ناشناخته است. /help را بفرست."
def __VYRO_SCHEDULE_TICK__():
 if CFG.get("auto_publish",False):
  try: LOG.info("Scheduler: %s",discover(True)[:400])
  except Exception: LOG.exception("Scheduled publish failed")
if __name__=="__main__": print(handle_message("/help"))

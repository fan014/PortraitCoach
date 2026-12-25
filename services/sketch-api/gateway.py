"""Production sketch entry point. Run one worker behind the project HTTPS proxy."""
import asyncio
import http.client
import json
import os
import re
import sqlite3
import urllib.error
from datetime import datetime, timedelta, timezone

from fastapi import FastAPI, HTTPException, Request, Response
from PIL import Image
from starlette.concurrency import run_in_threadpool

import server

app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
slot = asyncio.Lock()
ZONE = timezone(timedelta(hours=8))


def authenticate(header):
    if not re.fullmatch(r"Bearer [A-Za-z0-9_-]{32,256}", header):
        raise HTTPException(401, "Session required")
    conn = http.client.HTTPConnection("127.0.0.1", 18080, timeout=5)
    try:
        conn.request("GET", "/v1/providers/capabilities", headers={"Authorization": header})
        status = conn.getresponse().status
    except (OSError, http.client.HTTPException):
        raise HTTPException(503, "Authentication unavailable") from None
    finally:
        conn.close()
    if status != 200:
        raise HTTPException(401 if status in (401, 403) else 503, "Session unavailable")


def metered_generate(image):
    if not os.environ.get("ARK_API_KEY"):
        raise HTTPException(503, "Model not configured")
    day = datetime.now(ZONE).date().isoformat()
    limit = int(os.environ.get("SKETCH_DAILY_LIMIT", "10"))
    # Count attempts before sending, including ambiguous upstream timeouts.
    with sqlite3.connect("quota.sqlite3") as db:
        db.execute("CREATE TABLE IF NOT EXISTS quota(day TEXT PRIMARY KEY, attempts INTEGER NOT NULL)")
        db.execute("INSERT OR IGNORE INTO quota VALUES (?,0)", (day,))
        changed = db.execute("UPDATE quota SET attempts=attempts+1 WHERE day=? AND attempts<?", (day, limit))
        if not changed.rowcount:
            raise HTTPException(429, "Daily quota reached")
    return server.generate(image)


@app.post("/v1/sketch")
async def sketch(request: Request):
    await run_in_threadpool(authenticate, request.headers.get("authorization", ""))
    if request.headers.get("content-type", "").split(";")[0].lower() != "application/json":
        raise HTTPException(415, "Expected JSON")
    if slot.locked():
        raise HTTPException(429, "Sketch busy")
    async with slot:
        raw = bytearray()
        async for chunk in request.stream():
            if len(raw) + len(chunk) > server.MAX_BODY:
                raise HTTPException(413, "Image too large")
            raw.extend(chunk)
        try:
            body = json.loads(raw)
            if not isinstance(body, dict):
                raise ValueError
            result = await run_in_threadpool(server.process, body, metered_generate)
            return Response(json.dumps(result, separators=(",", ":")), media_type="application/json",
                            headers={"Cache-Control": "no-store"})
        except HTTPException:
            raise
        except urllib.error.HTTPError:
            raise HTTPException(502, "Model rejected request") from None
        except (TimeoutError, urllib.error.URLError):
            raise HTTPException(504, "Model unavailable") from None
        except (ValueError, KeyError, TypeError, OSError, Image.DecompressionBombError):
            raise HTTPException(422, "Invalid image or drawing") from None
        except Exception:
            raise HTTPException(503, "Sketch unavailable") from None

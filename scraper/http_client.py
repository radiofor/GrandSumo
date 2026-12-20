"""Polite HTTP client with local raw HTML cache and image downloader."""
from __future__ import annotations

import gzip
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Dict, Optional, Tuple

BASE_URL = "https://www.sumo.or.jp"
DEFAULT_HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    ),
    "Accept-Language": "ja,zh-CN;q=0.9,en;q=0.8",
}


class PoliteClient:
    def __init__(
        self,
        raw_html_dir: Path,
        images_dir: Path,
        delay_seconds: float = 0.6,
        refresh: bool = False,
        timeout: int = 25,
    ):
        self.raw_html_dir = raw_html_dir
        self.images_dir = images_dir
        self.delay_seconds = delay_seconds
        self.refresh = refresh
        self.timeout = timeout
        self._tls = threading.local()
        self._lock = threading.Lock()
        self._global_next_ts = 0.0
        self._cooldown_until = 0.0
        self.raw_html_dir.mkdir(parents=True, exist_ok=True)
        self.images_dir.mkdir(parents=True, exist_ok=True)
        self.stats = {
            "html_cache_hits": 0,
            "html_fetched": 0,
            "img_cache_hits": 0,
            "img_fetched": 0,
            "img_failed": 0,
            "rate_limits_429": 0,
        }

    def _inc_stat(self, key: str) -> None:
        with self._lock:
            self.stats[key] += 1

    def _throttle(self, global_pacing: bool = False) -> None:
        if global_pacing:
            with self._lock:
                now = time.time()
                target = max(now, self._global_next_ts, self._cooldown_until)
                self._global_next_ts = target + self.delay_seconds
            sleep_for = target - time.time()
            if sleep_for > 0:
                time.sleep(sleep_for)
            return

        with self._lock:
            cd = self._cooldown_until
        now = time.time()
        if cd > now:
            time.sleep(cd - now)
        last_ts = getattr(self._tls, "last_request_ts", 0.0)
        elapsed = time.time() - last_ts
        if last_ts > 0 and elapsed < self.delay_seconds:
            time.sleep(self.delay_seconds - elapsed)
        self._tls.last_request_ts = time.time()

    def _trigger_cooldown(self, seconds: float) -> None:
        with self._lock:
            until = time.time() + seconds
            if until > self._cooldown_until:
                self._cooldown_until = until
            if until > self._global_next_ts:
                self._global_next_ts = until

    def full_url(self, path_or_url: str) -> str:
        if path_or_url.startswith("http://") or path_or_url.startswith("https://"):
            return path_or_url
        if not path_or_url.startswith("/"):
            path_or_url = "/" + path_or_url
        return BASE_URL + path_or_url

    def fetch_html(
        self,
        path_or_url: str,
        cache_rel_path: Optional[str] = None,
        save_if_predicate=None,
        global_pacing: bool = False,
        extra_headers: Optional[Dict[str, str]] = None,
    ) -> Tuple[int, str]:
        """Fetch HTML/JSON with optional disk caching (supports .gz automatically). Returns (status_code, text)."""
        cache_file = (self.raw_html_dir / cache_rel_path) if cache_rel_path else None
        if cache_file and cache_file.exists() and not self.refresh:
            self._inc_stat("html_cache_hits")
            if cache_file.suffix == ".gz":
                return 200, gzip.decompress(cache_file.read_bytes()).decode("utf-8", errors="replace")
            return 200, cache_file.read_text(encoding="utf-8")

        url = self.full_url(path_or_url)
        headers = dict(DEFAULT_HEADERS)
        if extra_headers:
            headers.update(extra_headers)
        last_err: Optional[Exception] = None
        for attempt in range(6):
            self._throttle(global_pacing=global_pacing)
            req = urllib.request.Request(url, headers=headers)
            try:
                with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                    status = resp.status
                    body = resp.read().decode("utf-8", errors="replace")
                if cache_file and (save_if_predicate is None or save_if_predicate(body)):
                    cache_file.parent.mkdir(parents=True, exist_ok=True)
                    if cache_file.suffix == ".gz":
                        cache_file.write_bytes(gzip.compress(body.encode("utf-8"), compresslevel=5))
                    else:
                        cache_file.write_text(body, encoding="utf-8")
                self._inc_stat("html_fetched")
                return status, body
            except urllib.error.HTTPError as e:
                if e.code in (404, 410):
                    return e.code, ""
                last_err = e
                if e.code in (429, 503):
                    self._inc_stat("rate_limits_429")
                    ra = e.headers.get("Retry-After") if e.headers else None
                    wait = float(ra) if (ra and ra.isdigit()) else min(60.0, 5.0 * (2 ** attempt))
                    self._trigger_cooldown(wait)
                    time.sleep(wait)
                else:
                    time.sleep(1.5 * (attempt + 1))
            except Exception as e:
                last_err = e
                time.sleep(1.5 * (attempt + 1))
        raise RuntimeError(f"Failed to fetch {url}: {last_err}")

    def download_url_image(self, url: str, local_rel_under_images: str, global_pacing: bool = False) -> Optional[str]:
        """Download an image from any full URL to data/images/{local_rel_under_images}. Returns images/... or None."""
        if not url or not local_rel_under_images:
            return None
        local_rel = local_rel_under_images.lstrip("/")
        dest = self.images_dir / local_rel
        if dest.exists() and dest.stat().st_size > 0 and not self.refresh:
            self._inc_stat("img_cache_hits")
            return f"images/{local_rel}"

        for attempt in range(4):
            self._throttle(global_pacing=global_pacing)
            req = urllib.request.Request(url, headers=DEFAULT_HEADERS)
            try:
                with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                    data = resp.read()
                if not data or len(data) < 100:
                    self._inc_stat("img_failed")
                    return None
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(data)
                self._inc_stat("img_fetched")
                return f"images/{local_rel}"
            except urllib.error.HTTPError as e:
                if e.code in (404, 410):
                    self._inc_stat("img_failed")
                    return None
                if e.code in (429, 503):
                    self._inc_stat("rate_limits_429")
                    wait = min(60.0, 5.0 * (2 ** attempt))
                    self._trigger_cooldown(wait)
                    time.sleep(wait)
                else:
                    time.sleep(1.2 * (attempt + 1))
            except Exception:
                time.sleep(1.2 * (attempt + 1))
        self._inc_stat("img_failed")
        return None

    def post_html(
        self,
        path_or_url: str,
        form_data: Dict[str, object],
        cache_rel_path: Optional[str] = None,
        referer: Optional[str] = None,
        save_if_predicate=None,
    ) -> Tuple[int, str]:
        """POST form data with optional disk caching (supports .gz automatically)."""
        cache_file = (self.raw_html_dir / cache_rel_path) if cache_rel_path else None
        if cache_file and cache_file.exists() and not self.refresh:
            self._inc_stat("html_cache_hits")
            if cache_file.suffix == ".gz":
                return 200, gzip.decompress(cache_file.read_bytes()).decode("utf-8", errors="replace")
            return 200, cache_file.read_text(encoding="utf-8")

        url = self.full_url(path_or_url)
        encoded = urllib.parse.urlencode({k: str(v) for k, v in form_data.items()}).encode("utf-8")
        headers = dict(DEFAULT_HEADERS)
        if referer:
            headers["Referer"] = referer
        last_err: Optional[Exception] = None
        for attempt in range(6):
            self._throttle(global_pacing=True)
            req = urllib.request.Request(url, data=encoded, headers=headers, method="POST")
            try:
                with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                    status = resp.status
                    body = resp.read().decode("utf-8", errors="replace")
                if cache_file and (save_if_predicate is None or save_if_predicate(body)):
                    cache_file.parent.mkdir(parents=True, exist_ok=True)
                    if cache_file.suffix == ".gz":
                        cache_file.write_bytes(gzip.compress(body.encode("utf-8"), compresslevel=5))
                    else:
                        cache_file.write_text(body, encoding="utf-8")
                self._inc_stat("html_fetched")
                return status, body
            except urllib.error.HTTPError as e:
                if e.code in (404, 410):
                    return e.code, ""
                last_err = e
                if e.code in (429, 503):
                    self._inc_stat("rate_limits_429")
                    ra = e.headers.get("Retry-After") if e.headers else None
                    wait = float(ra) if (ra and ra.isdigit()) else min(60.0, 5.0 * (2 ** attempt))
                    self._trigger_cooldown(wait)
                    time.sleep(wait)
                else:
                    time.sleep(2.0 * (attempt + 1))
            except Exception as e:
                last_err = e
                time.sleep(2.0 * (attempt + 1))
        raise RuntimeError(f"Failed to POST {url} ({form_data}): {last_err}")

    def download_image(self, path_or_url: str) -> Optional[str]:
        """Download an image under /img/... to data/images/... Returns relative path under data/ or None."""
        if not path_or_url:
            return None
        rel = path_or_url.strip()
        if rel.startswith(BASE_URL):
            rel = rel[len(BASE_URL):]
        rel = rel.lstrip("/")
        if rel.startswith("img/sumo_data/"):
            local_rel = rel[len("img/sumo_data/"):]
        else:
            local_rel = rel
        dest = self.images_dir / local_rel
        if dest.exists() and dest.stat().st_size > 0 and not self.refresh:
            self._inc_stat("img_cache_hits")
            return f"images/{local_rel}"

        url = self.full_url(path_or_url)
        for attempt in range(3):
            self._throttle()
            req = urllib.request.Request(url, headers=DEFAULT_HEADERS)
            try:
                with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                    data = resp.read()
                if not data:
                    return None
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(data)
                self._inc_stat("img_fetched")
                return f"images/{local_rel}"
            except urllib.error.HTTPError as e:
                if e.code in (404, 410):
                    self._inc_stat("img_failed")
                    return None
                time.sleep(1.2 * (attempt + 1))
            except Exception:
                time.sleep(1.2 * (attempt + 1))
        self._inc_stat("img_failed")
        return None

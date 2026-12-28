# -*- coding: utf-8 -*-
"""Core helpers for the NetEase dynamic avatar tool.

The image conversion stays local. The NetEase login/upload flow follows the
same method as the web page, but skips /upload/img/op so the animation is not
flattened to a static JPEG.
"""
from __future__ import annotations

import base64
import io
import json
import os
import struct
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from typing import Any

from PIL import Image, UnidentifiedImageError
import qrcode
from qrcode.constants import ERROR_CORRECT_M


MAX_AVATAR_BYTES = 5 * 1024 * 1024
SAFE_AVATAR_BYTES = int(4.8 * 1024 * 1024)
DEFAULT_MAX_FRAMES = 27
ALLOWED_SIZES = (180, 240, 300)
ALLOWED_QUALITIES = (55, 65, 75, 85)


class AvatarError(Exception):
    """A user-facing conversion error."""


@dataclass
class PreparedAvatar:
    source_path: str
    source_name: str
    source_format: str
    source_width: int
    source_height: int
    source_frames: int
    source_duration_ms: int
    source_bytes: int
    target_size: int
    out_width: int
    out_height: int
    out_frames: int
    out_duration_ms: int
    out_bytes: int
    quality: int
    max_frames: int
    sampled: bool
    cropped: bool
    adjusted: bool
    data: bytes = field(repr=False)

    def public_info(self) -> dict[str, Any]:
        return {
            'source_path': self.source_path,
            'source_name': self.source_name,
            'source_format': self.source_format,
            'source_width': self.source_width,
            'source_height': self.source_height,
            'source_frames': self.source_frames,
            'source_duration_ms': self.source_duration_ms,
            'source_bytes': self.source_bytes,
            'target_size': self.target_size,
            'out_width': self.out_width,
            'out_height': self.out_height,
            'out_frames': self.out_frames,
            'out_duration_ms': self.out_duration_ms,
            'out_bytes': self.out_bytes,
            'quality': self.quality,
            'max_frames': self.max_frames,
            'sampled': self.sampled,
            'cropped': self.cropped,
            'adjusted': self.adjusted,
        }

    def preview_data_url(self) -> str:
        return 'data:image/webp;base64,' + base64.b64encode(self.data).decode('ascii')


def _read_durations(im: Image.Image, n_frames: int) -> list[int]:
    durations: list[int] = []
    for i in range(n_frames):
        im.seek(i)
        d = im.info.get('duration', 80)
        try:
            d = int(d)
        except (TypeError, ValueError):
            d = 80
        # A few GIFs claim 0 ms. 20 ms keeps the browser from dropping frames.
        durations.append(max(20, d))
    return durations


def _keep_indices(n_frames: int, max_frames: int) -> tuple[list[int], bool]:
    if n_frames <= max_frames:
        return list(range(n_frames)), False
    if max_frames <= 1:
        return [0], True
    raw = [round(i * (n_frames - 1) / (max_frames - 1)) for i in range(max_frames)]
    indices = sorted(set(raw))
    return indices, True


def _fold_durations(durations: list[int], indices: list[int]) -> list[int]:
    out: list[int] = []
    for j, start in enumerate(indices):
        end = indices[j + 1] if j + 1 < len(indices) else len(durations)
        out.append(sum(durations[start:end]))
    return out


def _encode_attempt(
    im: Image.Image,
    source_info: dict[str, Any],
    size: int,
    quality: int,
    max_frames: int,
    requested_size: int,
    requested_quality: int,
    requested_max_frames: int,
) -> PreparedAvatar:
    n_frames = source_info['source_frames']
    durations = source_info['source_durations']
    indices, sampled = _keep_indices(n_frames, max_frames)
    if len(indices) <= 1:
        raise AvatarError('源文件只有一帧，不是动图。')
    out_durations = _fold_durations(durations, indices)

    frames: list[Image.Image] = []
    cropped = False
    for idx in indices:
        im.seek(idx)
        frame = im.convert('RGBA')
        w, h = frame.size
        if w != h:
            side = min(w, h)
            left = (w - side) // 2
            top = (h - side) // 2
            frame = frame.crop((left, top, left + side, top + side))
            cropped = True
        if frame.size != (size, size):
            frame = frame.resize((size, size), Image.Resampling.LANCZOS)
        frames.append(frame)

    buf = io.BytesIO()
    frames[0].save(
        buf,
        format='WEBP',
        save_all=True,
        append_images=frames[1:],
        duration=out_durations,
        loop=0,
        quality=quality,
        method=4,
    )
    data = buf.getvalue()
    details = inspect_webp(data)
    if not details['animated']:
        raise AvatarError('生成的文件不是动画 WebP，已中止。')

    return PreparedAvatar(
        source_path=source_info['source_path'],
        source_name=source_info['source_name'],
        source_format=source_info['source_format'],
        source_width=source_info['source_width'],
        source_height=source_info['source_height'],
        source_frames=n_frames,
        source_duration_ms=source_info['source_duration_ms'],
        source_bytes=source_info['source_bytes'],
        target_size=size,
        out_width=size,
        out_height=size,
        out_frames=len(frames),
        out_duration_ms=sum(out_durations),
        out_bytes=len(data),
        quality=quality,
        max_frames=max_frames,
        sampled=sampled,
        cropped=cropped,
        adjusted=(
            size != requested_size
            or quality != requested_quality
            or max_frames != requested_max_frames
        ),
        data=data,
    )


def prepare_avatar(
    source_path: str,
    target_size: int = 240,
    quality: int = 75,
    max_frames: int = DEFAULT_MAX_FRAMES,
) -> PreparedAvatar:
    """Convert a GIF / animated WebP / APNG into an animated WebP avatar.

    The output is always square, because NetEase displays avatars in a circular
    frame. It is also automatically retried with lower settings if the result
    would be larger than the safe 5 MB limit.
    """
    if not os.path.isfile(source_path):
        raise AvatarError('找不到选择的文件。')
    if target_size not in ALLOWED_SIZES:
        target_size = 240
    if quality not in ALLOWED_QUALITIES:
        quality = 75
    max_frames = max(2, min(int(max_frames), DEFAULT_MAX_FRAMES))
    source_bytes = os.path.getsize(source_path)

    try:
        im = Image.open(source_path)
        im.load()
    except (UnidentifiedImageError, OSError) as e:
        raise AvatarError('无法读取这个图片文件：' + str(e)) from e

    n_frames = int(getattr(im, 'n_frames', 1) or 1)
    if n_frames <= 1:
        raise AvatarError('这个文件只有 1 帧，不是动图。请选择会动的 GIF、动画 WebP 或 APNG。')

    try:
        durations = _read_durations(im, n_frames)
    except Exception as e:
        raise AvatarError('读取动图帧信息失败：' + str(e)) from e

    source_info = {
        'source_path': source_path,
        'source_name': os.path.basename(source_path),
        'source_format': (im.format or '未知').upper(),
        'source_width': im.width,
        'source_height': im.height,
        'source_frames': n_frames,
        'source_duration_ms': sum(durations),
        'source_bytes': source_bytes,
        'source_durations': durations,
    }

    attempts = [
        (target_size, quality, max_frames),
        (target_size, min(quality, 65), max_frames),
        (min(target_size, 180), min(quality, 65), max_frames),
        (min(target_size, 180), min(quality, 55), min(max_frames, 18)),
        (min(target_size, 140), 50, min(max_frames, 12)),
    ]
    seen: set[tuple[int, int, int]] = set()
    for size, q, mf in attempts:
        mf = max(2, mf)
        if size not in ALLOWED_SIZES:
            size = min(ALLOWED_SIZES, key=lambda s: abs(s - size))
        key = (size, q, mf)
        if key in seen:
            continue
        seen.add(key)
        result = _encode_attempt(
            im, source_info, size, q, mf,
            target_size, quality, max_frames,
        )
        if result.out_bytes <= SAFE_AVATAR_BYTES:
            return result

    raise AvatarError(
        '动图压缩后仍然超过 5 MB。请换一张帧数更少或尺寸更小的动图。'
    )


def list_webp_chunks(data: bytes) -> list[tuple[str, int]]:
    if len(data) < 12 or data[:4] != b'RIFF' or data[8:12] != b'WEBP':
        raise ValueError('not a RIFF/WEBP file')
    chunks: list[tuple[str, int]] = []
    i = 12
    while i + 8 <= len(data):
        cid = data[i:i + 4].decode('latin1')
        size = struct.unpack('<I', data[i + 4:i + 8])[0]
        chunks.append((cid, size))
        i += 8 + size + (size & 1)
    return chunks


def inspect_webp(data: bytes) -> dict[str, Any]:
    try:
        chunks = list_webp_chunks(data)
    except ValueError:
        return {'is_webp': False, 'animated': False, 'frames': 0, 'chunks': {}}
    counts: dict[str, int] = {}
    for cid, _ in chunks:
        counts[cid] = counts.get(cid, 0) + 1
    frames = counts.get('ANMF', 0)
    return {
        'is_webp': True,
        'animated': bool(frames > 1 and counts.get('ANIM', 0) >= 1),
        'frames': frames,
        'chunks': counts,
        'bytes': len(data),
    }


def make_qr_data_url(content: str) -> str:
    qr = qrcode.QRCode(
        version=None,
        error_correction=ERROR_CORRECT_M,
        box_size=12,
        border=4,
    )
    qr.add_data(content)
    qr.make(fit=True)
    img = qr.make_image(fill_color='black', back_color='white')
    buf = io.BytesIO()
    img.save(buf, format='PNG')
    return 'data:image/png;base64,' + base64.b64encode(buf.getvalue()).decode('ascii')


def upload_bytes_to_nos(
    token: str,
    object_key: str,
    data: bytes,
    content_type: str = 'image/webp',
    timeout: int = 120,
    log=None,
) -> dict[str, Any]:
    """Upload raw bytes to NetEase NOS. No cookies are needed here."""
    if log is None:
        log = lambda *_args, **_kwargs: None
    bucket = 'yyimgs'
    hosts: list[str] = []
    for scheme in ('https', 'http'):
        try:
            u = f'{scheme}://wanproxy.127.net/lbs?version=1.0&bucketname={bucket}'
            with urllib.request.urlopen(u, timeout=15) as r:
                j = json.loads(r.read().decode('utf-8', 'replace'))
            for h in j.get('upload') or []:
                if not h.startswith('http'):
                    h = 'https://' + h
                hosts.append(h)
            if hosts:
                break
        except Exception as e:
            log('LBS 查询失败: %r' % (e,))
    hosts.append('https://nosup-hz1.127.net')

    last_error: Any = None
    for host in dict.fromkeys(hosts):
        url = f'{host}/{bucket}/{object_key}?offset=0&complete=true&version=1.0'
        req = urllib.request.Request(url, data=data, method='POST')
        req.add_header('x-nos-token', token)
        req.add_header('Content-Type', content_type)
        req.add_header('Content-Length', str(len(data)))
        req.add_header('User-Agent', 'Mozilla/5.0')
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                body = resp.read().decode('utf-8', 'replace')
                log('NOS upload HTTP %s' % resp.status)
                if resp.status != 200:
                    last_error = Exception('NOS HTTP %s' % resp.status)
                    continue
                try:
                    j = json.loads(body)
                    cb = j.get('callbackRetMsg') or ''
                    decoded = json.loads(base64.b64decode(cb).decode('utf-8'))
                    if decoded.get('code') != 200:
                        last_error = Exception('NOS callback code %s' % decoded.get('code'))
                        continue
                except Exception:
                    # Some nodes return a different body; an HTTP 200 is enough
                    # for the upload itself. The avatar step will verify the doc.
                    pass
                return {'ok': True, 'host': host, 'http': resp.status, 'body': body[:400]}
        except urllib.error.HTTPError as e:
            detail = e.read().decode('utf-8', 'replace')[:300]
            last_error = Exception('NOS HTTP %s: %s' % (e.code, detail))
            log('NOS upload HTTP %s: %s' % (e.code, detail[:120]))
        except Exception as e:
            last_error = e
            log('NOS upload 失败: %r' % (e,))
    return {'ok': False, 'error': str(last_error)}


def fetch_bytes(url: str, timeout: int = 30) -> bytes:
    req = urllib.request.Request(
        url,
        headers={
            'User-Agent': 'Mozilla/5.0',
            'Cache-Control': 'no-cache',
            'Pragma': 'no-cache',
        },
    )
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def verify_avatar_url(base_url: str, expected_frames: int) -> dict[str, Any]:
    """Check the original avatar and the common resized variants."""
    variants = [
        ('原图', ''),
        ('180×180', '?param=180y180'),
        ('140×140', '?param=140y140'),
        ('60×60', '?param=60y60'),
    ]
    results: list[dict[str, Any]] = []
    all_ok = True
    for label, suffix in variants:
        try:
            data = fetch_bytes(base_url + suffix)
            info = inspect_webp(data)
            ok = bool(info['animated'] and info['frames'] == expected_frames)
            results.append({
                'label': label,
                'ok': ok,
                'bytes': len(data),
                'frames': info['frames'],
                'animated': info['animated'],
                'is_webp': info['is_webp'],
            })
            if not ok:
                all_ok = False
        except Exception as e:
            results.append({
                'label': label,
                'ok': False,
                'error': str(e),
                'frames': 0,
                'animated': False,
                'is_webp': False,
            })
            all_ok = False
    return {
        'ok': all_ok,
        'frames': expected_frames,
        'variants': results,
    }

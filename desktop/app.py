# -*- coding: utf-8 -*-
"""网易云音乐动态头像工具

A small Windows desktop app that converts an animated GIF / WebP / APNG to an
animated WebP and sets it as the current NetEase Cloud Music account avatar,
without going through the web page's /upload/img/op re-encoder.
"""
from __future__ import annotations

import argparse
import copy
import ctypes
import itertools
import json
import logging
import os
import sys
import threading
import time
import traceback
import urllib.parse
import webbrowser
from logging.handlers import RotatingFileHandler
from pathlib import Path
from typing import Any

APP_NAME = '网易云音乐动态头像工具'
APP_VERSION = '1.0.0'
NETEASE_ORIGIN = 'https://music.163.com'
RISK_KEY = 'bd5d2f973ef74cd2a61325a412ae54d9'
WATCHMAN_PRODUCT = 'YD00000558929251'
WATCHMAN_SCRIPT = 'https://acstatic-dun.126.net/tool.min.js'
WEBVIEW2_DOWNLOAD = 'https://go.microsoft.com/fwlink/p/?LinkId=2124703'
PROJECT_URL = 'https://github.com/yuan-dev39/netease-dynamic-avatar'


def _app_data_dir() -> Path:
    base = os.environ.get('LOCALAPPDATA')
    if not base:
        base = str(Path.home() / 'AppData' / 'Local')
    return Path(base) / 'NetEaseDynamicAvatar'


APP_DATA = _app_data_dir()
LOG_DIR = APP_DATA / 'logs'
LOG_PATH = LOG_DIR / 'app.log'
DEFAULT_PROFILE = APP_DATA / 'webview2'
UI_HTML_PATH = Path(getattr(sys, '_MEIPASS', os.path.dirname(os.path.abspath(__file__)))) / 'ui.html'


def _early_stream_setup() -> None:
    """A windowed PyInstaller app has no console. Send stray prints to the log."""
    if not getattr(sys, 'frozen', False):
        return
    try:
        LOG_DIR.mkdir(parents=True, exist_ok=True)
        stream = open(LOG_PATH, 'a', encoding='utf-8', buffering=1)
        sys.stdout = stream
        sys.stderr = stream
    except Exception:
        pass


_early_stream_setup()

import webview  # noqa: E402

from avatar_core import (  # noqa: E402
    ALLOWED_QUALITIES,
    ALLOWED_SIZES,
    AvatarError,
    DEFAULT_MAX_FRAMES,
    MAX_AVATAR_BYTES,
    PreparedAvatar,
    inspect_webp,
    make_qr_data_url,
    prepare_avatar,
    upload_bytes_to_nos,
    verify_avatar_url,
)


def _setup_logging() -> logging.Logger:
    logger = logging.getLogger('netease_avatar')
    logger.setLevel(logging.INFO)
    logger.propagate = False
    if logger.handlers:
        return logger
    try:
        LOG_DIR.mkdir(parents=True, exist_ok=True)
        fh = RotatingFileHandler(
            LOG_PATH, maxBytes=2 * 1024 * 1024, backupCount=2, encoding='utf-8'
        )
        fh.setFormatter(logging.Formatter('%(asctime)s %(levelname)s %(message)s'))
        logger.addHandler(fh)
    except Exception:
        pass
    if not getattr(sys, 'frozen', False):
        sh = logging.StreamHandler(sys.stderr)
        sh.setFormatter(logging.Formatter('%(levelname)s %(message)s'))
        logger.addHandler(sh)
    return logger


LOG = _setup_logging()


class WorkerError(Exception):
    pass


class ApiError(Exception):
    def __init__(self, message: str, code: Any = None, payload: Any = None):
        super().__init__(message)
        self.code = code
        self.payload = payload


def _friendly_error(exc: BaseException) -> str:
    if isinstance(exc, (AvatarError, ApiError, WorkerError)):
        return str(exc)
    if isinstance(exc, TimeoutError):
        return '连接超时，请检查网络后重试。'
    return '操作失败：' + (str(exc) or exc.__class__.__name__)


def _display_size(n: int | float) -> str:
    if n >= 1024 * 1024:
        return f'{n / 1024 / 1024:.2f} MB'
    if n >= 1024:
        return f'{n / 1024:.1f} KB'
    return f'{int(n)} B'


def _webview2_runtime_installed() -> bool:
    """Check the evergreen WebView2 runtime without starting WebView2."""
    roots = []
    pf86 = os.environ.get('ProgramFiles(x86)')
    pf = os.environ.get('ProgramFiles')
    local = os.environ.get('LOCALAPPDATA')
    if pf86:
        roots.append(Path(pf86) / 'Microsoft' / 'EdgeWebView' / 'Application')
    if pf:
        roots.append(Path(pf) / 'Microsoft' / 'EdgeWebView' / 'Application')
    if local:
        roots.append(Path(local) / 'Microsoft' / 'EdgeWebView' / 'Application')
    for root in roots:
        try:
            if root.is_dir():
                for child in root.iterdir():
                    if child.is_dir() and (child / 'msedgewebview2.exe').is_file():
                        return True
        except OSError:
            continue
    try:
        import winreg

        candidates = [
            (winreg.HKEY_LOCAL_MACHINE, r'SOFTWARE\WOW6432Node\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}'),
            (winreg.HKEY_LOCAL_MACHINE, r'SOFTWARE\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}'),
            (winreg.HKEY_CURRENT_USER, r'Software\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}'),
        ]
        for hive, subkey in candidates:
            try:
                with winreg.OpenKey(hive, subkey) as k:
                    pv, _ = winreg.QueryValueEx(k, 'pv')
                    if pv and pv != '0.0.0.0':
                        return True
            except OSError:
                pass
    except Exception:
        pass
    return False


def _message_box(message: str, title: str = APP_NAME, flags: int = 0x10) -> int:
    try:
        return int(ctypes.windll.user32.MessageBoxW(None, message, title, flags))
    except Exception:
        return 0


_SINGLE_MUTEX = None


def _acquire_single_instance() -> bool:
    global _SINGLE_MUTEX
    try:
        kernel32 = ctypes.windll.kernel32
        _SINGLE_MUTEX = kernel32.CreateMutexW(None, False, 'Local\\NetEaseDynamicAvatarTool')
        return kernel32.GetLastError() != 183
    except Exception:
        return True


def _read_ui_html() -> str:
    with open(UI_HTML_PATH, 'r', encoding='utf-8') as f:
        return f.read()


class Controller:
    """The object exposed to the local UI as window.pywebview.api."""

    def __init__(self, profile_dir: str):
        self._profile_dir = profile_dir
        self._main_window: Any = None
        self._worker_window: Any = None
        self._lock = threading.RLock()
        self._login_lock = threading.Lock()
        self._prepare_lock = threading.Lock()
        self._worker_lock = threading.RLock()
        self._closing = threading.Event()
        self._req_ids = itertools.count(1)
        self._login_seq = 0
        self._login_cancel: threading.Event | None = None
        self._qr_data_url = ''
        self._prepared: PreparedAvatar | None = None
        self._bootstrapping = False
        self._operation_thread: threading.Thread | None = None
        self._state: dict[str, Any] = {
            'version': APP_VERSION,
            'account': None,
            'account_checked': False,
            'startup_error': '',
            'worker_ready': False,
            'login': {'state': 'idle', 'message': ''},
            'file': None,
            'operation': {
                'state': 'idle',
                'message': '',
                'progress': 0,
                'result': None,
                'error': '',
            },
        }

    # ------------------------------------------------------------------ windows
    def _attach(self, main_window: Any, worker_window: Any) -> None:
        self._main_window = main_window
        self._worker_window = worker_window

    def _on_main_closed(self) -> None:
        self._closing.set()
        self._cancel_login()

        def close_worker() -> None:
            try:
                if self._worker_window is not None:
                    self._worker_window.destroy()
            except Exception:
                LOG.exception('关闭后台窗口失败')

        # Let the already-closed main form finish first; the last window
        # closing is what makes pywebview leave its WinForms loop.
        threading.Thread(target=close_worker, daemon=True).start()

    # ------------------------------------------------------------------ state
    def _snapshot(self) -> dict[str, Any]:
        with self._lock:
            return copy.deepcopy(self._state)

    def get_state(self) -> dict[str, Any]:
        return self._snapshot()

    def get_preview(self) -> dict[str, Any]:
        with self._lock:
            prepared = self._prepared
        if not prepared:
            return {'ok': False}
        return {'ok': True, 'preview': prepared.preview_data_url()}

    def get_qr(self) -> dict[str, Any]:
        with self._lock:
            if not self._qr_data_url:
                return {'ok': False}
            return {
                'ok': True,
                'qr': self._qr_data_url,
                'seq': self._login_seq,
                'login': copy.deepcopy(self._state['login']),
            }

    # ------------------------------------------------------------------ worker
    def _eval_worker(self, script: str, timeout: float = 20.0) -> Any:
        if self._worker_window is None:
            raise WorkerError('网易云组件尚未启动。')
        event = getattr(self._worker_window.events, '_pywebviewready', None)
        if event is not None:
            if not event.wait(timeout):
                raise WorkerError('网易云组件加载超时。')
        with self._worker_lock:
            try:
                return self._worker_window.evaluate_js(script)
            except Exception as e:
                LOG.exception('worker evaluate_js failed')
                raise WorkerError('网易云组件暂时不可用：' + str(e)) from e

    def _ensure_worker_loaded(self, timeout: float = 35.0) -> bool:
        if self._worker_window is None:
            return False
        deadline = time.time() + timeout
        last_err: Any = None
        while time.time() < deadline and not self._closing.is_set():
            try:
                self._eval_worker('document.readyState', timeout=min(8.0, max(1.0, deadline - time.time())))
                href = self._eval_worker('location.href', timeout=5.0)
                ready = self._eval_worker('document.readyState', timeout=5.0)
                if isinstance(href, str) and href.startswith(('https://music.163.com', 'http://music.163.com')):
                    if ready in ('interactive', 'complete'):
                        with self._lock:
                            self._state['worker_ready'] = True
                        return True
            except Exception as e:
                last_err = e
            time.sleep(0.4)
        if last_err:
            LOG.warning('worker not ready: %s', last_err)
        return False

    def _worker_fetch(
        self,
        path: str,
        method: str = 'GET',
        form: dict[str, Any] | None = None,
        timeout: float = 30.0,
    ) -> dict[str, Any]:
        if not self._ensure_worker_loaded(30.0):
            raise WorkerError('网易云页面还没有加载完成，请稍后重试。')
        last_error = ''
        for _attempt in range(2):
            LOG.debug('worker fetch start %s attempt=%s', path.split('?')[0], _attempt + 1)
            req_id = next(self._req_ids)
            opts: dict[str, Any] = {
                'method': method,
                'credentials': 'include',
                'cache': 'no-store',
            }
            if form is not None:
                opts['headers'] = {'Content-Type': 'application/x-www-form-urlencoded'}
                opts['body'] = urllib.parse.urlencode(form)
            script = (
                '(function(){var id=%d;window.__na_results=window.__na_results||{};'
                'window.__na_results[id]=null;'
                'fetch(%s,%s).then(function(r){return r.text().then(function(t){'
                'window.__na_results[id]=JSON.stringify({status:r.status,text:t});'
                '});}).catch(function(e){'
                'window.__na_results[id]=JSON.stringify({error:String(e)});'
                '});return "started";})()'
            ) % (req_id, json.dumps(path), json.dumps(opts))
            self._eval_worker(script, timeout=20.0)
            deadline = time.time() + timeout
            while time.time() < deadline and not self._closing.is_set():
                raw = self._eval_worker(
                    f'window.__na_results && window.__na_results[{req_id}]',
                    timeout=10.0,
                )
                if raw:
                    try:
                        data = json.loads(raw) if isinstance(raw, str) else raw
                    except (TypeError, json.JSONDecodeError):
                        data = {'error': '网易云返回了无法解析的数据'}
                    if data.get('error'):
                        last_error = str(data.get('error'))
                        break
                    if 'text' in data:
                        LOG.debug('worker fetch done %s status=%s', path.split('?')[0], data.get('status'))
                        return data
                time.sleep(0.12)
            if last_error:
                LOG.warning('worker fetch retry (%s): %s', path, last_error)
        raise WorkerError(last_error or '网易云接口没有响应，请检查网络后重试。')

    def _worker_json(
        self,
        path: str,
        method: str = 'GET',
        form: dict[str, Any] | None = None,
        timeout: float = 30.0,
    ) -> dict[str, Any]:
        data = self._worker_fetch(path, method=method, form=form, timeout=timeout)
        text = data.get('text', '')
        try:
            j = json.loads(text)
        except Exception as e:
            raise ApiError('网易云返回了无法解析的数据。', payload=text[:300]) from e
        if not isinstance(j, dict):
            raise ApiError('网易云返回了异常数据。')
        return j

    def _fetch_account(self) -> dict[str, Any] | None:
        j = self._worker_json('/api/nuser/account/get')
        if j.get('code') != 200:
            return None
        profile = j.get('profile') or j.get('account') or {}
        if not profile.get('userId'):
            return None
        return {
            'userId': profile.get('userId'),
            'nickname': profile.get('nickname') or '',
            'avatarUrl': profile.get('avatarUrl') or '',
            'avatarImgId': profile.get('avatarImgId'),
        }

    def _set_account(self, account: dict[str, Any] | None) -> None:
        with self._lock:
            self._state['account'] = account
            self._state['account_checked'] = True
            self._state['startup_error'] = ''

    # ------------------------------------------------------------------ bootstrap
    def _bootstrap(self) -> None:
        self._bootstrap_worker(reload_page=False)

    def _bootstrap_worker(self, reload_page: bool) -> None:
        if self._bootstrapping:
            return
        self._bootstrapping = True
        try:
            if not self._ensure_worker_loaded(45.0):
                with self._lock:
                    self._state['account_checked'] = True
                    self._state['startup_error'] = '无法连接网易云音乐页面。请检查网络后重试。'
                    self._state['worker_ready'] = False
                return
            if reload_page:
                try:
                    self._worker_window.load_url(NETEASE_ORIGIN + '/')
                    time.sleep(3)
                    self._ensure_worker_loaded(30.0)
                except Exception:
                    LOG.exception('reload worker failed')
            try:
                account = self._fetch_account()
                with self._lock:
                    self._state['account'] = account
                    self._state['account_checked'] = True
                    self._state['startup_error'] = ''
                    self._state['worker_ready'] = True
                    if account:
                        self._state['login'] = {'state': 'success', 'message': '已登录'}
            except Exception as e:
                LOG.exception('account check failed')
                with self._lock:
                    self._state['account_checked'] = True
                    self._state['startup_error'] = _friendly_error(e)
        finally:
            self._bootstrapping = False

    def retry_worker(self) -> dict[str, Any]:
        with self._lock:
            self._state['account_checked'] = False
            self._state['startup_error'] = ''
            self._state['worker_ready'] = False
        threading.Thread(target=self._bootstrap_worker, args=(True,), daemon=True).start()
        return {'ok': True}

    # ------------------------------------------------------------------ file
    def _operation_busy(self) -> bool:
        with self._lock:
            return self._state['operation']['state'] == 'working'

    def _load_file(self, path: str, size: int, quality: int) -> dict[str, Any]:
        if self._operation_busy():
            return {'ok': False, 'error': '正在更换头像，请稍候再选择新文件。'}
        if size not in ALLOWED_SIZES:
            size = 240
        if quality not in ALLOWED_QUALITIES:
            quality = 75
        try:
            with self._prepare_lock:
                prepared = prepare_avatar(path, target_size=size, quality=quality)
        except Exception as e:
            LOG.exception('prepare_avatar failed')
            return {'ok': False, 'error': _friendly_error(e)}
        with self._lock:
            self._prepared = prepared
            self._state['file'] = prepared.public_info()
            self._state['operation'] = {
                'state': 'idle', 'message': '', 'progress': 0, 'result': None, 'error': ''
            }
        return {
            'ok': True,
            'info': prepared.public_info(),
            'preview': prepared.preview_data_url(),
        }

    def choose_file(self, size: int = 240, quality: int = 75) -> dict[str, Any]:
        if self._operation_busy():
            return {'ok': False, 'error': '正在更换头像，请稍候再选择新文件。'}
        try:
            paths = self._main_window.create_file_dialog(
                webview.FileDialog.OPEN,
                allow_multiple=False,
                file_types=(
                    '动图文件 (*.gif;*.webp;*.apng;*.png)',
                    '所有文件 (*.*)',
                ),
            )
        except Exception as e:
            LOG.exception('file dialog failed')
            return {'ok': False, 'error': '打开文件选择器失败：' + str(e)}
        if not paths:
            return {'ok': False, 'cancelled': True}
        return self._load_file(paths[0], int(size), int(quality))

    def reconvert(self, size: int, quality: int) -> dict[str, Any]:
        with self._lock:
            prepared = self._prepared
        if not prepared:
            return {'ok': False, 'error': '请先选择一张动图。'}
        return self._load_file(prepared.source_path, int(size), int(quality))

    # ------------------------------------------------------------------ login
    def _cancel_login(self) -> None:
        with self._lock:
            self._login_seq += 1
            if self._login_cancel is not None:
                self._login_cancel.set()
                self._login_cancel = None
            self._qr_data_url = ''

    def _login_set(self, seq: int, state: str, message: str) -> bool:
        with self._lock:
            if seq != self._login_seq:
                return False
            self._state['login'] = {'state': state, 'message': message}
            return True

    def start_login(self) -> dict[str, Any]:
        with self._login_lock:
            with self._lock:
                if self._state.get('account'):
                    return {'ok': False, 'error': '当前已经登录。'}
                if self._closing.is_set():
                    return {'ok': False, 'error': '应用正在关闭。'}
                self._login_seq += 1
                seq = self._login_seq
                if self._login_cancel is not None:
                    self._login_cancel.set()
                cancel = threading.Event()
                self._login_cancel = cancel
                self._qr_data_url = ''
                self._state['login'] = {'state': 'starting', 'message': '正在获取二维码…'}
            LOG.info('start_login begin seq=%s', seq)
            try:
                if not self._ensure_worker_loaded(30.0):
                    raise WorkerError('网易云页面还没有加载完成，请稍后重试。')
                LOG.info('start_login worker ready seq=%s', seq)
                j = self._worker_json(
                    '/api/login/qrcode/unikey?type=1&timestamp=' + str(int(time.time() * 1000))
                )
                LOG.info('start_login unikey code=%s seq=%s', j.get('code'), seq)
                if j.get('code') != 200 or not j.get('unikey'):
                    raise ApiError(j.get('message') or '获取登录二维码失败。', code=j.get('code'))
                key = str(j['unikey'])
                qr = make_qr_data_url('https://music.163.com/login?codekey=' + key)
                LOG.info('start_login qr ready seq=%s', seq)
                with self._lock:
                    if seq != self._login_seq:
                        return {'ok': False, 'error': '登录请求已被新的请求替代。'}
                    self._qr_data_url = qr
                    self._state['login'] = {'state': 'awaiting', 'message': '等待扫码'}
                thread = threading.Thread(
                    target=self._login_poll, args=(seq, key, cancel), daemon=True
                )
                self._login_thread = thread
                thread.start()
                return {'ok': True, 'qr': qr, 'seq': seq, 'message': '等待扫码'}
            except Exception as e:
                LOG.exception('start_login failed')
                if seq == self._login_seq:
                    with self._lock:
                        self._state['login'] = {'state': 'error', 'message': _friendly_error(e)}
                return {'ok': False, 'error': _friendly_error(e)}

    def _login_poll(self, seq: int, key: str, cancel: threading.Event) -> None:
        url = '/api/login/qrcode/client/login?type=1&key=' + urllib.parse.quote(key)
        deadline = time.time() + 360
        errors = 0
        last_state = 'awaiting'
        while time.time() < deadline and not cancel.is_set() and not self._closing.is_set():
            with self._lock:
                if seq != self._login_seq:
                    return
            try:
                r = self._worker_fetch(url + '&timestamp=' + str(int(time.time() * 1000)))
                errors = 0
                try:
                    j = json.loads(r.get('text', ''))
                except Exception:
                    raise ApiError('网易云登录接口返回了异常数据。')
                code = j.get('code')
                message = j.get('message') or ''
                if code == 802:
                    if last_state != 'scanned':
                        if not self._login_set(seq, 'scanned', '已扫码，请在手机上确认登录'):
                            return
                        last_state = 'scanned'
                elif code == 803:
                    try:
                        account = self._fetch_account()
                    except Exception:
                        LOG.exception('fetch account after login failed')
                        account = None
                    with self._lock:
                        if seq != self._login_seq:
                            return
                        if account:
                            self._state['account'] = account
                            self._state['account_checked'] = True
                            self._state['startup_error'] = ''
                            self._state['login'] = {'state': 'success', 'message': '登录成功'}
                        else:
                            self._state['login'] = {
                                'state': 'error', 'message': '登录成功但读取账号信息失败，请重试。'
                            }
                        self._qr_data_url = ''
                    return
                elif code == 800:
                    self._login_set(seq, 'expired', '二维码已过期，请点击刷新。')
                    with self._lock:
                        if seq == self._login_seq:
                            self._qr_data_url = ''
                    return
                elif code == 8821:
                    self._login_set(
                        seq, 'risk',
                        message or '网易云安全风控拦截了这次扫码，请点击刷新二维码重试。',
                    )
                    with self._lock:
                        if seq == self._login_seq:
                            self._qr_data_url = ''
                    return
            except Exception as e:
                errors += 1
                LOG.warning('login poll error (%s/%s): %s', errors, 5, e)
                if errors >= 5:
                    self._login_set(seq, 'error', _friendly_error(e))
                    return
            time.sleep(1.5)
        if not cancel.is_set() and not self._closing.is_set():
            self._login_set(seq, 'expired', '二维码已过期，请点击刷新。')

    def logout(self) -> dict[str, Any]:
        self._cancel_login()
        try:
            self._worker_fetch('/api/logout', method='POST', timeout=20.0)
        except Exception as e:
            LOG.warning('logout API failed: %s', e)
        try:
            self._worker_window.clear_cookies()
        except Exception:
            LOG.warning('clear cookies failed', exc_info=True)
        with self._lock:
            self._state['account'] = None
            self._state['account_checked'] = True
            self._state['login'] = {'state': 'idle', 'message': ''}
            self._state['operation'] = {
                'state': 'idle', 'message': '', 'progress': 0, 'result': None, 'error': ''
            }
            self._qr_data_url = ''
        return {'ok': True}

    # ------------------------------------------------------------------ upload
    def _op_set(self, state: str, message: str, progress: int,
                result: dict[str, Any] | None = None, error: str = '') -> None:
        with self._lock:
            self._state['operation'] = {
                'state': state,
                'message': message,
                'progress': progress,
                'result': result,
                'error': error,
            }

    def start_upload(self) -> dict[str, Any]:
        with self._lock:
            if self._state['operation']['state'] == 'working':
                return {'ok': False, 'error': '正在更换头像，请稍候。'}
            prepared = self._prepared
            account = self._state.get('account')
            if not prepared:
                return {'ok': False, 'error': '请先选择一张动图。'}
            if not account:
                return {'ok': False, 'error': '请先登录网易云音乐。'}
            self._state['operation'] = {
                'state': 'working',
                'message': '准备上传…',
                'progress': 5,
                'result': None,
                'error': '',
            }
        thread = threading.Thread(target=self._upload_worker, args=(prepared,), daemon=True)
        self._operation_thread = thread
        thread.start()
        return {'ok': True}

    def _alloc_upload_token(self) -> dict[str, Any]:
        form = {
            'filename': 'a.jpg',
            'ext': 'jpg',
            'type': 'image',
            'bucket': 'yyimgs',
            'local': 'false',
            'nos_product': '0',
            'return_body': json.dumps({'code': 200, 'size': '$(ObjectSize)'}),
        }
        j = self._worker_json('/api/nos/token/alloc', method='POST', form=form, timeout=30.0)
        if j.get('code') != 200:
            raise ApiError(
                j.get('message') or '获取上传凭证失败。', code=j.get('code'), payload=j
            )
        result = j.get('result') or {}
        if not result.get('token') or not result.get('objectKey') or not result.get('docId'):
            raise ApiError('上传凭证缺少必要字段，请重试。')
        return result

    def _get_check_token(self) -> str:
        script = (
            '(function(){'
            'window.__na_token=null;'
            'var K=%s,P=%s,S=%s;'
            'function fire(){try{window.WM.getToken(K,function(t){'
            'window.__na_token=t?("TOKEN:"+t):"ERR:empty";});}'
            'catch(e){window.__na_token="ERR:"+e;}}'
            'if(window.WM&&window.WM.getToken){fire();}else{'
            'var existing=document.querySelector("script[src*=tool.min.js]");'
            'if(!existing){var s=document.createElement("script");s.src=S;'
            's.onload=function(){try{initWatchman({productNumber:P,onload:function(inst){'
            'window.WM=inst;}});}catch(e){window.__na_token="ERR:"+e;}};'
            's.onerror=function(){window.__na_token="ERR:script";};'
            '(document.head||document.documentElement).appendChild(s);}'
            'var iv=setInterval(function(){if(window.WM&&window.WM.getToken){'
            'clearInterval(iv);fire();}},400);'
            'setTimeout(function(){if(!window.__na_token)window.__na_token="ERR:timeout";},38000);'
            '}return "started";})()'
        ) % (json.dumps(RISK_KEY), json.dumps(WATCHMAN_PRODUCT), json.dumps(WATCHMAN_SCRIPT))
        self._eval_worker(script, timeout=20.0)
        deadline = time.time() + 45
        while time.time() < deadline and not self._closing.is_set():
            raw = self._eval_worker('window.__na_token', timeout=10.0)
            if isinstance(raw, str) and raw:
                if raw.startswith('TOKEN:'):
                    token = raw[len('TOKEN:'):]
                    if len(token) > 50:
                        return token
                    raise ApiError('获取安全令牌失败，请重试。')
                if raw.startswith('ERR:'):
                    raise ApiError('获取安全令牌失败：' + raw[4:])
            time.sleep(0.3)
        raise ApiError('获取安全令牌超时，可能网易云风控已更新，请稍后重试。')

    def _set_avatar(self, doc_id: Any, check_token: str) -> dict[str, Any]:
        form = {'imgid': str(doc_id), 'checkToken': check_token}
        j = self._worker_json(
            '/api/user/avatar/upload/v1', method='POST', form=form, timeout=40.0
        )
        if j.get('code') != 200:
            raise ApiError(j.get('message') or '设置头像失败。', code=j.get('code'), payload=j)
        return j

    def _upload_worker(self, prepared: PreparedAvatar) -> None:
        try:
            self._op_set('working', '正在申请上传凭证…', 15)
            alloc = self._alloc_upload_token()
            token = alloc['token']
            object_key = alloc['objectKey']
            doc_id = alloc['docId']
            LOG.info('alloc ok docId=%s', doc_id)

            self._op_set('working', '正在上传动图…', 35)
            up = upload_bytes_to_nos(
                token, object_key, prepared.data, content_type='image/webp', log=LOG.info
            )
            if not up.get('ok'):
                self._op_set('working', '上传失败，正在重新申请并重试…', 42)
                alloc = self._alloc_upload_token()
                token = alloc['token']
                object_key = alloc['objectKey']
                doc_id = alloc['docId']
                up = upload_bytes_to_nos(
                    token, object_key, prepared.data, content_type='image/webp', log=LOG.info
                )
            if not up.get('ok'):
                raise AvatarError('图片上传失败：' + str(up.get('error') or '未知错误'))

            self._op_set('working', '正在获取安全令牌…', 60)
            check_token = self._get_check_token()

            self._op_set('working', '正在设置头像…', 74)
            res = self._set_avatar(doc_id, check_token)
            url = str(res.get('url') or '')
            if not url:
                raise ApiError('头像上传成功但服务器没有返回头像地址。')
            if url.startswith('//'):
                url = 'https:' + url
            LOG.info('avatar set ok docId=%s url=%s', doc_id, url)

            self._op_set('working', '正在回读字节，校验动画帧…', 88)
            verify = verify_avatar_url(url, prepared.out_frames)
            if not verify.get('ok'):
                # One short retry is cheap and handles CDN propagation delays.
                time.sleep(1.2)
                verify = verify_avatar_url(url, prepared.out_frames)
            if not verify.get('ok'):
                failed = [
                    f"{v.get('label')}（{v.get('frames', 0)} 帧）"
                    for v in verify.get('variants', []) if not v.get('ok')
                ]
                raise AvatarError(
                    '头像已提交，但回读校验未通过：' + ('、'.join(failed) or '未检测到动画')
                )

            time.sleep(0.5)
            try:
                account = self._fetch_account()
            except Exception:
                LOG.exception('post-upload account check failed')
                account = None
            with self._lock:
                if account:
                    self._state['account'] = account
                    self._state['account_checked'] = True
                elif self._state.get('account'):
                    cached = copy.deepcopy(self._state['account'])
                    cached['avatarUrl'] = url
                    if str(doc_id).isdigit():
                        cached['avatarImgId'] = int(doc_id)
                    self._state['account'] = cached
                    account = cached
                nickname = (account or {}).get('nickname') or ''
                result = {
                    'avatar_url': url,
                    'nickname': nickname,
                    'frames': prepared.out_frames,
                    'out_bytes': prepared.out_bytes,
                    'out_width': prepared.out_width,
                    'variants': verify.get('variants', []),
                    'account_updated': bool(account),
                }
            self._op_set('success', '头像已成功更换', 100, result=result)
        except Exception as e:
            LOG.exception('upload failed')
            self._op_set('error', '更换失败', 0, error=_friendly_error(e))

    # ------------------------------------------------------------------ misc
    def open_logs(self) -> dict[str, Any]:
        try:
            os.makedirs(LOG_DIR, exist_ok=True)
            os.startfile(str(LOG_DIR))  # type: ignore[attr-defined]
            return {'ok': True}
        except Exception as e:
            return {'ok': False, 'error': str(e)}


# ---------------------------------------------------------------------- CLI modes
def _default_report_path() -> str:
    APP_DATA.mkdir(parents=True, exist_ok=True)
    return str(APP_DATA / 'selftest-report.json')


def _run_selftest(src: str | None, report_path: str) -> int:
    result: dict[str, Any] = {'ok': False, 'version': APP_VERSION}
    try:
        if not src:
            from PIL import Image
            import tempfile

            temp_dir = tempfile.mkdtemp(prefix='netease-avatar-selftest-')
            src = os.path.join(temp_dir, 'selftest.gif')
            frames = [
                Image.new('RGB', (120, 120), (194, 12, 12)),
                Image.new('RGB', (120, 120), (20, 30, 60)),
            ]
            frames[0].save(
                src, format='GIF', save_all=True, append_images=frames[1:],
                duration=[200, 200], loop=0,
            )
        prepared = prepare_avatar(src, target_size=240, quality=75)
        info = prepared.public_info()
        report = {
            'ok': True,
            'version': APP_VERSION,
            'info': info,
            'webp': inspect_webp(prepared.data),
            'qr_data_url_length': len(make_qr_data_url('https://music.163.com/login?codekey=selftest')),
        }
        result.update(report)
    except Exception as e:
        result['error'] = _friendly_error(e)
        result['traceback'] = traceback.format_exc()
    try:
        with open(report_path, 'w', encoding='utf-8') as f:
            json.dump(result, f, ensure_ascii=False, indent=2)
    except Exception:
        return 1
    return 0 if result.get('ok') else 1


def _run_smoke(report_path: str, profile_dir: str) -> int:
    """Hidden-window test for the packaged WebView2 + pythonnet stack."""
    import tempfile

    result: dict[str, Any] = {'ok': False, 'version': APP_VERSION}
    temp_profile = None
    if not profile_dir:
        temp_profile = tempfile.mkdtemp(prefix='netease-avatar-smoke-')
        profile_dir = temp_profile
    os.makedirs(profile_dir, exist_ok=True)

    windows: dict[str, Any] = {}
    controller = Controller(profile_dir)

    def test() -> None:
        try:
            if not controller._ensure_worker_loaded(45.0):
                raise WorkerError('worker page did not load')
            result['href'] = controller._eval_worker('location.href')
            result['ready'] = controller._eval_worker('document.readyState')
            account = controller._worker_json('/api/nuser/account/get')
            result['account_code'] = account.get('code')
            unikey = controller._worker_json(
                '/api/login/qrcode/unikey?type=1&timestamp=' + str(int(time.time() * 1000))
            )
            result['unikey_code'] = unikey.get('code')
            result['qr_len'] = len(
                make_qr_data_url('https://music.163.com/login?codekey='
                                 + str(unikey.get('unikey') or 'selftest'))
            )
            tok = controller._get_check_token()
            result['check_token_len'] = len(tok)
            result['ok'] = True
        except Exception as e:
            result['error'] = _friendly_error(e)
            result['traceback'] = traceback.format_exc()
        finally:
            try:
                for w in list(windows.values()):
                    w.destroy()
            except Exception:
                pass
            try:
                with open(report_path, 'w', encoding='utf-8') as f:
                    json.dump(result, f, ensure_ascii=False, indent=2)
            except Exception:
                pass

    main_window = webview.create_window('smoke-main', html='<h1>smoke</h1>', hidden=True)
    worker_window = webview.create_window(
        'smoke-worker', NETEASE_ORIGIN + '/', hidden=True, width=1000, height=800
    )
    windows['main'] = main_window
    windows['worker'] = worker_window
    controller._attach(main_window, worker_window)
    try:
        webview.start(
            func=test,
            gui='edgechromium',
            private_mode=False,
            storage_path=profile_dir,
            debug=False,
        )
    except Exception as e:
        result['error'] = _friendly_error(e)
        result['traceback'] = traceback.format_exc()
        try:
            with open(report_path, 'w', encoding='utf-8') as f:
                json.dump(result, f, ensure_ascii=False, indent=2)
        except Exception:
            pass
    finally:
        if temp_profile:
            import shutil
            try:
                shutil.rmtree(temp_profile, ignore_errors=True)
            except Exception:
                pass
    return 0 if result.get('ok') else 1


def run_gui(profile_dir: str) -> int:
    if not _webview2_runtime_installed():
        answer = ctypes.windll.user32.MessageBoxW(
            None,
            '缺少 Microsoft Edge WebView2 Runtime，这是显示工具界面所必需的组件。\n\n'
            'Windows 10/11 一般已自带；如果没有，请点击“是”打开微软官方下载页面。',
            APP_NAME,
            0x04 | 0x30,
        )
        if answer == 6:
            webbrowser.open(WEBVIEW2_DOWNLOAD)
        return 1

    if not _acquire_single_instance():
        _message_box('工具已经打开，请切换到已打开的窗口。', APP_NAME, 0x40)
        return 0

    try:
        os.makedirs(profile_dir, exist_ok=True)
    except Exception as e:
        _message_box('无法创建本地数据目录：\n' + str(e), APP_NAME)
        return 1

    controller = Controller(profile_dir)
    try:
        html = _read_ui_html()
    except Exception as e:
        _message_box('无法读取界面文件：\n' + str(e), APP_NAME)
        return 1

    try:
        main_window = webview.create_window(
            APP_NAME,
            html=html,
            js_api=controller,
            width=980,
            height=800,
            min_size=(860, 640),
            background_color='#f4f5f7',
            text_select=False,
            resizable=True,
        )
        worker_window = webview.create_window(
            'netease-worker',
            NETEASE_ORIGIN + '/',
            hidden=True,
            width=1100,
            height=820,
            text_select=False,
        )
        controller._attach(main_window, worker_window)
        main_window.events.closed += controller._on_main_closed
        # Development-only hook: set this environment variable to inspect the
        # embedded pages with Chrome DevTools Protocol. Normal launches never
        # open a debugging port.
        debug_port = os.environ.get('NETEASE_AVATAR_REMOTE_DEBUG_PORT')
        if debug_port:
            try:
                webview.settings['REMOTE_DEBUGGING_PORT'] = int(debug_port)
            except Exception:
                LOG.warning('invalid NETEASE_AVATAR_REMOTE_DEBUG_PORT')
        webview.start(
            func=controller._bootstrap,
            gui='edgechromium',
            private_mode=False,
            storage_path=profile_dir,
            debug=False,
        )
        return 0
    except Exception as e:
        LOG.exception('GUI failed')
        _message_box(
            '工具启动失败：\n' + str(e) +
            '\n\n请确认已安装 Microsoft Edge WebView2 Runtime，或查看日志：\n' + str(LOG_PATH),
            APP_NAME,
        )
        return 1


def main() -> int:
    parser = argparse.ArgumentParser(add_help=False)
    parser.add_argument('--selftest', nargs='*')
    parser.add_argument('--smoke', nargs='*')
    parser.add_argument('--profile', default=None)
    args, _unknown = parser.parse_known_args()

    if args.selftest is not None:
        src = args.selftest[0] if len(args.selftest) >= 1 and args.selftest[0] else None
        report = args.selftest[1] if len(args.selftest) >= 2 else _default_report_path()
        return _run_selftest(src, report)
    if args.smoke is not None:
        report = args.smoke[0] if len(args.smoke) >= 1 else _default_report_path() + '.smoke.json'
        return _run_smoke(report, args.profile or '')

    profile_dir = args.profile or str(DEFAULT_PROFILE)
    return run_gui(profile_dir)


if __name__ == '__main__':
    sys.exit(main())

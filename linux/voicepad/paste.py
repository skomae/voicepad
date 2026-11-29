"""Types finished notes into whichever app has focus.

On Wayland an app can't send keystrokes to other windows, and GNOME only lets
the focused app set the clipboard, so a Flatpak "paste" has to go through the
RemoteDesktop portal: GNOME asks once, and the restore token it hands back
lets later launches skip the question. Text is typed as key symbols, which
also works in terminals (where Ctrl+V doesn't paste).
"""

import threading
import time
import uuid
from typing import Callable

import gi

gi.require_version("Gdk", "4.0")
from gi.repository import Gdk, Gio, GLib  # noqa: E402

PORTAL = "org.freedesktop.portal.Desktop"
PATH = "/org/freedesktop/portal/desktop"
IFACE = "org.freedesktop.portal.RemoteDesktop"
KEYBOARD = 1
PERSIST_UNTIL_REVOKED = 2
RETURN, TAB = 0xFF0D, 0xFF09
KEY_DELAY = 0.004  # s between key events; some apps drop keys sent faster


class Typist:
    """One RemoteDesktop session, opened with `connect` and reused for every note."""

    def __init__(self, get_token: Callable[[], str | None], save_token: Callable[[str], None]):
        self._bus = Gio.bus_get_sync(Gio.BusType.SESSION)
        self._get_token, self._save_token = get_token, save_token
        self._session: str | None = None
        self._lock = threading.Lock()

    @property
    def connected(self) -> bool:
        return self._session is not None

    def connect(self, done: Callable[[str | None], None]):
        """Opens the session (GNOME may ask the user). Calls `done(None)` on
        success or `done(reason)` on the main loop."""
        threading.Thread(target=self._connect, args=(done,), daemon=True).start()

    def _connect(self, done):
        try:
            token = uuid.uuid4().hex
            res = self._request("CreateSession", lambda h: GLib.Variant(
                "(a{sv})", ({"handle_token": GLib.Variant("s", h),
                             "session_handle_token": GLib.Variant("s", token)},)))
            session = res["session_handle"]
            options = {"types": GLib.Variant("u", KEYBOARD),
                       "persist_mode": GLib.Variant("u", PERSIST_UNTIL_REVOKED)}
            restore = self._get_token()
            if restore:
                options["restore_token"] = GLib.Variant("s", restore)
            self._request("SelectDevices", lambda h: GLib.Variant(
                "(oa{sv})", (session, {**options, "handle_token": GLib.Variant("s", h)})))
            res = self._request("Start", lambda h: GLib.Variant(
                "(osa{sv})", (session, "", {"handle_token": GLib.Variant("s", h)})))
            if not res.get("devices", 0) & KEYBOARD:
                raise PermissionError("Keyboard access wasn't granted")
            if res.get("restore_token"):
                self._save_token(res["restore_token"])
            self._session = session
            GLib.idle_add(done, None)
        except Exception as e:  # noqa: BLE001
            self._session = None
            GLib.idle_add(done, str(e))

    def close(self):
        session, self._session = self._session, None
        if session:
            try:
                self._bus.call_sync(PORTAL, session, "org.freedesktop.portal.Session", "Close",
                                    None, None, Gio.DBusCallFlags.NONE, -1, None)
            except GLib.Error:
                pass

    def type_text(self, text: str):
        """Types `text` (in the background, one note after another)."""
        if self._session:
            threading.Thread(target=self._type, args=(text,), daemon=True).start()

    def _type(self, text: str):
        with self._lock:
            for ch in text:
                if ch == "\n":
                    sym = RETURN
                elif ch == "\t":
                    sym = TAB
                else:
                    sym = Gdk.unicode_to_keyval(ord(ch))
                if not self._key(sym, 1) or not self._key(sym, 0):
                    return

    def _key(self, keysym: int, state: int) -> bool:
        session = self._session
        if session is None:
            return False
        try:
            self._bus.call_sync(PORTAL, PATH, IFACE, "NotifyKeyboardKeysym",
                                GLib.Variant("(oa{sv}iu)", (session, {}, keysym, state)),
                                None, Gio.DBusCallFlags.NONE, -1, None)
        except GLib.Error:
            self._session = None  # revoked or closed: the toggle will reconnect
            return False
        time.sleep(KEY_DELAY)
        return True

    def _request(self, method: str, args: Callable[[str], GLib.Variant]) -> dict:
        """Calls a portal method and waits for its Request's Response."""
        handle = "voicepad" + uuid.uuid4().hex[:12]
        sender = self._bus.get_unique_name()[1:].replace(".", "_")
        path = f"/org/freedesktop/portal/desktop/request/{sender}/{handle}"
        result: dict = {}
        got = threading.Event()

        def on_response(_bus, _sender, _path, _iface, _signal, params):
            code, results = params.unpack()
            result["code"], result["results"] = code, results
            got.set()

        sub = self._bus.signal_subscribe(PORTAL, "org.freedesktop.portal.Request", "Response", path,
                                         None, Gio.DBusSignalFlags.NO_MATCH_RULE, on_response)
        try:
            self._bus.call_sync(PORTAL, PATH, IFACE, method, args(handle), None,
                                Gio.DBusCallFlags.NONE, -1, None)
            # The signal is dispatched by the GTK main loop (subscribed from a
            # thread with no context of its own); the user may take a while.
            if not got.wait(120):
                raise TimeoutError(f"No answer to {method}")
        finally:
            self._bus.signal_unsubscribe(sub)
        if result["code"] != 0:
            raise PermissionError("Permission to type into other apps was refused"
                                  if result["code"] == 1 else f"{method} failed")
        return result["results"]

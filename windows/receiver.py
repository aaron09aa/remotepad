#!/usr/bin/env python3
"""RemotePad receiver. Windows only. Python 3.10+, standard library."""
import ctypes
from ctypes import wintypes
import json
import os
import secrets
import socket
import sys
import threading
import time

if sys.platform != "win32":
    raise SystemExit("Este receptor requiere Windows.")

PORT = 48765
MAX_LINE = 2048
u = ctypes.WinDLL("user32", use_last_error=True)
ULONG_PTR = wintypes.WPARAM

class MOUSEINPUT(ctypes.Structure):
    _fields_ = [("dx", wintypes.LONG), ("dy", wintypes.LONG), ("mouseData", wintypes.DWORD),
                ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD), ("dwExtraInfo", ULONG_PTR)]
class KEYBDINPUT(ctypes.Structure):
    _fields_ = [("wVk", wintypes.WORD), ("wScan", wintypes.WORD), ("dwFlags", wintypes.DWORD),
                ("time", wintypes.DWORD), ("dwExtraInfo", ULONG_PTR)]
class INPUTUNION(ctypes.Union):
    _fields_ = [("mi", MOUSEINPUT), ("ki", KEYBDINPUT)]
class INPUT(ctypes.Structure):
    _anonymous_ = ("union",)
    _fields_ = [("type", wintypes.DWORD), ("union", INPUTUNION)]

u.SendInput.argtypes = [wintypes.UINT, ctypes.POINTER(INPUT), ctypes.c_int]
u.SendInput.restype = wintypes.UINT
u.VkKeyScanW.argtypes = [wintypes.WCHAR]
u.VkKeyScanW.restype = ctypes.c_short

M_MOVE, M_LDOWN, M_LUP, M_RDOWN, M_RUP, M_WHEEL = 0x0001, 0x0002, 0x0004, 0x0008, 0x0010, 0x0800
BUTTONS = {"left": (M_LDOWN, M_LUP), "right": (M_RDOWN, M_RUP), "middle": (0x0020, 0x0040)}
held_buttons = set()
held_modifiers = set()
K_UP, K_UNICODE = 0x0002, 0x0004
SPECIAL = {"Esc": 0x1B, "Tab": 0x09, "Enter": 0x0D, "Backspace": 0x08,
           "Space": 0x20, "Del": 0x2E, "↑": 0x26, "↓": 0x28, "←": 0x25, "→": 0x27}
SPECIAL.update({f"F{i}": 0x6F + i for i in range(1, 13)})
SPECIAL.update({f"Num{i}": 0x60 + i for i in range(10)})
SPECIAL["NumDecimal"] = 0x6E
MODS = [("ctrl", 0x11), ("alt", 0x12), ("win", 0x5B), ("shift", 0x10)]
lock = threading.Lock()
session_lock = threading.Lock()
stopping = threading.Event()
STOP_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "receiver.stop")


def send(inp):
    if u.SendInput(1, ctypes.byref(inp), ctypes.sizeof(INPUT)) != 1:
        raise OSError("SendInput falló; revisa permisos de Windows")


def mouse(flags, dx=0, dy=0, data=0):
    send(INPUT(type=0, mi=MOUSEINPUT(dx, dy, data & 0xFFFFFFFF, flags, 0, 0)))


def key(vk, up=False):
    extended = 1 if vk in (0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2D, 0x2E, 0x5B) else 0
    send(INPUT(type=1, ki=KEYBDINPUT(vk, 0, extended | (K_UP if up else 0), 0, 0)))


def unicode_char(ch):
    # SendInput unicode uses UTF-16 code units (including surrogate pairs).
    for i in range(0, len(ch.encode("utf-16-le")), 2):
        unit = int.from_bytes(ch.encode("utf-16-le")[i:i+2], "little")
        send(INPUT(type=1, ki=KEYBDINPUT(0, unit, K_UNICODE, 0, 0)))
        send(INPUT(type=1, ki=KEYBDINPUT(0, unit, K_UNICODE | K_UP, 0, 0)))


def type_key(msg):
    name = msg.get("key", "")
    if not isinstance(name, str) or len(name) > 16:
        return
    # Text uses Unicode; shortcuts use virtual keys and the active layout.
    shortcut = any(msg.get(field) is True for field in ("ctrl", "alt", "win"))
    if len(name) == 1 and name.isalpha() and not shortcut and msg.get("physical") is not True:
        unicode_char(name.upper() if bool(msg.get("shift")) ^ bool(msg.get("caps")) else name.lower())
        return
    if len(name) == 1 and not shortcut and msg.get("physical") is not True:
        unicode_char(name)
        return
    modifiers = [vk for field, vk in MODS if msg.get(field) is True]
    pressed = []
    try:
        for vk in modifiers:
            key(vk); pressed.append(vk)
        if name in SPECIAL:
            vk = SPECIAL[name]; key(vk); key(vk, True)
        elif len(name) == 1:
            # VkKeyScanW respects active Windows keyboard layout for shortcuts.
            code = u.VkKeyScanW(name.lower() if name.isalpha() else name)
            if (modifiers or msg.get("physical") is True) and code != -1:
                vk = code & 0xFF
                for mask, extra in ((1, 0x10), (2, 0x11), (4, 0x12)):
                    if (code >> 8) & mask and extra not in pressed:
                        key(extra); pressed.append(extra)
                key(vk); key(vk, True)
            elif name.isalpha():
                letter = name.upper() if msg.get("shift") != msg.get("caps") else name.lower()
                unicode_char(letter)
            else:
                # Symbol mapping via Windows layout, including necessary Shift.
                if code != -1:
                    vk = code & 0xFF; needed = (code >> 8) & 0xFF
                    for mask, extra in ((1, 0x10), (2, 0x11), (4, 0x12)):
                        if needed & mask and extra not in pressed:
                            key(extra); pressed.append(extra)
                    key(vk); key(vk, True)
                else:
                    unicode_char(name)
    finally:
        for vk in reversed(pressed):
            try: key(vk, True)
            except OSError: pass


def release_all():
    # Only release input held by this receiver, never unrelated physical input.
    errors = []
    for button in list(held_buttons):
        try:
            mouse(BUTTONS[button][1]); held_buttons.discard(button)
        except OSError as exc: errors.append(exc)
    for vk in list(held_modifiers):
        try:
            key(vk, True); held_modifiers.discard(vk)
        except OSError as exc: errors.append(exc)
    if errors: raise errors[0]


def handle(msg):
    t = msg.get("type")
    with lock:
        if stopping.is_set(): return
        if t == "move":
            dx = max(-300, min(300, int(msg.get("dx", 0))))
            dy = max(-300, min(300, int(msg.get("dy", 0))))
            if dx or dy: mouse(M_MOVE, dx, dy)
        elif t == "scroll":
            delta = max(-8, min(8, int(msg.get("delta", 0))))
            if delta: mouse(M_WHEEL, data=(-delta * 120))
        elif t == "click":
            flags = BUTTONS.get(msg.get("button", "left"))
            if flags is None: return
            for _ in range(2 if msg.get("count") == 2 else 1):
                mouse(flags[0]); mouse(flags[1])
        elif t == "mouse_down":
            button = msg.get("button")
            if button not in BUTTONS or button in held_buttons: return
            try:
                if msg.get("shift") is True and 0x10 not in held_modifiers:
                    held_modifiers.add(0x10); key(0x10)
                held_buttons.add(button); mouse(BUTTONS[button][0])
            except OSError:
                release_all(); raise
        elif t == "mouse_up":
            button = msg.get("button", "left")
            if button in held_buttons:
                mouse(BUTTONS[button][1]); held_buttons.discard(button)
            if not held_buttons: release_all()
        elif t == "release":
            release_all()
        elif t == "key":
            release_all()
            type_key(msg)
        elif t == "text":
            text = msg.get("text")
            if not isinstance(text, str) or not 0 < len(text) <= 256: return
            # Reject control characters, but support line breaks in edited dictation.
            if any(ord(ch) < 32 and ch not in "\n\t" for ch in text): return
            text.encode("utf-16-le")  # Validate the entire chunk before sending it.
            release_all()
            for ch in text:
                if ch in "\n\t":
                    vk = 0x0D if ch == "\n" else 0x09
                    key(vk); key(vk, True)
                else: unicode_char(ch)


def client(conn, addr, pin):
    print(f"Conexión desde {addr[0]}")
    authenticated = False
    f = None
    try:
        conn.settimeout(8)
        f = conn.makefile("r", encoding="utf-8")
        hello = f.readline(MAX_LINE)
        try: data = json.loads(hello)
        except (ValueError, TypeError): data = {}
        if not isinstance(data, dict) or not hello.endswith("\n") or data.get("type") != "hello" or not secrets.compare_digest(str(data.get("pin", "")).encode(), pin.encode()):
            conn.sendall(b'{"ok":false,"error":"PIN incorrecto"}\n'); return
        if not session_lock.acquire(blocking=False):
            conn.sendall(b'{"ok":false,"error":"Receptor ocupado"}\n'); return
        authenticated = True
        conn.sendall(b'{"ok":true,"protocol":2}\n')
        conn.settimeout(15)
        print(f"Autenticado: {addr[0]}")
        while True:
            line = f.readline(MAX_LINE)
            if not line: break
            if not line.endswith("\n"): break
            try:
                msg = json.loads(line)
                if isinstance(msg, dict):
                    if msg.get("type") == "ping": conn.sendall(b'{"pong":true}\n')
                    else: handle(msg)
            except (ValueError, TypeError, OverflowError, OSError) as exc:
                print("Evento ignorado:", exc)
    except (OSError, UnicodeError) as exc:
        print("Conexión cerrada:", exc)
    finally:
        if authenticated:
            try:
                with lock: release_all()
            except OSError: pass
            finally: session_lock.release()
        if f is not None: f.close()
        conn.close()
        print(f"Desconectado: {addr[0]}")


def main():
    if os.path.exists(STOP_FILE): os.remove(STOP_FILE)
    print("=== RemotePad Windows ===")
    pin = f"{secrets.randbelow(1000000):06d}"
    print("PIN de esta sesión:", pin)
    print("Puerto TCP:", PORT)
    print("IP de tu laptop (busca la IPv4 del Wi-Fi):")
    try:
        import subprocess
        subprocess.run(["ipconfig"], check=False)
    except OSError:
        pass
    print("Usa solo en una red Wi-Fi de confianza. Ctrl+C para salir.")
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as server:
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        server.bind(("0.0.0.0", PORT))
        server.listen(4)
        server.settimeout(0.5)
        try:
            while not os.path.exists(STOP_FILE):
                try: conn, addr = server.accept()
                except socket.timeout: continue
                threading.Thread(target=client, args=(conn, addr, pin), daemon=True).start()
        finally:
            stopping.set()
            with lock: release_all()
            if os.path.exists(STOP_FILE): os.remove(STOP_FILE)
            print("Receptor detenido; entradas remotas liberadas.")

if __name__ == "__main__":
    try: main()
    except KeyboardInterrupt: print("\nReceptor detenido")

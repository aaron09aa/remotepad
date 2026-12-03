import ctypes
import importlib.util
import json
from pathlib import Path
import socket
import threading
import unittest
import subprocess
import sys
import tempfile
import time
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('receiver', Path(__file__).with_name('receiver.py'))
r = importlib.util.module_from_spec(spec)
spec.loader.exec_module(r)

class ReceiverTests(unittest.TestCase):
    def setUp(self):
        r.held_buttons.clear(); r.held_modifiers.clear()

    def test_input_structure(self):
        self.assertEqual(ctypes.sizeof(r.INPUT), 40 if ctypes.sizeof(ctypes.c_void_p) == 8 else 28)

    def test_letters_and_caps(self):
        with patch.object(r, 'unicode_char') as out:
            for shift, caps, expected in [(False,False,'a'),(True,False,'A'),(False,True,'A'),(True,True,'a')]:
                r.type_key(dict(key='A', shift=shift, caps=caps))
                out.assert_called_with(expected)

    def test_move_clamped(self):
        with patch.object(r, 'mouse') as out:
            r.handle(dict(type='move', dx=10000, dy=-10000))
            out.assert_called_once_with(r.M_MOVE, 300, -300)

    def test_symbols_match_visible_key(self):
        with patch.object(r, 'unicode_char') as out:
            r.type_key(dict(key='@', shift=True))
            out.assert_called_once_with('@')

    def test_shortcut_releases_modifier_on_failure(self):
        calls=[]
        def fake_key(vk, up=False):
            calls.append((vk,up))
            if vk == 0x41 and not up: raise OSError('simulated SendInput failure')
        with patch.object(r, 'key', side_effect=fake_key):
            with self.assertRaises(OSError): r.type_key(dict(key='A',ctrl=True))
        self.assertEqual(calls[-1], (0x11,True))

    def test_extended_arrows(self):
        with patch.object(r, 'send') as out:
            r.key(0x25)
            self.assertEqual(out.call_args.args[0].ki.dwFlags, 1)
            r.key(0x25, True)
            self.assertEqual(out.call_args.args[0].ki.dwFlags, 3)

    def test_unicode_surrogate_pair(self):
        with patch.object(r, 'send') as out:
            r.unicode_char('\U0001f600')
            self.assertEqual([c.args[0].ki.wScan for c in out.call_args_list], [0xD83D,0xD83D,0xDE00,0xDE00])

    def exchange(self, hello, events=()):
        a,b = socket.socketpair()
        b.settimeout(3)
        worker = threading.Thread(target=r.client,args=(a,('test',1),'123456'))
        with patch.object(r, 'mouse') as mouse:
            worker.start()
            stream = b.makefile('rb')
            b.sendall(json.dumps(hello).encode()+b'\n')
            response = json.loads(stream.readline())
            for event in events:
                b.sendall(json.dumps(event).encode()+b'\n')
            if events:
                b.sendall(b'{"type":"ping"}\n')
                self.assertEqual(json.loads(stream.readline()), {'pong':True})
            b.shutdown(socket.SHUT_RDWR)
            stream.close(); b.close(); worker.join(3)
            self.assertFalse(worker.is_alive())
            return response, mouse.call_args_list

    def test_auth_and_events(self):
        response,calls = self.exchange({'type':'hello','pin':'123456'}, [[], {'type':'move','dx':'bad'}, {'type':'move','dx':2,'dy':3}])
        self.assertTrue(response['ok'])
        self.assertIn(((r.M_MOVE,2,3),{}), calls)
        self.assertNotIn(((r.M_LUP,),{}), calls)  # Do not release a physical mouse we did not hold.

    def test_right_drag_and_disconnect_release(self):
        response,calls = self.exchange({'type':'hello','pin':'123456'}, [{'type':'mouse_down','button':'right'}, {'type':'move','dx':5}, {'type':'mouse_down','button':'right'}])
        self.assertTrue(response['ok'])
        self.assertEqual(sum(c.args == (r.M_RDOWN,) for c in calls),1)
        self.assertEqual(calls[-1].args,(r.M_RUP,))
        self.assertFalse(r.held_buttons)

    def test_pan_and_release(self):
        with patch.object(r,'mouse') as mouse, patch.object(r,'key') as key:
            r.handle({'type':'mouse_down','button':'middle','shift':True})
            mouse.assert_called_with(0x20); key.assert_called_with(0x10)
            r.handle({'type':'release'})
            mouse.assert_called_with(0x40); key.assert_called_with(0x10,True)
            self.assertFalse(r.held_buttons); self.assertFalse(r.held_modifiers)

    def test_release_attempts_modifier_after_mouse_error(self):
        r.held_buttons.add('middle'); r.held_modifiers.add(0x10)
        with patch.object(r,'mouse',side_effect=OSError('test')), patch.object(r,'key') as key:
            with self.assertRaises(OSError): r.release_all()
            key.assert_called_once_with(0x10,True)

    def test_release_idle_does_not_touch_physical_input(self):
        with patch.object(r,'mouse') as mouse, patch.object(r,'key') as key:
            r.handle({'type':'release'})
            mouse.assert_not_called(); key.assert_not_called()

    def test_dictation_unicode(self):
        with patch.object(r,'unicode_char') as text, patch.object(r,'key') as key:
            r.handle({'type':'text','text':'Hola ñ 😀\n'})
            self.assertEqual(''.join(c.args[0] for c in text.call_args_list),'Hola ñ 😀')
            self.assertEqual(key.call_args_list,[((0x0D,),{}),((0x0D,True),{})])

    def test_invalid_dictation(self):
        with patch.object(r,'unicode_char') as text:
            for value in ['a'*257,123,'','hola\x00']:
                r.handle({'type':'text','text':value})
            text.assert_not_called()
            with self.assertRaises(UnicodeError): r.handle({'type':'text','text':'hola\ud800'})
            text.assert_not_called()

    def test_blender_physical_key(self):
        with patch.object(r,'key') as key, patch.object(r,'unicode_char') as text:
            r.type_key({'key':'G','physical':True})
            self.assertEqual(key.call_args_list,[((0x47,),{}),((0x47,True),{})])
            text.assert_not_called()

    def test_blender_numpad(self):
        with patch.object(r,'key') as key:
            r.type_key({'key':'NumDecimal'})
            self.assertEqual(key.call_args_list,[((0x6E,),{}),((0x6E,True),{})])

    def test_graceful_shutdown_releases_active_drag(self):
        with socket.socket() as probe:
            probe.bind(('127.0.0.1',0)); port=probe.getsockname()[1]
        with tempfile.TemporaryDirectory() as temp:
            stop=Path(temp)/'stop'
            state=Path(temp)/'state'
            code=f'''import importlib.util
from pathlib import Path
spec=importlib.util.spec_from_file_location('r',{str(Path(__file__).with_name('receiver.py'))!r})
r=importlib.util.module_from_spec(spec); spec.loader.exec_module(r)
r.PORT={port}
r.STOP_FILE={str(stop)!r}
r.send=lambda inp: None
r.secrets.randbelow=lambda n: 123456
r.main()
Path({str(state)!r}).write_text(str((len(r.held_buttons),len(r.held_modifiers))))
'''
            proc=subprocess.Popen([sys.executable,'-u','-c',code],stdout=subprocess.DEVNULL,stderr=subprocess.PIPE,creationflags=subprocess.CREATE_NO_WINDOW)
            peer=None
            try:
                deadline=time.monotonic()+5
                while peer is None and time.monotonic()<deadline:
                    try: peer=socket.create_connection(('127.0.0.1',port),.2)
                    except OSError: time.sleep(.05)
                self.assertIsNotNone(peer)
                peer.settimeout(3)
                with peer.makefile('rb') as stream:
                    peer.sendall(b'{"type":"hello","pin":"123456"}\n')
                    self.assertTrue(json.loads(stream.readline())['ok'])
                    peer.sendall(b'{"type":"mouse_down","button":"middle","shift":true}\n{"type":"ping"}\n')
                    self.assertTrue(json.loads(stream.readline())['pong'])
                    stop.write_text('stop')
                    _,err=proc.communicate(timeout=5)
                    self.assertEqual(proc.returncode,0,err.decode(errors='replace'))
                self.assertEqual(state.read_text(),'(0, 0)')
            finally:
                if peer: peer.close()
                if proc.poll() is None: proc.kill(); proc.communicate()

    def test_bad_pin(self):
        result,calls = self.exchange({'type':'hello','pin':'000000'})
        self.assertFalse(result['ok']); self.assertFalse(calls)

    def test_non_object_hello(self):
        result,calls = self.exchange([])
        self.assertFalse(result['ok']); self.assertFalse(calls)

    def test_unicode_pin(self):
        result,calls = self.exchange({'type':'hello','pin':'é'})
        self.assertFalse(result['ok']); self.assertFalse(calls)

    def test_busy(self):
        r.session_lock.acquire()
        try:
            result,calls = self.exchange({'type':'hello','pin':'123456'})
            self.assertFalse(result['ok']); self.assertFalse(calls)
        finally: r.session_lock.release()

if __name__ == '__main__': unittest.main(verbosity=2)

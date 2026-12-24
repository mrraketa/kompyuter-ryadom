"""Регрессия запуска из Проводника без PowerShell 7 в PATH."""
import importlib.util
import os
from pathlib import Path
import socket
import subprocess
import sys
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("stand",Path(__file__).with_name("proverka-mastera.py"))
stand = importlib.util.module_from_spec(spec)
spec.loader.exec_module(stand)

@unittest.skipUnless(sys.platform == "win32", "Стенд Windows")
class ListenerTest(unittest.TestCase):
    def test_explorer(self):
        child = """import socket,sys
socks = [socket.socket() for _ in range(2)]
for sock in socks:
    sock.bind(('127.0.0.1',0))
    sock.listen()
print(*(s.getsockname()[1] for s in socks),flush=True)
sys.stdin.readline()
"""
        with patch.dict(os.environ, PATH=str(Path(os.environ["SystemRoot"])/"System32")):
            with subprocess.Popen([sys.executable,"-c",child],stdout=subprocess.PIPE,stdin=subprocess.PIPE) as p:
                try:
                    a,b=map(int,p.stdout.readline().split())
                    self.assertTrue(stand.owns_listeners(p,"127.0.0.1",a,b))
                    self.assertTrue(stand.owns_listeners(p,"127.0.0.1",a))
                    self.assertFalse(stand.owns_listeners(p,"127.0.0.2",a))
                    with socket.socket() as other:
                        other.bind(("127.0.0.1",0))
                        other.listen()
                        self.assertFalse(stand.owns_listeners(p,"127.0.0.1",a,other.getsockname()[1]))
                finally:
                    p.communicate(b"\n",timeout=5)
                self.assertFalse(stand.owns_listeners(p,"127.0.0.1",a,b))

if __name__=="__main__":
    unittest.main()

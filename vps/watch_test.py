"""Изолированная проверка наблюдения. Никаких реальных чатов, токенов и адресов."""
import asyncio
import pathlib
import tempfile
import time
import unittest

from relay import WatchBot


class Telegram:
    def __init__(self):
        self.sent = []
        self.updates = []
        self.bad = False

    def __call__(self, key, method, params):
        if self.bad:
            raise OSError()
        if method == "getMe":
            return dict(id=12345)
        if method == "getChat":
            return dict(id=1, type="private")
        if method == "getUpdates":
            return [u for u in self.updates if u["update_id"] >= params["offset"]]
        if method == "sendMessage":
            self.sent.append(params)
        return True


class WatchTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.api = Telegram()
        self.b = WatchBot(self.tmp.name, self.api)
        self.base = dict(owner="a" * 32)
        self.enable = dict(self.base, op="enable", chat="1", key="12345:" + "a"*32, offset=10)
        self.pulse = dict(self.base, op="pulse", session="first", access=True, link=True)
        self.assertEqual(await self.b.request(self.enable), "ACTIVE")
        self.assertEqual(await self.b.request(self.pulse), "OK")

    async def test_one_bot(self):
        self.assertEqual(await self.b.request(dict(self.enable, owner="b"*32)), "OCCUPIED")
        self.assertEqual(await self.b.request(dict(self.enable, chat="2")), "OCCUPIED")
        self.assertEqual(await self.b.request(dict(self.base, op="off", owner="b"*32)), "OCCUPIED")

    async def test_persist_and_disable(self):
        b = WatchBot(self.tmp.name, self.api)
        self.assertEqual(await b.request(self.pulse), "OK")
        self.assertEqual(await b.request(dict(self.base, op="off")), "OFF 10")
        self.assertFalse(list(pathlib.Path(self.tmp.name).iterdir()))
        self.assertEqual(await b.request(self.pulse), "MISSING")
        self.assertEqual(await b.request(dict(self.base, op="off")), "OFF 0")

    async def test_rollback(self):
        await self.b.request(dict(self.base, op="off"))
        self.api.bad = True
        self.assertEqual(await self.b.request(self.enable), "TELEGRAM")
        self.assertIsNone(self.b.data)
        self.assertFalse(list(pathlib.Path(self.tmp.name).iterdir()))

    async def test_offline(self):
        b = self.b
        b.last -= 31
        b.data["seen"] -= 31
        await b.step(b.data)
        await b.step(b.data)
        self.assertEqual(len(self.api.sent), 1)
        self.assertIn("Нет связи", self.api.sent[-1]["text"])
        self.assertIn("UTC", self.api.sent[-1]["text"])
        self.assertNotIn("Управление", str(self.api.sent[-1]))
        await b.request(self.pulse)
        await b.step(b.data)
        self.assertEqual(len(self.api.sent), 2)
        self.assertIn("восстановлена", self.api.sent[-1]["text"])
        self.assertEqual(len(b.data["history"]), 1)
        self.assertIn("перерывы", b.status(True))
        self.assertNotIn(self.enable["key"], str(self.api.sent))

    async def test_short_drop(self):
        self.b.last -= 20
        await self.b.step(self.b.data)
        self.assertFalse(self.api.sent)

    async def test_private(self):
        for kind, sender, chat in (("private", 2, 1), ("group", 1, 1), ("private", 2, 2)):
            m = {"from": {"id": sender}, "chat": {"id": chat, "type": kind}, "text": "/control"}
            await self.b.route(self.b.data, {"message": m})
        self.assertEqual(self.b.until, 0)
        self.assertFalse(self.api.sent)

    async def test_handoff(self):
        b = self.b
        m = {"from": {"id": 1}, "chat": {"id": 1, "type": "private"}, "text": "/control"}
        self.api.updates = [dict(update_id=10, message=m), dict(update_id=11, message=m)]
        await b.step(b.data)
        self.assertEqual(await b.request(self.pulse), "CONTROL 11")
        self.assertEqual(await b.request(dict(self.pulse, session="other")), "OK")
        await b.request(dict(self.pulse, offset=12))
        self.assertEqual(b.data["offset"], 12)
        b.until = b.grant = time.monotonic() - 1
        await b.step(b.data)
        self.assertEqual(len(self.api.sent), 1)
        self.assertEqual(await b.request(self.pulse), "OK")

    async def test_no_server_actions(self):
        b = self.b
        m = {"chat":{"id":1,"type":"private"}}
        for action in ("show", "once", "upd", "reset_yes", "access:open:1"):
            await b.route(b.data, {"callback_query":{"from":{"id":1},"message":m,"data":action}})
        self.assertEqual(b.until, 0)
        self.assertTrue(all("VPS на связи" in x["text"] for x in self.api.sent))

if __name__ == "__main__":
    unittest.main(verbosity=2)

import unittest
from phone_status import available


class SenderTest(unittest.TestCase):
    def test_senders(self):
        ok = {"status": "OK", "status_code": 100}
        self.assertFalse(available(ok, ""))
        self.assertFalse(available(dict(ok, senders=[]), ""))
        several = dict(ok, senders=["Tempo", "Other"])
        self.assertTrue(available(several, ""))
        self.assertTrue(available(several, "Tempo"))
        ready = dict(ok, senders=["Tempo"])
        self.assertTrue(available(ready, ""))
        self.assertTrue(available(ready, "Tempo"))
        self.assertFalse(available(ready, "Other"))
        for bad in [{}, dict(ok, status="ERROR"), dict(ok, senders=None)]:
            with self.assertRaises(ValueError):
                available(bad, "")

    def test_check_without_sending(self):
        import phone_status
        from unittest.mock import patch
        data = {"balance": {"balance": 500}, "senders": {"status": "OK", "status_code": "100", "senders": ["Tempo"]},
                "limit": {"total_limit": 120, "used_today": 40}}
        with patch.dict("os.environ", {"SMSRU_DAILY_LIMIT": "120", "SMSRU_USER_LIMIT": "4", "SMSRU_SENDER": "Tempo"}), \
                patch("phone_status.provider", side_effect=data.__getitem__), patch("builtins.print"):
            self.assertTrue(phone_status.check())
            data["limit"]["used_today"] = 41
            self.assertFalse(phone_status.check())
            data["limit"]["used_today"] = 0
            data["senders"]["senders"] = []
            self.assertFalse(phone_status.check())
        with self.assertRaises(ValueError):
            phone_status.provider("send")

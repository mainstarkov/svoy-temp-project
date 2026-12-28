"""Publish only sender availability, without exposing credentials or phone numbers."""
import json
import os
import sys
from pathlib import Path
import tempfile
import time
import urllib.parse
import urllib.request


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def available(response, sender):
    if response.get("status") != "OK" or str(response.get("status_code")) != "100":
        raise ValueError("Sender check failed")
    # SMS.ru omits the array on a successful response with no approved names.
    names = response.get("senders", [])
    if not isinstance(names, list) or not all(isinstance(s, str) and s.strip() for s in names):
        raise ValueError("Unexpected sender list")
    return sender in names if sender else bool(names)


def publish(root, ready):
    data = {"smsAvailable": ready, "checkedAt": int(time.time() * 1000)}
    for edition in ("athlete", "coach"):
        destination = root / edition / "phone-methods.json"
        with tempfile.NamedTemporaryFile(mode="w", dir=destination.parent, delete=False) as f:
            json.dump(data, f)
        os.chmod(f.name, 0o644)
        os.replace(f.name, destination)


def provider(method):
    if method not in ("senders", "balance", "limit"):
        raise ValueError("Read-only checks only")
    body = urllib.parse.urlencode({"api_id": os.environ["SMSRU_API_ID"], "json": 1}).encode()
    client = urllib.request.build_opener(NoRedirect())
    with client.open("https://sms.ru/my/" + method, data=body, timeout=7) as response:
        result = json.load(response)
    if result.get("status") != "OK" or str(result.get("status_code")) != "100":
        status = str(result.get("status_code", ""))
        raise ValueError("SMS.RU " + method + " " + (status if status.isdigit() else "error"))
    return result


def check():
    # Keep diagnostic data out of the public phone-methods.json files.
    sender = os.getenv("SMSRU_SENDER", "").strip()
    senders = provider("senders")
    ready = available(senders, sender)
    balance = float(provider("balance")["balance"])
    limits = provider("limit")
    remaining = int(limits["total_limit"]) - int(limits["used_today"])
    daily = int(os.getenv("SMSRU_DAILY_LIMIT", "120"))
    personal = int(os.getenv("SMSRU_USER_LIMIT", "4"))
    print("Одобрено имён отправителя:", len(senders.get("senders", [])))
    print("Подходящее имя есть в списке:", "да" if ready else "нет")
    print("Баланс SMS.RU, ₽:", balance)
    print("Остаток SMS на сегодня у провайдера:", remaining)
    print("Лимиты из окружения этой проверки, общий и на номер:", daily, personal)
    print("Для 40 регистраций и 40 входов нужно минимум 80 SMS без повторов.")
    print("Стоимость и доступность для оператора проверяются отдельно при запросе кода.")
    return ready and remaining >= 80 and balance > 0 and daily >= 80 and personal >= 2


if __name__ == "__main__":
    try:
        if sys.argv[1:] == ["--check"]:
            sys.exit(0 if check() else 1)
        if sys.argv[1:]:
            sys.exit("Usage: phone_status.py [--check]")
        ready = available(provider("senders"), os.getenv("SMSRU_SENDER", "").strip())
        publish(Path("/opt/svoy-temp/public/app-updates"), ready)
    except (ValueError, KeyError, TypeError, OSError) as exc:
        sys.exit("SMS.RU check failed: " + (str(exc) if str(exc).startswith("SMS.RU ") else type(exc).__name__))

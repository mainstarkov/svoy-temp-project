"""Check the exact station/line pairs that the built APK can submit."""
import json
import sys
import zipfile

with zipfile.ZipFile(sys.argv[1]) as apk:
    mobile = json.loads(apk.read('assets/metro.json'))
with open(sys.argv[2], encoding='utf-8') as stream:
    server = json.load(stream)

def pairs(rows):
    if not rows or any(len(row) < 4 for row in rows):
        raise ValueError('Некорректный справочник метро')
    return {(row[0], row[3]) for row in rows}

missing = pairs(mobile) - pairs(server)
if missing:
    examples = ', '.join(f'{name} ({line})' for name, line in sorted(missing)[:5])
    sys.exit(f'Перед публикацией обновите метро на сервере. Отсутствует {len(missing)} пар станция/линия. Например, {examples}')

"""Снимает живые блоки сайта для картинок превью: шахматку с главной.
Запуск: приложение на localhost:8080, затем python3 grab.py (нужен playwright и Chrome)."""
import sys
from playwright.sync_api import sync_playwright
BASE = sys.argv[1] if len(sys.argv) > 1 else 'http://localhost:8080'
with sync_playwright() as p:
    b=p.chromium.launch(channel='chrome')
    pg=b.new_page(viewport={'width':1100,'height':900}, device_scale_factor=2)
    pg.goto(BASE + '/', wait_until='networkidle')
    el=pg.locator('.chess-scroll').first
    el.locator('..').screenshot(path='src/chess.png')
    b.close()

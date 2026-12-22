"""Собирает картинки превью 1200×630 в static/img/og. Сначала grab.py.
Запуск из этой папки: python3 make.py"""
import base64, os
from PIL import Image
from playwright.sync_api import sync_playwright
S='../../src/main/resources/static/'
def uri(path, mime):
    return f"data:{mime};base64,"+base64.b64encode(open(path,'rb').read()).decode()
FONT_C=uri(S+'fonts/inter-cyrillic-wght-normal.woff2','font/woff2')
FONT_L=uri(S+'fonts/inter-latin-wght-normal.woff2','font/woff2')
LOGO=open(S+'favicon.svg').read()
def img(path):
    m='image/webp' if path.endswith('webp') else ('image/png' if path.endswith('png') else 'image/jpeg')
    return uri(path,m)

CSS=f"""
@font-face{{font-family:Inter;src:url({FONT_C}) format('woff2');font-weight:100 900;unicode-range:U+0400-045F,U+0490-0491,U+04B0-04B1,U+2116}}
@font-face{{font-family:Inter;src:url({FONT_L}) format('woff2');font-weight:100 900}}
*{{margin:0;padding:0;box-sizing:border-box}}
body{{width:1200px;height:630px;overflow:hidden;font-family:Inter,sans-serif;color:#111;background:#fff;position:relative;-webkit-font-smoothing:antialiased}}
.bar{{position:absolute;top:0;left:0;right:0;height:12px;background:#2563eb}}
.text{{position:absolute;left:72px;top:88px;width:500px}}
.brand{{display:flex;align-items:center;gap:14px;font-weight:700;font-size:30px;letter-spacing:-.01em;margin-bottom:44px}}
.brand svg{{width:52px;height:52px}}
h1{{font-size:50px;line-height:1.1;font-weight:800;letter-spacing:-.025em;margin-bottom:22px}}
p{{font-size:23px;line-height:1.45;color:#555}}
.panel{{position:absolute;right:0;top:12px;bottom:0;width:560px;background:#f3f5f9;display:flex;align-items:center;justify-content:flex-start;padding-left:40px;overflow:hidden}}
.panel img.vis{{display:block;border-radius:12px;box-shadow:0 18px 50px rgba(17,24,39,.16);background:#fff}}
.domain{{position:absolute;left:72px;bottom:44px;font-size:20px;color:#6b6b6b;font-weight:600}}
.chips{{display:flex;flex-direction:column;gap:14px;width:440px}}
.chip{{display:flex;align-items:center;justify-content:space-between;background:#fff;border:1px solid #e3e6ec;border-radius:12px;padding:16px 20px;font-size:22px;font-weight:600;box-shadow:0 6px 18px rgba(17,24,39,.06)}}
.chip span{{font-size:16px;font-weight:600;color:#15803d;background:rgba(22,163,74,.1);padding:5px 10px;border-radius:999px}}
.covers{{position:relative;width:500px;height:470px}}
.covers img{{position:absolute;width:330px;height:206px;object-fit:cover;border-radius:12px;box-shadow:0 14px 40px rgba(17,24,39,.18);border:4px solid #fff}}
.link{{display:flex;flex-direction:column;align-items:center;gap:18px;width:440px}}
.node{{width:100%;background:#fff;border:1px solid #e3e6ec;border-radius:16px;padding:26px;font-size:32px;font-weight:700;text-align:center;box-shadow:0 10px 30px rgba(17,24,39,.08);display:flex;align-items:center;justify-content:center;gap:14px}}
.node svg{{width:44px;height:44px}}
.arrows{{font-size:40px;color:#2563eb;font-weight:700;line-height:1}}
.grid6{{display:grid;grid-template-columns:1fr 1fr;gap:12px;width:100%}}
.pill{{background:#fff;border:1px solid #e3e6ec;border-radius:12px;padding:14px 10px;font-size:20px;font-weight:600;text-align:center;box-shadow:0 6px 18px rgba(17,24,39,.06);white-space:nowrap}}
.cap{{text-align:center;font-size:18px;color:#6b6b6b;font-weight:600}}
"""
def page(title, sub, visual, size=50):
    return f"""<!doctype html><html><head><meta charset=utf-8><style>{CSS}</style></head><body>
<div class=bar></div>
<div class=text><div class=brand>{LOGO}OptiRent</div><h1 style="font-size:{size}px">{title}</h1><p>{sub}</p></div>
<div class=domain>optirent.ru</div>
<div class=panel>{visual}</div></body></html>"""

def vis_img(path, width=None, height=None):
    st=f'width:{width}px' if width else f'height:{height}px;max-width:none'
    return f'<img class=vis src="{img(path)}" style="{st}">'
PLAT=[('avito','Авито'),('cian','Циан'),('sutochno','Суточно'),('ostrovok','Островок'),('domclick','DomClick'),('yandex-puteshestviya','Яндекс Путешествия')]
chips='<div class=chips>'+''.join(f'<div class=chip>{n}<span>инструкция</span></div>' for _,n in PLAT)+'</div>'
covers=('<div class=covers>'
  f'<img src="{img("src/door.jpg")}" style="left:0;top:10px;transform:rotate(-3deg)">'
  f'<img src="{img("src/ny1.jpg")}" style="left:150px;top:140px;transform:rotate(2deg)">'
  f'<img src="{img("src/ical1.jpg")}" style="left:30px;top:270px;transform:rotate(-1deg)">'
  '</div>')
SYNC=('<div class=link><div class=grid6>'+''.join(f'<div class=pill>{n}</div>' for _,n in PLAT)+'</div><div class=arrows>⇅</div><div class=node>'+LOGO+'OptiRent</div><div class=cap>бронь на одной площадке закрывает даты на остальных</div></div>')
cards={
 'home':('Календарь бронирования для посуточной аренды','Шахматка, синхронизация площадок и своя страница бронирования. Бесплатно.',vis_img('src/chess.png',height=235)),
 'kalendar':('Шахматка бронирования квартир','Все брони со всех площадок в одной таблице. Бесплатно.',vis_img('src/chess.png',height=235)),
 'sinhronizaciya':('Синхронизация календарей площадок','Авито, Циан, Суточно и другие по iCal. Бронь на одной закрывает даты на остальных.',SYNC),
 'modul':('Своя страница бронирования','Прямые брони без комиссии площадок: ссылка для мессенджеров и виджет для сайта.',vis_img(S+'img/widget-page-1280.webp',620)),
 'instrukcii':('Инструкции по подключению площадок','Пошагово: как связать календари площадок с OptiRent.',chips),
 'stati':('Статьи для хозяев посуточного жилья','Двойные брони, цены на праздники, споры с гостями. Разбираем случаи из жизни.',covers),
}
for slug,name in PLAT:
    node=f'<div class=link><div class=node>{name}</div><div class=arrows>⇅</div><div class=node>{LOGO}OptiRent</div><div class=cap>синхронизация календаря по iCal</div></div>'
    cards['platform-'+slug]=(f'{name}: синхронизация календаря','Пошаговая инструкция, как связать календарь площадки с OptiRent.',node, 42 if len(name)>10 else 50)
OUT=S+'img/og/'
os.makedirs(OUT,exist_ok=True)
with sync_playwright() as p:
    b=p.chromium.launch(channel='chrome')
    pg=b.new_page(viewport={'width':1200,'height':630}, device_scale_factor=1)
    for k,c in cards.items():
        pg.set_content(page(*c)); pg.wait_for_timeout(300)
        # текст не должен наезжать на подпись optirent.ru внизу
        bottom=pg.evaluate("document.querySelector('.text').getBoundingClientRect().bottom")
        if bottom > 560: print('ВНИМАНИЕ: длинный заголовок', k)
        pg.screenshot(path='/tmp/og.png')
        Image.open('/tmp/og.png').convert('RGB').save(OUT+k+'.jpg', quality=86, optimize=True, progressive=True)
        print(k)
    b.close()

"""Chinese government ID / passport / travel permit / driver license OCR parser and worker."""
from datetime import date
import json
import os
from pathlib import Path
import re
import subprocess
import sys

MONTHS = {
    'JAN': 1, 'FEB': 2, 'MAR': 3, 'APR': 4, 'MAY': 5, 'JUN': 6,
    'JUL': 7, 'AUG': 8, 'SEP': 9, 'OCT': 10, 'NOV': 11, 'DEC': 12,
}

ID18_RE = re.compile(r'(?<!\d)([1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dXx])(?!\d)')
PASSPORT_NUM_RE = re.compile(r'\b([EGDSP][A-Z0-9]\d{7}|[EG]\d{8})\b')
PERMIT_NUM_RE = re.compile(r'\b([CTHM][A-Z0-9]?\d{7,9})\b')
DATE_RANGE_RE = re.compile(
    r'(\d{4}[./年-]\d{1,2}[./月-]\d{1,2}日?)\s*[-—至到]+\s*(\d{4}[./年-]\d{1,2}[./月-]\d{1,2}日?|长期|永久)'
)
DATE_YMD_RE = re.compile(r'(\d{4})[./年-](\d{1,2})[./月-](\d{1,2})日?')
DATE_EN_RE = re.compile(r'\b(\d{1,2})\s+([A-Z]{3})\s+(\d{4})\b')
ARCHIVE_NO_RE = re.compile(r'(?<!\d)(\d{12})(?!\d)')
VEHICLE_CLASS_RE = re.compile(r'\b([ABC][123]?|[DEFMP]|C[12]E|C[12]F|A[12]E|B[12]D)\b')


def valid_cn_id18(num: str) -> bool:
    if not re.fullmatch(r'\d{17}[\dXx]', num):
        return False
    weights = (7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
    check = '10X98765432'[sum(int(num[i]) * weights[i] for i in range(17)) % 11]
    return num[-1].upper() == check


def normalize_date(raw: str) -> str:
    s = (raw or '').strip()
    if not s:
        return ''
    if '长期' in s or '永久' in s:
        return '长期'
    m = DATE_YMD_RE.search(s)
    if m:
        y, mo, d = int(m.group(1)), int(m.group(2)), int(m.group(3))
        if 1900 <= y <= 2100 and 1 <= mo <= 12 and 1 <= d <= 31:
            return f'{y:04d}-{mo:02d}-{d:02d}'
    m2 = DATE_EN_RE.search(s.upper())
    if m2 and m2.group(2) in MONTHS:
        d, mo, y = int(m2.group(1)), MONTHS[m2.group(2)], int(m2.group(3))
        if 1900 <= y <= 2100 and 1 <= d <= 31:
            return f'{y:04d}-{mo:02d}-{d:02d}'
    return ''


def _mrz_check_digit(data: str) -> int:
    weights = (7, 3, 1)
    total = 0
    for idx, ch in enumerate(data):
        if ch == '<':
            val = 0
        elif '0' <= ch <= '9':
            val = ord(ch) - 48
        elif 'A' <= ch <= 'Z':
            val = ord(ch) - 55
        else:
            return -1
        total += val * weights[idx % 3]
    return total % 10


def _mrz_date(yymmdd: str, birth: bool) -> str:
    if not re.fullmatch(r'\d{6}', yymmdd):
        return ''
    yy = int(yymmdd[:2])
    if birth:
        cur = date.today().year % 100
        year = (2000 if yy <= cur else 1900) + yy
    else:
        year = (2000 if yy < 80 else 1900) + yy
    return f'{year:04d}-{yymmdd[2:4]}-{yymmdd[4:6]}'


def _parse_mrz_name(raw: str) -> str:
    parts = raw.split('<<', 1)
    sur = parts[0].replace('<', ' ').strip()
    given = parts[1].replace('<', ' ').strip() if len(parts) > 1 else ''
    return ' '.join(p for p in (sur, given) if p)


def _try_parse_mrz(lines: list[str]) -> dict | None:
    cleaned = [re.sub(r'\s+', '', ln.upper().replace('«', '<')) for ln in lines]
    for i in range(len(cleaned) - 1):
        l1, l2 = cleaned[i], cleaned[i + 1]
        if len(l1) == 44 and len(l2) == 44 and l1.startswith('P'):
            doc = l2[0:9]
            birth = l2[13:19]
            exp = l2[21:27]
            if (_mrz_check_digit(doc) == (0 if l2[9] == '<' else int(l2[9]) if l2[9].isdigit() else -1)
                    and _mrz_check_digit(birth) == (int(l2[19]) if l2[19].isdigit() else -1)
                    and _mrz_check_digit(exp) == (int(l2[27]) if l2[27].isdigit() else -1)):
                return {
                    'kind': 'passport',
                    'number': doc.replace('<', ''),
                    'holder_en': _parse_mrz_name(l1[5:44]),
                    'birth_date': _mrz_date(birth, True),
                    'expiry': _mrz_date(exp, False),
                    'authority': l1[2:5].replace('<', ''),
                }
    for i in range(len(cleaned) - 2):
        l1, l2, l3 = cleaned[i], cleaned[i + 1], cleaned[i + 2]
        if len(l1) == 30 and len(l2) == 30 and len(l3) == 30:
            doc = l1[5:14]
            birth = l2[0:6]
            exp = l2[8:14]
            if (_mrz_check_digit(doc) == (0 if l1[14] == '<' else int(l1[14]) if l1[14].isdigit() else -1)
                    and _mrz_check_digit(birth) == (int(l2[6]) if l2[6].isdigit() else -1)
                    and _mrz_check_digit(exp) == (int(l2[14]) if l2[14].isdigit() else -1)):
                return {
                    'kind': 'travel_permit',
                    'number': doc.replace('<', ''),
                    'holder_en': _parse_mrz_name(l3),
                    'birth_date': _mrz_date(birth, True),
                    'expiry': _mrz_date(exp, False),
                    'authority': l1[2:5].replace('<', ''),
                }
    return None


def _after_label(lines: list[str], labels: tuple[str, ...]) -> str:
    for idx, line in enumerate(lines):
        for lbl in labels:
            if lbl in line:
                tail = line.split(lbl, 1)[1].lstrip(':：/ \t')
                if tail and not any(other in tail for other in ('性别', '民族', '出生', '国籍', 'Name')):
                    return tail.strip()
                if idx + 1 < len(lines):
                    nxt = lines[idx + 1].strip()
                    if nxt:
                        return nxt
    return ''


def _detect_kind(joined: str, mrz: dict | None, lines: list[str]) -> str:
    if '居民身份证' in joined or '公民身份号码' in joined or ('签发机关' in joined and '有效期限' in joined and not any(k in joined for k in ('通行证', '护照', '驾驶证', '居住证', '社会保障'))):
        return 'id_card'
    if '机动车驾驶证' in joined or '准驾车型' in joined or '初次领证' in joined or '档案编号' in joined:
        return 'driver_license'
    if any(k in joined for k in ('往来港澳通行证', '往来台湾通行证', '港澳居民来往内地通行证', '台湾居民来往大陆通行证')):
        return 'travel_permit'
    if '护照' in joined or 'PASSPORT' in joined.upper():
        return 'passport'
    if '社会保障卡' in joined or '社会保障号码' in joined or '居住证' in joined:
        return 'other'
    if mrz:
        return mrz['kind']
    for line in lines:
        if ID18_RE.search(line):
            return 'id_card'
    return 'other'


def parse_lines(lines: list[str]) -> dict:
    clean_lines = [ln.strip() for ln in lines if isinstance(ln, str) and ln.strip()]
    joined = '\n'.join(clean_lines)
    mrz = _try_parse_mrz(clean_lines)
    kind = _detect_kind(joined, mrz, clean_lines)

    result = {
        'kind': kind,
        'title': '',
        'holder': '',
        'holder_en': '',
        'number': '',
        'birth_date': '',
        'issued': '',
        'expiry': '',
        'authority': '',
        'extras': [],
    }

    if kind == 'id_card':
        result['title'] = '居民身份证'
        for ln in clean_lines:
            m = ID18_RE.search(ln)
            if m and valid_cn_id18(m.group(1)):
                num = m.group(1).upper()
                result['number'] = num
                result['birth_date'] = f'{num[6:10]}-{num[10:12]}-{num[12:14]}'
                break
        if not result['number']:
            m = ID18_RE.search(joined)
            if m:
                num = m.group(1).upper()
                result['number'] = num
                result['birth_date'] = f'{num[6:10]}-{num[10:12]}-{num[12:14]}'

        name = _after_label(clean_lines, ('姓名',))
        if name:
            name = re.sub(r'(?:性别|民族).*$', '', name).strip()
            if 1 <= len(name) <= 20:
                result['holder'] = name

        # Back side: 签发机关 + 有效期限
        auth = _after_label(clean_lines, ('签发机关',))
        if auth and '有效期限' not in auth:
            result['authority'] = auth
        m_range = DATE_RANGE_RE.search(joined)
        if m_range:
            result['issued'] = normalize_date(m_range.group(1))
            result['expiry'] = normalize_date(m_range.group(2))

        sex_m = re.search(r'性别[:：\s]*([男女])', joined)
        eth_m = re.search(r'民族[:：\s]*([\u4e00-\u9fff]{1,10})', joined)
        if sex_m:
            result['extras'].append({'k': '性别', 'v': sex_m.group(1), 'mask': False})
        if eth_m:
            result['extras'].append({'k': '民族', 'v': eth_m.group(1), 'mask': False})
        addr_lines = []
        capturing = False
        for ln in clean_lines:
            if '住址' in ln:
                capturing = True
                tail = ln.split('住址', 1)[1].lstrip(':： ')
                if tail:
                    addr_lines.append(tail)
                continue
            if capturing:
                if '公民身份号码' in ln or ID18_RE.search(ln):
                    break
                addr_lines.append(ln)
        if addr_lines:
            result['extras'].append({'k': '住址', 'v': ''.join(addr_lines)[:120], 'mask': True})

    elif kind == 'driver_license':
        result['title'] = '驾驶证'
        for ln in clean_lines:
            m = ID18_RE.search(ln)
            if m:
                result['number'] = m.group(1).upper()
                break
        name = _after_label(clean_lines, ('姓名',))
        if name:
            name = re.sub(r'(?:性别|国籍).*$', '', name).strip()
            result['holder'] = name
        birth = _after_label(clean_lines, ('出生日期',))
        if birth:
            result['birth_date'] = normalize_date(birth)
        m_range = DATE_RANGE_RE.search(joined)
        if m_range:
            result['issued'] = normalize_date(m_range.group(1))
            result['expiry'] = normalize_date(m_range.group(2))
        cls_raw = _after_label(clean_lines, ('准驾车型',))
        cls_m = VEHICLE_CLASS_RE.search(cls_raw.upper()) if cls_raw else None
        if not cls_m:
            for ln in clean_lines:
                if '准驾车型' in ln or re.fullmatch(r'[ABC][123]?|[DEFMP]', ln.strip().upper()):
                    m = VEHICLE_CLASS_RE.search(ln.upper())
                    if m:
                        cls_m = m
                        break
        if cls_m:
            result['extras'].append({'k': '准驾车型', 'v': cls_m.group(1), 'mask': False})
        first_issue = _after_label(clean_lines, ('初次领证日期',))
        if first_issue and normalize_date(first_issue):
            result['extras'].append({'k': '初次领证', 'v': normalize_date(first_issue), 'mask': False})
        arch = _after_label(clean_lines, ('档案编号',))
        arch_m = ARCHIVE_NO_RE.search(arch or joined)
        if arch_m and arch_m.group(1) not in result['number']:
            result['extras'].append({'k': '档案编号', 'v': arch_m.group(1), 'mask': True})

    elif kind == 'passport':
        result['title'] = '中国护照'
        if mrz:
            result.update({k: v for k, v in mrz.items() if v})
        if not result['number']:
            pm = PASSPORT_NUM_RE.search(joined.upper())
            if pm:
                result['number'] = pm.group(1)
        holder = _after_label(clean_lines, ('姓名',))
        if holder:
            cn_only = ''.join(re.findall(r'[\u4e00-\u9fff·]+', holder))
            if cn_only:
                result['holder'] = cn_only
        if not result['holder']:
            for ln in clean_lines:
                if re.fullmatch(r'[\u4e00-\u9fff]{2,6}', ln) and ln not in ('中华人民共和国', '中国护照'):
                    result['holder'] = ln
                    break
        issued = _after_label(clean_lines, ('签发日期', 'Date of issue'))
        if issued:
            result['issued'] = normalize_date(issued)
        exp = _after_label(clean_lines, ('有效期至', 'Date of expiry'))
        if exp and not result['expiry']:
            result['expiry'] = normalize_date(exp)
        auth = _after_label(clean_lines, ('签发机关', 'Authority'))
        if auth:
            result['authority'] = auth
        elif '国家移民管理局' in joined:
            result['authority'] = '国家移民管理局'
        elif '公安部出入境管理局' in joined:
            result['authority'] = '公安部出入境管理局'

    elif kind == 'travel_permit':
        if '台湾' in joined:
            result['title'] = '往来台湾通行证'
        elif '港澳居民' in joined:
            result['title'] = '港澳居民来往内地通行证'
        else:
            result['title'] = '往来港澳通行证'
        if mrz:
            result.update({k: v for k, v in mrz.items() if v})
        if not result['number']:
            pm = PERMIT_NUM_RE.search(joined.upper())
            if pm:
                result['number'] = pm.group(1)
        holder = _after_label(clean_lines, ('姓名',))
        if holder:
            cn_only = ''.join(re.findall(r'[\u4e00-\u9fff·]+', holder))
            if cn_only:
                result['holder'] = cn_only
        m_range = DATE_RANGE_RE.search(joined)
        if m_range:
            result['issued'] = normalize_date(m_range.group(1))
            result['expiry'] = normalize_date(m_range.group(2))
        auth = _after_label(clean_lines, ('签发机关',))
        if auth:
            result['authority'] = auth
        elif '出入境管理局' in joined:
            result['authority'] = '中华人民共和国出入境管理局'

    else:
        if '社会保障卡' in joined or '社会保障号码' in joined:
            result['title'] = '社会保障卡'
        elif '居住证' in joined:
            result['title'] = '居住证'
        else:
            result['title'] = '其他证件'
        m_id = ID18_RE.search(joined)
        if m_id:
            result['number'] = m_id.group(1).upper()
            result['birth_date'] = f"{m_id.group(1)[6:10]}-{m_id.group(1)[10:12]}-{m_id.group(1)[12:14]}"
        name = _after_label(clean_lines, ('姓名',))
        if name:
            result['holder'] = re.sub(r'(?:性别|民族).*$', '', name).strip()[:20]
        m_range = DATE_RANGE_RE.search(joined)
        if m_range:
            result['issued'] = normalize_date(m_range.group(1))
            result['expiry'] = normalize_date(m_range.group(2))
        card_no = _after_label(clean_lines, ('卡号',))
        if card_no and card_no != result['number']:
            result['extras'].append({'k': '卡号', 'v': card_no[:40], 'mask': True})

    return result


def run_ocr(image_bytes: bytes, database: str | Path) -> dict:
    site = Path(database).resolve().parent / 'ocr-site'
    python_bin = os.environ.get('MYSERVER_OCR_PYTHON') or sys.executable
    worker = str(Path(__file__).resolve())
    env = dict(os.environ)
    if site.is_dir():
        env['PYTHONPATH'] = str(site) + (os.pathsep + env['PYTHONPATH'] if env.get('PYTHONPATH') else '')
    proc = subprocess.run(
        [python_bin, worker, '--worker'],
        input=image_bytes,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        env=env,
        timeout=35,
    )
    if proc.returncode != 0:
        raise RuntimeError(proc.stderr.decode('utf-8', 'replace').strip() or 'OCR execution failed')
    return json.loads(proc.stdout.decode('utf-8'))


def _worker_main() -> int:
    import io
    from PIL import Image
    from rapidocr_onnxruntime import RapidOCR

    raw = sys.stdin.buffer.read()
    img = Image.open(io.BytesIO(raw)).convert('RGB')
    w, h = img.size
    max_edge = max(w, h)
    if max_edge > 1600:
        scale = 1600.0 / max_edge
        img = img.resize((max(1, int(w * scale)), max(1, int(h * scale))), Image.Resampling.LANCZOS)
    buf = io.BytesIO()
    img.save(buf, format='JPEG', quality=92)
    ocr = RapidOCR()
    res, _ = ocr(buf.getvalue())
    lines = []
    if res:
        # Sort top-to-bottom, left-to-right roughly by center Y then X
        def sort_key(item):
            box = item[0]
            cy = sum(pt[1] for pt in box) / 4.0
            cx = sum(pt[0] for pt in box) / 4.0
            return (round(cy / 18.0), cx)

        for item in sorted(res, key=sort_key):
            txt = str(item[1]).strip()
            if txt:
                lines.append(txt)
    parsed = parse_lines(lines)
    sys.stdout.write(json.dumps(parsed, ensure_ascii=False))
    return 0


if __name__ == '__main__':
    if '--worker' in sys.argv:
        raise SystemExit(_worker_main())

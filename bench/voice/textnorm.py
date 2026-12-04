"""Text normalization and error rates for the GOLOS voice bench (K32).

Reference and hypothesis go through the same steps: lower case, ё -> е, digits -> Russian words (num2words, when
installed), punctuation and hyphens -> spaces, one space between words, and (GOLOS K41) app and brand names written
in Latin or in Cyrillic -> one spelling ([BRANDS]: "WhatsApp", "вотсап" and "ватсап" are the same word), so a
recognizer that writes "Telegram" is not counted wrong against "телеграм". WER is counted on words, CER on characters
without spaces. Pure Python; tested by test_textnorm.py.
"""
import re

try:  # Optional: without it digits stay digits (and count as errors against a reference in words).
    from num2words import num2words
except ImportError:  # pragma: no cover
    num2words = None

_NUM = re.compile(r"\d+(?:[.,]\d+)?")
_NOT_WORD = re.compile(r"[^0-9a-zа-я]+")

# GOLOS K41: one spelling for names that people and recognizers write either way. Keys are normalized word
# sequences (lower case, no punctuation); several words ("wi fi", "тик ток") are matched as a whole.
BRANDS = {
    "вотсап": ["whatsapp", "вотсап", "ватсап", "вацап", "вотсапп", "вотс ап", "whats app"],
    "телеграм": ["telegram", "телеграм", "телеграмм"],
    "ютуб": ["youtube", "ютуб", "ютюб", "you tube"],
    "инстаграм": ["instagram", "инстаграм", "инстаграмм", "инста"],
    "спотифай": ["spotify", "спотифай"],
    "гугл": ["google", "гугл", "гугол"],
    "мапс": ["maps", "мапс"],
    "яндекс": ["yandex", "яндекс"],
    "вайбер": ["viber", "вайбер"],
    "скайп": ["skype", "скайп"],
    "тикток": ["tiktok", "tik tok", "тик ток", "тикток"],
    "фейсбук": ["facebook", "фейсбук"],
    "блютуз": ["bluetooth", "блютуз", "блютус", "блю туз"],
    "вайфай": ["wifi", "wi fi", "вайфай", "вай фай"],
    "айфон": ["iphone", "айфон"],
    "андроид": ["android", "андроид"],
    "смс": ["sms", "смс", "эсэмэс", "эс эм эс"],
    "зум": ["zoom", "зум"],
    "нетфликс": ["netflix", "нетфликс"],
    "вконтакте": ["vk", "вк", "вконтакте", "в контакте"],
}
_BRAND_RE = re.compile(
    r"(?<![0-9a-zа-я])("
    + "|".join(sorted((re.escape(v) for vs in BRANDS.values() for v in vs), key=len, reverse=True))
    + r")(?![0-9a-zа-я])"
)
_BRAND_OF = {v: k for k, vs in BRANDS.items() for v in vs}


def _spell(match: re.Match) -> str:
    raw = match.group(0)
    if num2words is None:
        return raw
    if "," in raw or "." in raw:
        whole, frac = re.split(r"[.,]", raw, maxsplit=1)
        return f" {num2words(int(whole), lang='ru')} {num2words(int(frac), lang='ru')} "
    return f" {num2words(int(raw), lang='ru')} "


def normalize(text: str) -> str:
    t = text.lower().replace("ё", "е")
    t = _NUM.sub(_spell, t)
    t = _NOT_WORD.sub(" ", t)
    t = " ".join(t.split())
    return _BRAND_RE.sub(lambda m: _BRAND_OF[m.group(1)], t)


def edit_distance(a: list, b: list) -> int:
    """Levenshtein distance between two sequences."""
    if len(a) < len(b):
        a, b = b, a
    prev = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        cur = [i]
        for j, y in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (x != y)))
        prev = cur
    return prev[-1]


def counts(ref: str, hyp: str) -> dict:
    """Word and character errors of one utterance, on normalized text."""
    r, h = normalize(ref), normalize(hyp)
    rw, hw = r.split(), h.split()
    rc, hc = list(r.replace(" ", "")), list(h.replace(" ", ""))
    return {
        "word_errors": edit_distance(rw, hw),
        "words": len(rw),
        "char_errors": edit_distance(rc, hc),
        "chars": len(rc),
        "exact": r == h,
    }


def rates(items: list) -> dict:
    """WER, CER and exact-match share over many [counts] results."""
    words = sum(i["words"] for i in items) or 1
    chars = sum(i["chars"] for i in items) or 1
    return {
        "wer": sum(i["word_errors"] for i in items) / words,
        "cer": sum(i["char_errors"] for i in items) / chars,
        "exact": sum(1 for i in items if i["exact"]) / (len(items) or 1),
        "n": len(items),
    }

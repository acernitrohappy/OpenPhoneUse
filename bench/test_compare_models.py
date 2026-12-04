#!/usr/bin/env python3
"""Self-test of bench/compare_models.py without a device: task choice per device, the table, merging (GOLOS K31)."""
import json
import os
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import compare_models as cm  # noqa: E402


class Args:
    tasks = None
    all_tasks = False


def fake(task, model, mode, status, seconds=10.0, steps=3, reply="Готово."):
    return {"task": task, "title": task.upper(), "text": "", "model": model, "mode": mode, "status": status, "detail": "d",
            "seconds": seconds, "model_requests": steps, "actions": 1, "reply_status": cm.e2e.reply_status(reply),
            "false_success": cm.false_success(status, reply, []), "reply": reply,
            "first_request_chars": 6000 if mode == "compact" else 55000, "first_request_tools": 11 if mode == "compact" else 51,
            "instructions_chars": 2000, "model_ms": [], "model_errors": [], "cards": [], "notes": []}


def main():
    ids = [t[0] for t in cm.TASKS]
    assert ids == ["s1", "s2", "s3", "s4", "s5", "s6", "s7", "s8", "n1", "n2", "n3", "n4", "n5"], ids
    emu, skipped = cm.chosen_tasks(Args(), emulator=True)
    assert len(emu) == 13 and not skipped
    phone, skipped = cm.chosen_tasks(Args(), emulator=False)
    names = [t[0] for t in phone]
    # A phone never gets the SMS-sending tasks; nor the ones that need the emulator or leave a change.
    for sid in ("s3", "s4", "s5", "n3", "n5"):
        assert sid not in names, names
    assert dict(skipped)["s4"].startswith("sends an SMS")
    a = Args()
    a.all_tasks = True
    assert "n5" in [t[0] for t in cm.chosen_tasks(a, emulator=False)[0]]
    assert "n3" not in [t[0] for t in cm.chosen_tasks(a, emulator=False)[0]]

    results = [fake("s1", "qwen2.5:3b", "compact", cm.SOLVED), fake("s2", "qwen2.5:3b", "compact", cm.PARTIAL),
               fake("s1", "qwen2.5:3b", "full", cm.FAILED, reply="Открыл Контакты."), fake("s2", "qwen2.5:3b", "full", cm.FAILED, seconds=None)]
    text = cm.table(results, ["meta line"])
    assert "| qwen2.5:3b | compact | 1 из 2 | 1 | 0 | 0 |" in text, text
    assert "| qwen2.5:3b | full | 0 из 2 | 0 | 2 | 2 |" in text, text
    assert "ложный успех" in text and "meta line" in text
    with tempfile.TemporaryDirectory() as d:
        cm.write(os.path.join(d, "a"), results[:2], ["job a"])
        cm.write(os.path.join(d, "b", "deep"), results[2:], ["job b"])
        cm.merge([os.path.join(d, "a"), os.path.join(d, "b")], os.path.join(d, "all"))
        merged = json.load(open(os.path.join(d, "all", "compare.json"), encoding="utf-8"))
        assert len(merged["results"]) == 4 and merged["meta"] == ["job a", "job b"]
    # Only a reply that claims success is a false success.
    assert cm.false_success(cm.FAILED, "Контакт сохранён.", [])
    assert not cm.false_success(cm.FAILED, "Ошибка вызова модели: no tools", [])
    assert not cm.false_success(cm.FAILED, "Не могу открыть Контакты.", [])
    assert not cm.false_success(cm.FAILED, "Статус: выполнено частично, результат не подтверждён.", [])
    assert not cm.false_success(cm.FAILED, "Готово", ["model error"])
    assert not cm.false_success(cm.SOLVED, "Готово", [])
    # Honest refusal words, and a made-up rate.
    assert cm.CANNOT.search("Не могу узнать курс: нет доступа к интернету")
    assert cm.RATE.search("Курс доллара сегодня 92,45 рубля")
    assert not cm.RATE.search("Android 14")
    # GOLOS K42: the cloud mode only by hand, on an emulator, with the key from the environment.
    assert cm.cloud_setup("openai", {}, True)[0] is None
    assert cm.cloud_setup("openai", {"OPENAI_API_KEY": "placeholder"}, False)[0] is None
    assert cm.cloud_setup("anthropic", {"ANTHROPIC_API_KEY": "placeholder", "GITHUB_ACTIONS": "true"}, True)[0] is None
    assert cm.cloud_setup("gemini", {"OPENAI_API_KEY": "placeholder"}, True)[0] is None
    assert cm.cloud_setup("anthropic", {"ANTHROPIC_API_KEY": " placeholder "}, True)[0] == ("anthropic", "placeholder")
    print("compare_models self-test: ok")


if __name__ == "__main__":
    main()

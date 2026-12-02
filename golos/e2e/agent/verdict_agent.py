#!/usr/bin/env python3
"""GOLOS K22: the result of one agent scenario, or the summary, from <output>/results/agent-*.status.

  verdict_agent.py <output dir> <id>        print the scenario's checks; exit 1 unless its status says pass
  verdict_agent.py <output dir> --summary   AGENT-SUMMARY.md (+ the GitHub step summary) from AGENT-A.md / AGENT-B.md
"""
import os
import sys


def main(argv):
    if len(argv) != 3:
        print(__doc__)
        return 2
    out, what = argv[1], argv[2]
    if what == "--summary":
        parts = ["# ГОЛОС: испытания исполнительного движка агента (K22)", ""]
        for level in ("A", "B"):
            path = os.path.join(out, f"AGENT-{level}.md")
            if os.path.exists(path):
                with open(path, encoding="utf-8") as f:
                    parts.append(f.read())
            else:
                parts.append(f"## Уровень {level}\n\nнет результатов\n")
        text = "\n".join(parts)
        with open(os.path.join(out, "AGENT-SUMMARY.md"), "w", encoding="utf-8") as f:
            f.write(text)
        step = os.environ.get("GITHUB_STEP_SUMMARY")
        if step:
            with open(step, "a", encoding="utf-8") as f:
                f.write(text)
        print(text)
        return 0
    path = os.path.join(out, "results", f"agent-{what}.status")
    try:
        with open(path, encoding="utf-8") as f:
            lines = f.read().splitlines()
    except OSError:
        print(f"{what}: no result (the scenario did not run)")
        return 1
    print("\n".join(lines))
    return 0 if lines and lines[0].strip() == "pass" else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))

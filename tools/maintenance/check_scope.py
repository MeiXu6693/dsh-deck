"""Compare an external task's exact file list against a Git worktree, including new files."""
import argparse
import json
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys


def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args], stderr=subprocess.PIPE)


def validate(task):
    if not isinstance(task, dict) or set(task) != {"base", "files", "acceptance"}:
        raise ValueError("expected base, files, acceptance")
    if not isinstance(task["base"], str) or not re.fullmatch("[a-f0-9]{40}", task["base"]):
        raise ValueError("base must be a full commit SHA")
    for key in ("files", "acceptance"):
        values = task[key]
        if not isinstance(values, list) or not values or not all(
            isinstance(v, str) and v.strip() for v in values
        ):
            raise ValueError(f"{key} must be a nonempty list of strings")
    for name in task["files"]:
        path = PurePosixPath(name)
        if (path.is_absolute() or name != path.as_posix() or not path.parts
                or ".." in path.parts or ".git" in path.parts
                or any(c in name for c in "\\*?[]\r\n\0")):
            raise ValueError("files must contain exact repository-relative paths")


def inspect(root, task):
    validate(task)
    base = task["base"]
    head = git(root, "rev-parse", "HEAD").decode().strip()
    git(root, "merge-base", "--is-ancestor", base, head)
    changes = set()
    # Keep staged and unstaged changes separate so one cannot mask the other.
    for args in (
        ("diff", "--name-only", "--no-renames", "-z", base, head),
        ("diff", "--cached", "--name-only", "--no-renames", "-z", head),
        ("diff", "--name-only", "--no-renames", "-z"),
        ("ls-files", "--others", "--exclude-standard", "-z"),
    ):
        changes.update(p.decode() for p in git(root, *args).split(b"\0") if p)
    outside = changes.difference(task["files"])
    return dict(base=base, head=head, changed=sorted(changes), outside=sorted(outside),
                scope="FAIL" if outside else "PASS", acceptance=task["acceptance"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("task", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    try:
        if args.task.resolve().is_relative_to(root):
            raise ValueError("keep the task outside the repository")
        result = inspect(root, json.loads(args.task.read_text(encoding="utf-8")))
    except (ValueError, OSError, subprocess.CalledProcessError) as exc:
        print(json.dumps({"scope": "ERROR", "reason": str(exc)}), file=sys.stderr)
        return 2
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return int(bool(result["outside"]))


if __name__ == "__main__":
    sys.exit(main())

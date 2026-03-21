#!/usr/bin/env python3
"""Check all Bzlmod dependencies against the latest versions on BCR.

Runs `bazel mod graph --output=json` to discover all resolved transitive
dependencies, then queries the Bazel Central Registry in parallel to find
the latest stable version of each module. Results are displayed in a table
with upgradeable modules highlighted.

Usage:
    python3 tools/check_bzlmod_versions.py
"""

import concurrent.futures
import json
import subprocess
import sys
import urllib.request


def collect(node, seen):
    """Recursively collect all module@version keys from the dependency graph."""
    key = node.get("key", "")
    if key and key not in ("<root>",):
        seen.add(key)
    for dep in node.get("dependencies", []):
        collect(dep, seen)


def get_latest(module_name):
    """Fetch the latest stable version of a module from BCR."""
    url = (
        "https://raw.githubusercontent.com/bazelbuild/bazel-central-registry"
        f"/main/modules/{module_name}/metadata.json"
    )
    try:
        with urllib.request.urlopen(url, timeout=10) as resp:
            data = json.loads(resp.read())
            versions = data.get("versions", [])
            yanked = set(data.get("yanked_versions", {}).keys())
            stable = [
                v
                for v in versions
                if v not in yanked
                and "rc" not in v
                and "beta" not in v
                and "alpha" not in v
            ]
            return stable[-1] if stable else (versions[-1] if versions else "?")
    except Exception:
        return "?"


def version_tuple(v):
    """Parse a version string into a comparable tuple."""
    parts = []
    for p in v.replace("-", ".").split("."):
        try:
            parts.append((0, int(p)))
        except ValueError:
            parts.append((1, p))
    return parts


def is_newer(latest_v, current_v):
    if latest_v == "?" or latest_v == current_v:
        return False
    return version_tuple(latest_v) > version_tuple(current_v)


def main():
    result = subprocess.run(
        ["bazel", "mod", "graph", "--output=json"],
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        print("Error running `bazel mod graph`:", file=sys.stderr)
        print(result.stderr, file=sys.stderr)
        sys.exit(1)

    data = json.loads(result.stdout)

    seen = set()
    collect(data, seen)

    modules = {}
    for entry in sorted(seen):
        at = entry.rfind("@")
        name = entry[:at]
        version = entry[at + 1 :]
        modules[name] = version

    if not modules:
        print("No modules found.")
        sys.exit(0)

    # Fetch latest versions in parallel
    latest = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=16) as pool:
        futures = {pool.submit(get_latest, name): name for name in modules}
        for future in concurrent.futures.as_completed(futures):
            name = futures[future]
            latest[name] = future.result()

    # ANSI codes (disabled if not a terminal)
    use_color = sys.stdout.isatty()
    BOLD = "\033[1m" if use_color else ""
    GREEN = "\033[32m" if use_color else ""
    YELLOW = "\033[33m" if use_color else ""
    RESET = "\033[0m" if use_color else ""
    DIM = "\033[2m" if use_color else ""

    name_w = max(len(n) for n in modules) + 1
    cur_w = max(len(v) for v in modules.values()) + 1
    lat_w = max(len(v) for v in latest.values()) + 1

    header = f"{'Module':<{name_w}} {'Current':<{cur_w}} {'Latest':<{lat_w}} Status"
    print(f"\n{BOLD}{header}{RESET}")
    print("\u2500" * (name_w + cur_w + lat_w + 20))

    upgradeable = 0
    for name in sorted(modules):
        cur = modules[name]
        lat = latest.get(name, "?")
        if lat == "?":
            status = f"{DIM}unknown{RESET}"
            line = f"{name:<{name_w}} {cur:<{cur_w}} {lat:<{lat_w}} {status}"
        elif is_newer(lat, cur):
            upgradeable += 1
            status = f"{YELLOW}upgrade available{RESET}"
            line = (
                f"{YELLOW}{name:<{name_w}} {cur:<{cur_w}} "
                f"{lat:<{lat_w}}{RESET} {status}"
            )
        else:
            status = f"{GREEN}up to date{RESET}"
            line = (
                f"{DIM}{name:<{name_w}} {cur:<{cur_w}} "
                f"{lat:<{lat_w}}{RESET} {status}"
            )
        print(line)

    print(f"\n{BOLD}{len(modules)}{RESET} modules total, ", end="")
    if upgradeable:
        print(f"{YELLOW}{BOLD}{upgradeable}{RESET} with upgrades available")
    else:
        print(f"{GREEN}all up to date{RESET}")


if __name__ == "__main__":
    main()
